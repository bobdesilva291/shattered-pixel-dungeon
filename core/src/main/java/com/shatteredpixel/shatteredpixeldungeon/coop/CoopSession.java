/*
 * Pixel Dungeon
 * Copyright (C) 2012-2015 Oleg Dolya
 *
 * Shattered Pixel Dungeon
 * Copyright (C) 2014-2026 Evan Debenham
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>
 */

package com.shatteredpixel.shatteredpixeldungeon.coop;

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.GamesInProgress;
import com.shatteredpixel.shatteredpixeldungeon.ShatteredPixelDungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.PlayerAllySprite;
import com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.watabou.noosa.Game;
import com.watabou.utils.Callback;
import com.watabou.utils.Random;

import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Consumer;

//multiplayer fork (phase 3): an online co-op session over the relay,
//using input lockstep. Both clients run the full simulation; only
//player inputs cross the network.
//
//Play runs in rounds. Each player queues orders for their own
//character (the hero on the host, player 2's character on the guest)
//and presses GO; once both players have committed, the host
//broadcasts both queues and both clients execute them in lockstep
//until one queue runs dry. Unexecuted orders stay queued for the
//next round. At each round end both clients hash the settled state
//and cross-check for desyncs.
//Entirely inert when no session is active.
public class CoopSession {

	public enum Role { HOST, GUEST }

	//UI-facing session events. All callbacks fire on the render thread.
	public interface Listener {
		void onPeerJoined();
		void onPeerLeft();
		void onDesync(long round);
		void onError(String error);
	}

	//***
	// Session state
	//***

	public static volatile boolean active = false;
	public static volatile Role role = null;
	private static volatile CoopNet net = null;
	public static volatile String roomCode = null;
	public static volatile boolean guestPresent = false;
	public static volatile boolean started = false;

	private static volatile Listener listener = null;

	//relay handshake: 0 = none, 1 = host awaiting "created",
	//2 = guest awaiting "joined"
	private static volatile int handshake = 0;
	private static volatile boolean connecting = false;
	private static volatile boolean intentionalClose = false;
	private static volatile Consumer<String> pendingOnCode = null;
	private static volatile Consumer<String> pendingOnError = null;

	//guest side: a received "start" waiting for the run's Dungeon.init
	private static volatile boolean pendingStart = false;
	private static volatile long pendingSeed = 0;
	private static volatile HeroClass pendingHeroClass = null;

	private static boolean partnerHintShown = false;

	public static void setListener(Listener l) {
		listener = l;
	}

	public static boolean isHost() {
		return active && role == Role.HOST;
	}

	public static boolean isGuest() {
		return active && role == Role.GUEST;
	}

	//***
	// Hooks
	//***

	//called from Dungeon.init()
	public static void onRunInit() {
		if (!active) return;

		//any run played inside a session runs with the RNG locked down
		Random.setLockstepMode(true);

		if (pendingStart) {
			//guest: the host's seed defines the shared run
			Dungeon.seed = pendingSeed;
			pendingStart = false;
		}
	}

	//called from GameScene.create()
	public static void onGameSceneCreate() {
		if (!active) return;

		//Dungeon.init() calls Random.resetGenerators() after onRunInit(),
		//discarding the seeded base generator, so seed it again now that
		//the run is live
		Random.seedBase(Dungeon.seed);

		startExecutorOnce();

		if (role == Role.HOST && !started && guestPresent) {
			sendStart();
		}
	}

	//called from TitleScene.create(): reaching the title screen after
	//a run was started means the player left the game, which ends the
	//session. A session whose run hasn't started yet (host waiting
	//with a room open, guest waiting for the start) lives on the title
	//screen and must survive it.
	public static void onTitleScene() {
		if (active && started) {
			endSession();
		}
	}

	//***
	// Room setup
	//***

	public static void hostCreateRoom(Consumer<String> onCode, Consumer<String> onError) {
		if (active || connecting) {
			postError(onError, "already_in_session");
			return;
		}
		resetQueueState();
		intentionalClose = false;
		partnerHintShown = false;
		handshake = 1;
		pendingOnCode = onCode;
		pendingOnError = onError;
		connectAsync(() -> netSend("{\"type\":\"create\"}"));
	}

	public static void guestJoinRoom(String code, Consumer<String> onError) {
		if (active || connecting) {
			postError(onError, "already_in_session");
			return;
		}
		resetQueueState();
		intentionalClose = false;
		partnerHintShown = false;
		handshake = 2;
		pendingOnError = onError;
		final String room = code;
		connectAsync(() -> netSend("{\"type\":\"join\",\"room\":\"" + esc(room) + "\"}"));
	}

	public static void endSession() {
		//say goodbye before the socket goes away, so the partner ends
		//its session too instead of waiting on a dead connection.
		//intentionalClose is set first, so the disconnect this causes
		//here isn't mistaken for a dropped partner.
		boolean wasActive = active;
		intentionalClose = true;
		if (wasActive && net != null) {
			netSend("{\"type\":\"bye\"}");
		}
		if (net != null) {
			net.close();
			net = null;
		}
		active = false;
		role = null;
		roomCode = null;
		guestPresent = false;
		started = false;
		pendingStart = false;
		handshake = 0;
		connecting = false;
		listener = null;
		resetQueueState();
		Random.setLockstepMode(false);
	}

	//the relay endpoint: COOP_RELAY env var ("host:port") wins,
	//otherwise the public relay on the Friendgroup droplet
	private static String relayHost() {
		String env = System.getenv("COOP_RELAY");
		if (env != null && !env.isEmpty()) {
			int colon = env.lastIndexOf(':');
			if (colon > 0) return env.substring(0, colon);
			return env;
		}
		return "friendgroup.me";
	}

	private static int relayPort() {
		String env = System.getenv("COOP_RELAY");
		if (env != null && !env.isEmpty()) {
			int colon = env.lastIndexOf(':');
			if (colon > 0) {
				try {
					return Integer.parseInt(env.substring(colon + 1).trim());
				} catch (NumberFormatException ignored) {
				}
			}
		}
		return 9001;
	}

	//connecting blocks, so it happens on its own thread; all results
	//arrive through the net listener or the pending error consumer
	private static void connectAsync(Runnable onConnected) {
		connecting = true;
		Thread t = new Thread(() -> {
			try {
				net = CoopNet.connect(relayHost(), relayPort(), netListener);
				connecting = false;
				onConnected.run();
			} catch (IOException e) {
				connecting = false;
				handshake = 0;
				Consumer<String> cb = pendingOnError;
				pendingOnError = null;
				pendingOnCode = null;
				postError(cb, "connect_failed");
			}
		}, "CoopConnect");
		t.setDaemon(true);
		t.start();
	}

	private static final CoopNet.Listener netListener = new CoopNet.Listener() {
		@Override
		public void onLine(String line) {
			CoopSession.onLine(line);
		}

		@Override
		public void onDisconnect() {
			CoopSession.onNetDisconnect();
		}
	};

	private static void onNetDisconnect() {
		if (intentionalClose) return;
		if (handshake != 0) {
			handshake = 0;
			connecting = false;
			Consumer<String> cb = pendingOnError;
			pendingOnError = null;
			pendingOnCode = null;
			postError(cb, "connect_failed");
			return;
		}
		if (active) {
			onPeerGone();
		}
	}

	//the partner is gone, by their own goodbye or by a dropped
	//connection: the session is over either way, so no client is left
	//stuck in session state afterwards
	private static void onPeerGone() {
		if (!active) return;
		GLog.w("partner disconnected");
		Listener l = listener;
		endSession();
		if (l != null) postToRender(l::onPeerLeft);
	}

	//***
	// Incoming messages (net reader thread)
	//***

	private static void onLine(String line) {
		String type = jsonStr(line, "type");
		if (type == null) return;

		switch (type) {
			case "created": {
				if (handshake != 1) return;
				handshake = 0;
				role = Role.HOST;
				active = true;
				roomCode = jsonStr(line, "room");
				Consumer<String> cb = pendingOnCode;
				pendingOnCode = null;
				pendingOnError = null;
				if (cb != null) {
					final String code = roomCode;
					postToRender(() -> cb.accept(code));
				}
				break;
			}
			case "joined": {
				if (handshake != 2) return;
				handshake = 0;
				role = Role.GUEST;
				active = true;
				roomCode = jsonStr(line, "room");
				pendingOnError = null;
				//the guest is now in the room with the host, which the
				//UI treats the same as the host seeing the guest arrive
				fireListenerPeerJoined();
				break;
			}
			case "error": {
				if (handshake == 0) return;
				handshake = 0;
				String error = jsonStr(line, "error");
				Consumer<String> cb = pendingOnError;
				pendingOnError = null;
				pendingOnCode = null;
				//the relay keeps the socket open after a failed join,
				//but the session is going nowhere: drop it
				intentionalClose = true;
				if (net != null) {
					net.close();
					net = null;
				}
				postError(cb, error != null ? error : "unknown_error");
				Listener l = listener;
				if (l != null) {
					final String e = error;
					postToRender(() -> l.onError(e != null ? e : "unknown_error"));
				}
				break;
			}
			case "peer_joined": {
				if (role != Role.HOST) return;
				guestPresent = true;
				fireListenerPeerJoined();
				//if the host is already inside a run, the guest can
				//start right away; otherwise the GameScene hook sends
				//the start once the host begins one
				postToRender(() -> {
					if (role == Role.HOST && !started
							&& ShatteredPixelDungeon.scene() instanceof GameScene
							&& Dungeon.hero != null) {
						sendStart();
					}
				});
				break;
			}
			case "peer_left": {
				if (active) onPeerGone();
				break;
			}
			case "bye": {
				if (active) onPeerGone();
				break;
			}
			case "start": {
				if (role != Role.GUEST || started) return;
				started = true;
				pendingSeed = jsonLong(line, "seed", 0);
				pendingHeroClass = parseHeroClass(jsonStr(line, "heroClass"));
				pendingStart = true;
				postToRender(CoopSession::autoStartGuestRun);
				break;
			}
			case "queue": {
				//host only: the guest commits its queue for the round
				if (role != Role.HOST) return;
				ArrayList<Order> orders = parseOrders(line, "orders");
				boolean startNow = false;
				synchronized (queueLock) {
					remoteQueue.clear();
					remoteQueue.addAll(orders);
					partnerQueueCount = orders.size();
					remoteReady = true;
					startNow = localReady && !roundActive;
				}
				if (startNow) startRound();
				break;
			}
			case "queueInfo": {
				int count = jsonInt(line, "count", -1);
				if (count < 0) return;
				synchronized (queueLock) {
					partnerQueueCount = count;
				}
				break;
			}
			case "round": {
				//guest only: both committed queues, from the host
				if (role != Role.GUEST) return;
				long n = jsonLong(line, "round", -1);
				if (n <= 0) return;
				ArrayList<Order> heroOrders = parseOrders(line, "hero");
				ArrayList<Order> allyOrders = parseOrders(line, "ally");
				synchronized (queueLock) {
					if (roundActive) return;
					roundNumber = n;
					//the host's copy of our queue is authoritative
					localQueue.clear();
					localQueue.addAll(allyOrders);
					remoteQueue.clear();
					remoteQueue.addAll(heroOrders);
					partnerQueueCount = heroOrders.size();
					roundHeroQueue.clear();
					roundHeroQueue.addAll(heroOrders);
					roundAllyQueue.clear();
					roundAllyQueue.addAll(allyOrders);
					localReady = true;
					remoteReady = true;
					roundActive = true;
					queueLock.notifyAll();
				}
				break;
			}
			case "roundHash": {
				if (role != Role.HOST) return;
				long n = jsonLong(line, "round", -1);
				String hash = jsonStr(line, "hash");
				if (n <= 0 || hash == null) return;
				boolean resolveNow;
				synchronized (queueLock) {
					remoteHashRound = n;
					remoteRoundHash = hash;
					resolveNow = hashPendingRound == n
							&& localRoundHash != null && !hashResolved;
				}
				if (resolveNow) resolveRoundHash(n);
				break;
			}
			case "roundOk": {
				if (role != Role.GUEST) return;
				long n = jsonLong(line, "round", -1);
				synchronized (queueLock) {
					if (hashPendingRound == n) hashResolved = true;
				}
				break;
			}
			case "desync": {
				if (role != Role.GUEST) return;
				long round = jsonLong(line, "round", -1);
				synchronized (queueLock) {
					if (hashPendingRound == round) hashResolved = true;
				}
				GLog.w("Desync in round " + round + ": the two games have diverged!");
				fireListenerDesync(round);
				break;
			}
			case "allyClass": {
				if (role != Role.HOST) return;
				HeroClass hc = parseHeroClass(jsonStr(line, "class"));
				if (hc == null) return;
				PlayerAlly.chosenClass = hc;
				//the sprite refresh has to happen on the render thread
				postToRender(() -> {
					PlayerAlly ally = PlayerAlly.findAlly();
					if (ally != null && ally.sprite instanceof PlayerAllySprite) {
						((PlayerAllySprite) ally.sprite).refreshAppearance();
					}
				});
				break;
			}
		}
	}

	//the guest's run is the host's run: same hero class, and the seed
	//is forced in Dungeon.init via onRunInit
	private static void autoStartGuestRun() {
		GamesInProgress.selectedClass = pendingHeroClass != null
				? pendingHeroClass : HeroClass.WARRIOR;
		Dungeon.hero = null;
		Dungeon.daily = Dungeon.dailyReplay = false;
		Dungeon.initSeed();
		ActionIndicator.clearAction();
		InterlevelScene.mode = InterlevelScene.Mode.DESCEND;
		Game.switchScene(InterlevelScene.class);
	}

	private static void sendStart() {
		if (net == null || Dungeon.hero == null) return;
		started = true;
		netSend("{\"type\":\"start\",\"seed\":" + Dungeon.seed
				+ ",\"heroClass\":\"" + Dungeon.hero.heroClass.name() + "\"}");
	}

	//called from the guest's class-choice window: tells the host which
	//class player 2 picked, so both clients show the same appearance
	public static void sendAllyClass(HeroClass heroClass) {
		if (!active || role != Role.GUEST || heroClass == null) return;
		netSend("{\"type\":\"allyClass\",\"class\":\"" + heroClass.name() + "\"}");
	}

	//a tap on the partner's character (or the control-switch key) in a
	//session: explain once why nothing happened
	public static void notePartnerTap() {
		if (partnerHintShown) return;
		partnerHintShown = true;
		GLog.i("Your partner controls that character.");
	}

	//***
	// Queues and rounds
	//***

	//one queued order for a character. Whose character it belongs to
	//is implied by which queue holds it, so it only needs its kind
	//("CELL" or "WAIT") and, for CELL, the target cell.
	private static class Order {
		final String kind;
		final int cell;

		Order(String kind, int cell) {
			this.kind = kind;
			this.cell = cell;
		}
	}

	private static final Object queueLock = new Object();

	//the local player's standing queue for their own character, and
	//the partner's committed queue (host: as received from the guest;
	//guest: as last broadcast by the host)
	private static final ArrayList<Order> localQueue = new ArrayList<>();
	private static final ArrayList<Order> remoteQueue = new ArrayList<>();
	private static int partnerQueueCount = 0;
	private static boolean localReady = false;
	private static boolean remoteReady = false;

	//the round in flight: working copies of both queues, consumed by
	//the executor. Whatever is left when the round ends becomes the
	//standing queues again.
	private static boolean roundActive = false;
	private static long roundNumber = 0;
	private static final ArrayList<Order> roundHeroQueue = new ArrayList<>();
	private static final ArrayList<Order> roundAllyQueue = new ArrayList<>();

	private static boolean executorStarted = false;

	//round-end hash confirmation: both sides hash the settled state,
	//the guest sends its hash to the host, and the host answers
	//roundOk or desync. The watchdog flags a confirmation that never
	//arrives, so silence can't pass for sync.
	private static long hashPendingRound = -1;
	private static String localRoundHash = null;
	private static long remoteHashRound = -1;
	private static String remoteRoundHash = null;
	private static boolean hashResolved = true;

	private static void resetQueueState() {
		synchronized (queueLock) {
			localQueue.clear();
			remoteQueue.clear();
			roundHeroQueue.clear();
			roundAllyQueue.clear();
			partnerQueueCount = 0;
			localReady = false;
			remoteReady = false;
			roundActive = false;
			roundNumber = 0;
			hashPendingRound = -1;
			localRoundHash = null;
			remoteHashRound = -1;
			remoteRoundHash = null;
			hashResolved = true;
			queueLock.notifyAll();
		}
	}

	//***
	// Queue state, for the GameScene co-op controls
	//***

	public static int localQueueSize() {
		synchronized (queueLock) {
			return localQueue.size();
		}
	}

	public static int partnerQueueSize() {
		synchronized (queueLock) {
			return partnerQueueCount;
		}
	}

	public static boolean isLocalReady() {
		synchronized (queueLock) {
			return localReady;
		}
	}

	public static boolean isRemoteReady() {
		synchronized (queueLock) {
			return remoteReady;
		}
	}

	public static boolean isRoundActive() {
		synchronized (queueLock) {
			return roundActive;
		}
	}

	public static long roundNumber() {
		synchronized (queueLock) {
			return roundNumber;
		}
	}

	//***
	// Building and committing queues
	//***

	//input from the local player, for their own character (the hero on
	//the host, player 2's character on the guest). Never applied
	//directly: it is appended to the local queue, and only runs when
	//both players have committed with GO.
	public static void submitLocalInput(String kind, int cell) {
		if (!active) return;
		int count;
		synchronized (queueLock) {
			//input is locked while a round runs, and once the local
			//player has committed
			if (roundActive || localReady) return;
			localQueue.add(new Order(kind, cell));
			count = localQueue.size();
		}
		sendQueueInfo(count);
	}

	public static void clearLocalQueue() {
		if (!active) return;
		synchronized (queueLock) {
			if (roundActive || localReady || localQueue.isEmpty()) return;
			localQueue.clear();
		}
		sendQueueInfo();
	}

	//the GO button: commit the local queue. The guest sends its queue
	//to the host; the host starts the round once both queues are in.
	public static void pressGo() {
		if (!active || net == null) return;
		String queueMsg = null;
		boolean startNow = false;
		synchronized (queueLock) {
			if (roundActive || localReady || localQueue.isEmpty()) return;
			localReady = true;
			if (role == Role.GUEST) {
				queueMsg = "{\"type\":\"queue\",\"orders\":"
						+ encodeOrders(localQueue) + "}";
			} else {
				startNow = remoteReady;
			}
		}
		if (queueMsg != null) netSend(queueMsg);
		if (startNow) startRound();
	}

	private static void sendQueueInfo() {
		int count;
		synchronized (queueLock) {
			count = localQueue.size();
		}
		sendQueueInfo(count);
	}

	private static void sendQueueInfo(int count) {
		if (!active) return;
		netSend("{\"type\":\"queueInfo\",\"count\":" + count + "}");
	}

	//host only: both queues are committed, so broadcast them as the
	//next round and start executing it locally
	private static void startRound() {
		String msg;
		synchronized (queueLock) {
			if (role != Role.HOST || roundActive || !localReady || !remoteReady) return;
			roundNumber++;
			roundHeroQueue.clear();
			roundHeroQueue.addAll(localQueue);
			roundAllyQueue.clear();
			roundAllyQueue.addAll(remoteQueue);
			msg = "{\"type\":\"round\",\"round\":" + roundNumber
					+ ",\"hero\":" + encodeOrders(roundHeroQueue)
					+ ",\"ally\":" + encodeOrders(roundAllyQueue) + "}";
			roundActive = true;
			queueLock.notifyAll();
		}
		netSend(msg);
	}

	//***
	// The round executor
	//***

	private static void startExecutorOnce() {
		synchronized (queueLock) {
			if (executorStarted) return;
			executorStarted = true;
		}
		Thread t = new Thread(CoopSession::executeLoop, "CoopRoundExecutor");
		t.setDaemon(true);
		t.start();
	}

	//waits for rounds and executes them, for the life of the process.
	//All state it works on is the session's static queue state, so a
	//session can end (even mid-round) and a new one start around it.
	private static void executeLoop() {
		while (true) {
			boolean go;
			synchronized (queueLock) {
				go = active && roundActive;
			}
			if (!go) {
				sleep(25);
				continue;
			}
			runRound();
		}
	}

	//executes one round. The two queues run down in alternation, hero
	//first, one order at a time, each driven the way a player's input
	//would drive it. The round ends as soon as the character whose
	//turn it is has no orders left; the other character's unexecuted
	//orders stay queued for the next round.
	//
	//Note the executor cannot key whose order is next off who is
	//parked: control (and so parking) rests with the local player's
	//character between orders, which differs between the two clients.
	//Alternation is the same on both, which is what keeps them in
	//lockstep.
	private static void runRound() {
		boolean heroTurn = true;
		while (true) {
			synchronized (queueLock) {
				if (!roundActive) return; //session ended mid-round
			}
			if (Dungeon.hero == null || Dungeon.level == null) {
				//mid floor transition: pause until the run is live again
				sleep(50);
				continue;
			}
			if (!Dungeon.hero.isAlive()) {
				endRound();
				return;
			}
			PlayerAlly ally = PlayerAlly.findAlly();
			if (ally != null && !ally.isAlive()) {
				endRound();
				return;
			}

			if (!waitForSettle()) {
				synchronized (queueLock) {
					if (!roundActive) return; //session ended while waiting
				}
				//the settle never came: abandon the round rather than
				//drive characters from an unsettled state. The
				//round-end hash check will flag any divergence.
				endRound();
				return;
			}

			synchronized (queueLock) {
				if (!roundActive) return;
			}
			if (Dungeon.hero == null || Dungeon.level == null) continue;
			if (!Dungeon.hero.isAlive()) {
				endRound();
				return;
			}
			ally = PlayerAlly.findAlly();
			if (ally != null && !ally.isAlive()) {
				endRound();
				return;
			}

			if (heroTurn) {
				Order next = peekRoundOrder(roundHeroQueue);
				if (next == null) {
					endRound();
					return;
				}
				applyOrder(false, next);
				heroTurn = false;
			} else {
				Order next = ally == null ? null : peekRoundOrder(roundAllyQueue);
				if (next == null) {
					endRound();
					return;
				}
				applyOrder(true, next);
				heroTurn = true;
			}
		}
	}

	private static Order peekRoundOrder(ArrayList<Order> queue) {
		synchronized (queueLock) {
			return queue.isEmpty() ? null : queue.get(0);
		}
	}

	//settled means the simulation is quiesced: player 2's character
	//has no orders in flight, and the controlled character is parked
	//awaiting input. Which character is parked depends on who is
	//controlled: with the hero controlled the hero parks (hero.ready);
	//with player 2's character controlled it parks (isAwaitingInput)
	//while the hero hold-turns, and the actor thread blocks on the
	//parked character, which is what quiesces everything else.
	//Returns false if the round ended while waiting, or on a long
	//timeout.
	private static boolean waitForSettle() {
		long deadline = System.currentTimeMillis() + 30_000;
		while (System.currentTimeMillis() < deadline) {
			synchronized (queueLock) {
				if (!roundActive) return false;
			}
			if (Dungeon.hero == null || Dungeon.level == null) {
				sleep(25);
				continue;
			}
			PlayerAlly ally = PlayerAlly.findAlly();
			boolean heroParked = Dungeon.hero.ready && Dungeon.hero.curAction == null;
			boolean allyParked = ally != null && ally.isAwaitingInput();
			boolean allyDone = ally == null || !ally.hasOrders();
			if (allyDone && (heroParked || allyParked)) {
				return true;
			}
			//release the hero's park so a still-busy ally's turns can run
			if (heroParked && !allyDone) {
				Dungeon.hero.next();
			}
			sleep(15);
		}
		return false;
	}

	//drives one order's character the way a player's input would:
	//control sits with the acting character while the order runs,
	//then returns to the local player's character
	private static void applyOrder(boolean allyTarget, Order order) {
		//the order leaves its round queue as it is issued; whatever is
		//still in the round queues at round end becomes the standing
		//queues again
		synchronized (queueLock) {
			if (allyTarget) {
				roundAllyQueue.remove(order);
			} else {
				roundHeroQueue.remove(order);
			}
		}

		PlayerAlly ally = PlayerAlly.findAlly();

		PlayerAlly.setControlled(allyTarget && ally != null);

		if ("CELL".equals(order.kind)) {
			if (allyTarget) {
				if (ally != null && ally.handleCell(order.cell)) {
					ally.next();
				}
			} else {
				if (Dungeon.hero != null && Dungeon.hero.handle(order.cell)) {
					Dungeon.hero.next();
				}
			}
		} else if ("WAIT".equals(order.kind)) {
			if (allyTarget) {
				if (ally != null) {
					ally.queueWait();
					ally.next();
				}
			} else {
				if (Dungeon.hero != null) {
					Dungeon.hero.rest(false);
				}
			}
		}

		long deadline = System.currentTimeMillis() + 30_000;
		if (allyTarget) {
			while (System.currentTimeMillis() < deadline) {
				PlayerAlly a = PlayerAlly.findAlly();
				if (a == null || !a.hasOrders()) break;
				sleep(15);
			}
		} else {
			while (System.currentTimeMillis() < deadline) {
				if (Dungeon.hero == null
						|| (Dungeon.hero.ready && Dungeon.hero.curAction == null)) break;
				sleep(15);
			}
		}

		//hand control back to the local player's character
		PlayerAlly.setControlled(role == Role.GUEST);

		//then wait for the whole simulation to settle before the next
		//order or the round-end hash, so hash points are fully
		//quiesced states on both clients
		waitForSettle();
	}

	//ends the current round: unexecuted orders become the standing
	//queues again, the ready flags clear, and both sides hash the
	//settled state they just reached and cross-check it
	private static void endRound() {
		final long round;
		synchronized (queueLock) {
			if (!roundActive) return;
			roundActive = false;
			round = roundNumber;
			if (role == Role.HOST) {
				localQueue.clear();
				localQueue.addAll(roundHeroQueue);
				partnerQueueCount = roundAllyQueue.size();
			} else {
				localQueue.clear();
				localQueue.addAll(roundAllyQueue);
				partnerQueueCount = roundHeroQueue.size();
			}
			roundHeroQueue.clear();
			roundAllyQueue.clear();
			localReady = false;
			remoteReady = false;
			remoteQueue.clear();
			//arm this round's hash confirmation, keeping a guest hash
			//that arrived before our own round end got here
			hashPendingRound = round;
			localRoundHash = null;
			if (remoteHashRound != round) {
				remoteRoundHash = null;
			}
			hashResolved = false;
		}
		sendQueueInfo();

		//the probe draw inside the hash advances the shared
		//generator, so this must happen exactly once per round per
		//client, here and nowhere else
		String hash = CoopState.stateHashHex();
		if (role == Role.GUEST) {
			netSend("{\"type\":\"roundHash\",\"round\":" + round
					+ ",\"hash\":\"" + hash + "\"}");
			startHashWatchdog(round);
		} else {
			boolean resolveNow;
			synchronized (queueLock) {
				localRoundHash = hash;
				resolveNow = remoteHashRound == round && remoteRoundHash != null;
			}
			if (resolveNow) {
				resolveRoundHash(round);
			} else {
				startHashWatchdog(round);
			}
		}
	}

	//host only: once both sides' hashes for a round are in, compare
	private static void resolveRoundHash(long round) {
		String local, remote;
		synchronized (queueLock) {
			if (hashResolved || hashPendingRound != round) return;
			local = localRoundHash;
			remote = remoteRoundHash;
			if (local == null || remote == null) return;
			hashResolved = true;
		}
		if (local.equals(remote)) {
			netSend("{\"type\":\"roundOk\",\"round\":" + round + "}");
		} else {
			GLog.w("Desync in round " + round + ": the two games have diverged!");
			netSend("{\"type\":\"desync\",\"round\":" + round + "}");
			fireListenerDesync(round);
		}
	}

	//if the partner's half of a round's hash check doesn't arrive in
	//time, say so: silence here would look exactly like sync
	private static void startHashWatchdog(final long round) {
		Thread t = new Thread(() -> {
			sleep(15_000);
			synchronized (queueLock) {
				if (!active || hashResolved || hashPendingRound != round) return;
				hashResolved = true; //warn only once per round
			}
			GLog.w("Partner did not confirm sync for round " + round + ".");
		}, "CoopHashWatchdog");
		t.setDaemon(true);
		t.start();
	}

	//***
	// Small helpers
	//***

	private static void netSend(String line) {
		CoopNet n = net;
		if (n != null) n.send(line);
	}

	private static void postToRender(Runnable r) {
		Game.runOnRenderThread(new Callback() {
			@Override
			public void call() {
				r.run();
			}
		});
	}

	private static void postError(Consumer<String> cb, String error) {
		if (cb != null) postToRender(() -> cb.accept(error));
	}

	private static void fireListenerPeerJoined() {
		Listener l = listener;
		if (l != null) postToRender(l::onPeerJoined);
	}

	private static void fireListenerDesync(long round) {
		Listener l = listener;
		if (l != null) postToRender(() -> l.onDesync(round));
	}

	private static HeroClass parseHeroClass(String name) {
		if (name == null) return null;
		try {
			return HeroClass.valueOf(name);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static void sleep(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	//***
	// Minimal JSON for our fixed message shapes. org.json is only an
	// implementation dependency of SPD-classes, so it is not on core's
	// compile classpath; these helpers build and read the handful of
	// flat objects the relay protocol and the session use. Parsing is
	// tolerant: unknown fields are ignored, malformed lines yield
	// nulls/fallbacks and are dropped by the caller.
	//***

	private static String esc(String s) {
		return s.replace("\\", "").replace("\"", "");
	}

	private static String jsonStr(String line, String key) {
		//find "key" as an actual object key: preceded by '{' or ','
		//(not by ':', which would make it a value — e.g. the message
		//{"type":"hash",...,"hash":"..."} must not match the type
		//value when looking up the hash field) and followed by ':'
		String needle = "\"" + key + "\"";
		int from = 0;
		while (true) {
			int i = line.indexOf(needle, from);
			if (i < 0) return null;
			int prev = i - 1;
			while (prev >= 0 && line.charAt(prev) == ' ') prev--;
			int next = i + needle.length();
			while (next < line.length() && line.charAt(next) == ' ') next++;
			if (prev >= 0 && (line.charAt(prev) == '{' || line.charAt(prev) == ',')
					&& next < line.length() && line.charAt(next) == ':') {
				return jsonValueAfter(line, next);
			}
			from = i + 1;
		}
	}

	private static String jsonValueAfter(String line, int colon) {
		int p = colon + 1;
		while (p < line.length() && line.charAt(p) == ' ') p++;
		if (p >= line.length()) return null;
		if (line.charAt(p) == '"') {
			StringBuilder sb = new StringBuilder();
			for (int q = p + 1; q < line.length(); q++) {
				char c = line.charAt(q);
				if (c == '\\' && q + 1 < line.length()) {
					sb.append(line.charAt(q + 1));
					q++;
				} else if (c == '"') {
					return sb.toString();
				} else {
					sb.append(c);
				}
			}
			return null;
		}
		int end = p;
		while (end < line.length() && line.charAt(end) != ',' && line.charAt(end) != '}') end++;
		return line.substring(p, end).trim();
	}

	private static long jsonLong(String line, String key, long fallback) {
		String v = jsonStr(line, key);
		if (v == null) return fallback;
		try {
			return Long.parseLong(v);
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static int jsonInt(String line, String key, int fallback) {
		long v = jsonLong(line, key, Long.MIN_VALUE);
		return v == Long.MIN_VALUE ? fallback : (int) v;
	}

	//orders travel as an array of strings: "C:<cell>" for a tap on a
	//cell, "W" for a wait
	private static String encodeOrders(ArrayList<Order> orders) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < orders.size(); i++) {
			if (i > 0) sb.append(',');
			Order o = orders.get(i);
			sb.append('"');
			if ("WAIT".equals(o.kind)) {
				sb.append('W');
			} else {
				sb.append("C:").append(o.cell);
			}
			sb.append('"');
		}
		return sb.append(']').toString();
	}

	//reads the order array stored under a key. Tolerant like the rest
	//of these helpers: anything malformed yields an empty list.
	private static ArrayList<Order> parseOrders(String line, String key) {
		ArrayList<Order> orders = new ArrayList<>();
		String needle = "\"" + key + "\"";
		int arrayStart = -1;
		int from = 0;
		while (arrayStart < 0) {
			int i = line.indexOf(needle, from);
			if (i < 0) return orders;
			int prev = i - 1;
			while (prev >= 0 && line.charAt(prev) == ' ') prev--;
			int next = i + needle.length();
			while (next < line.length() && line.charAt(next) == ' ') next++;
			if (prev >= 0 && (line.charAt(prev) == '{' || line.charAt(prev) == ',')
					&& next < line.length() && line.charAt(next) == ':') {
				int p = next + 1;
				while (p < line.length() && line.charAt(p) == ' ') p++;
				if (p < line.length() && line.charAt(p) == '[') {
					arrayStart = p;
				} else {
					return orders; //key found, but its value isn't an array
				}
			} else {
				from = i + 1;
			}
		}

		int p = arrayStart + 1;
		while (p < line.length() && orders.size() < 1000) {
			char c = line.charAt(p);
			if (c == ']') break;
			if (c == '"') {
				int end = line.indexOf('"', p + 1);
				if (end < 0) break;
				Order o = decodeOrder(line.substring(p + 1, end));
				if (o != null) orders.add(o);
				p = end + 1;
			} else {
				p++;
			}
		}
		return orders;
	}

	private static Order decodeOrder(String s) {
		if (s.equals("W")) {
			return new Order("WAIT", -1);
		}
		if (s.startsWith("C:")) {
			try {
				return new Order("CELL", Integer.parseInt(s.substring(2)));
			} catch (NumberFormatException e) {
				return null;
			}
		}
		return null;
	}
}
