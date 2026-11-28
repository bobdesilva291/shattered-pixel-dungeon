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
import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroAction;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.PlayerAllySprite;
import com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.watabou.noosa.Game;
import com.watabou.utils.Callback;
import com.watabou.utils.Random;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.Consumer;

//multiplayer fork (phase 3): an online co-op session over the relay,
//using input lockstep. Both clients run the full simulation; only
//player inputs cross the network.
//
//There is no driver thread: the game's own Actor system is the
//scheduler. Each character, at its in-sim input point (where local
//play would park it for input), feeds from its queue instead: the
//hero from player 1's queue in Hero.act(), player 2's character
//from its queue in PlayerAlly.act(). One order is consumed per
//input point and executed by the game's own action code, one step
//per turn, so both players advance simultaneously, interleaved
//with enemies by accumulated time, at their real speeds.
//
//A character whose queue is empty parks, exactly like a local
//player who hasn't clicked yet, and a parked character freezes the
//whole actor thread: time stops for everyone until both queues
//have orders again. A park is a freeze point. The first park of a
//freeze episode runs a checkpoint (both clients hash the state and
//cross-check for desyncs), and the host uses the freeze to merge
//the players' appends into the live queues and broadcast them;
//when the broadcast leaves both queues non-empty, the parked
//character is released and play resumes.
//
//Appends never touch the live queues directly. The host keeps a
//pending buffer of appends (its own inputs directly, the guest's
//via qadd messages) and merges them only at freeze points, so the
//live queues change only at identical logical points on both
//clients (in-sim consumption, in-sim interrupt zeroing, and the
//freeze broadcast). An interrupt for either character (damage, an
//attack whiff, a newly seen enemy) zeroes both live queues and the
//host's pending buffer, in-sim, identically on both clients.
//Entirely inert when no session is active.
public class CoopSession {

	public enum Role { HOST, GUEST }

	//UI-facing session events. All callbacks fire on the render thread.
	public interface Listener {
		void onPeerJoined();
		void onPeerLeft();
		void onDesync(long check);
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

		if (role == Role.GUEST) {
			//the guest's view belongs to player 2's character: fog and
			//camera follow it (Dungeon.viewer keys off the control
			//flag). Control is never toggled by input in a session, so
			//set it once here; setControlled is idempotent, and the
			//hero's feed branch in Hero.act() runs before the phase 2
			//hold branch, so this cannot stall the hero's turns.
			PlayerAlly.setControlled(true);
		}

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
			case "qadd": {
				//host only: the guest appends one order to player 2's
				//pending buffer. Appends merge into the live queues
				//only at freeze points, never mid-flow.
				if (role != Role.HOST) return;
				Order o = decodeOrder(jsonStr(line, "order"));
				if (o == null) return;
				synchronized (queueLock) {
					pendingAllyQueue.add(o);
					recomputePendingTicksLocked();
				}
				broadcastQueueInfo();
				//if the game is frozen, this append may be the one
				//that unfreezes it: merge and broadcast right away
				hostMergeAndMaybeRelease();
				break;
			}
			case "qclear": {
				//host only: the guest empties its pending appends.
				//Live queues belong to the running simulation and are
				//never cleared from outside it.
				if (role != Role.HOST) return;
				synchronized (queueLock) {
					pendingAllyQueue.clear();
					recomputePendingTicksLocked();
				}
				broadcastQueueInfo();
				break;
			}
			case "queueInfo": {
				//guest only: the host's pending-append tick totals,
				//so the guest's readout can include appends that
				//haven't merged yet, matching the host's own readout
				if (role != Role.GUEST) return;
				float hero = jsonFloat(line, "heroPending", -1);
				float ally = jsonFloat(line, "allyPending", -1);
				if (hero < 0 || ally < 0) return;
				synchronized (queueLock) {
					guestHeroPendingTicks = hero;
					guestAllyPendingTicks = ally;
				}
				break;
			}
			case "queues": {
				//guest only: the live queues as merged by the host at
				//a freeze point. Buffered on receipt, and applied
				//only at our own freeze point (or immediately if we
				//are already frozen there), which is the same logical
				//point the host broadcast from. Applying it mid-flow
				//could skip a park the host's checkpoint expects.
				if (role != Role.GUEST) return;
				ArrayList<Order> heroOrders = parseOrders(line, "hero");
				ArrayList<Order> allyOrders = parseOrders(line, "ally");
				synchronized (queueLock) {
					bufferedHeroQueue = heroOrders;
					bufferedAllyQueue = allyOrders;
				}
				guestApplyBufferedAndMaybeRelease();
				break;
			}
			case "checkHash": {
				if (role != Role.HOST) return;
				long n = jsonLong(line, "check", -1);
				String hash = jsonStr(line, "hash");
				if (n <= 0 || hash == null) return;
				synchronized (queueLock) {
					remoteCheckNum = n;
					remoteCheckHash = hash;
				}
				resolveCheck(n);
				break;
			}
			case "checkOk": {
				if (role != Role.GUEST) return;
				long n = jsonLong(line, "check", -1);
				if (n <= 0) return;
				synchronized (queueLock) {
					//recorded even if it beat our own park here: the
					//checkpoint arms already-confirmed in that case
					lastCheckOk = n;
					if (hashPendingCheck == n) checkResolved = true;
				}
				break;
			}
			case "desync": {
				if (role != Role.GUEST) return;
				long n = jsonLong(line, "check", -1);
				if (n <= 0) return;
				synchronized (queueLock) {
					lastDesyncCheck = n;
					if (hashPendingCheck == n) checkResolved = true;
				}
				GLog.w("Desync at checkpoint " + n + ": the two games have diverged!");
				fireListenerDesync(n);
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
	// Queues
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

	//the live queues, identical on both clients. They are consumed
	//only at the characters' in-sim input points, zeroed only by
	//in-sim interrupts, and replaced only by the host's freeze
	//broadcasts (applied at freeze points), so both clients always
	//feed from the same orders at the same logical points.
	private static final ArrayList<Order> liveHeroQueue = new ArrayList<>();
	private static final ArrayList<Order> liveAllyQueue = new ArrayList<>();

	//host only: appends that haven't merged yet. The host's own
	//inputs land here directly; the guest's arrive as qadd messages.
	//They merge into the live queues only while frozen.
	private static final ArrayList<Order> pendingHeroQueue = new ArrayList<>();
	private static final ArrayList<Order> pendingAllyQueue = new ArrayList<>();
	//the host's tick totals for the pending buffers, recomputed on
	//every mutation and carried to the guest by queueInfo
	private static float hostHeroPendingTicks = 0;
	private static float hostAllyPendingTicks = 0;

	//guest only: pending tick totals from the host's queueInfo, and
	//the latest queues broadcast, buffered until a freeze point
	private static float guestHeroPendingTicks = 0;
	private static float guestAllyPendingTicks = 0;
	private static ArrayList<Order> bufferedHeroQueue = null;
	private static ArrayList<Order> bufferedAllyQueue = null;

	//true while the simulation is halted at a freeze point
	private static boolean frozen = false;

	//checkpoint confirmation, one per freeze episode: both sides
	//hash the frozen state, the guest sends its hash to the host,
	//and the host answers checkOk or desync. The watchdog flags a
	//confirmation that never arrives, so silence can't pass for sync.
	private static long checkpointCounter = 0;
	private static long hashPendingCheck = -1;
	private static String localCheckHash = null;
	private static long remoteCheckNum = -1;
	private static String remoteCheckHash = null;
	private static boolean checkResolved = true;
	private static boolean desyncWarned = false;
	//guest only: confirmations that arrived before our own park
	//armed the checkpoint they belong to
	private static long lastCheckOk = -1;
	private static long lastDesyncCheck = -1;

	private static void resetQueueState() {
		synchronized (queueLock) {
			liveHeroQueue.clear();
			liveAllyQueue.clear();
			pendingHeroQueue.clear();
			pendingAllyQueue.clear();
			hostHeroPendingTicks = 0;
			hostAllyPendingTicks = 0;
			guestHeroPendingTicks = 0;
			guestAllyPendingTicks = 0;
			bufferedHeroQueue = null;
			bufferedAllyQueue = null;
			frozen = false;
			checkpointCounter = 0;
			hashPendingCheck = -1;
			localCheckHash = null;
			remoteCheckNum = -1;
			remoteCheckHash = null;
			checkResolved = true;
			desyncWarned = false;
			lastCheckOk = -1;
			lastDesyncCheck = -1;
		}
	}

	//***
	// Queue state, for the GameScene co-op controls
	//***

	//total queued time for the local player's character, in ticks:
	//in-flight action remainder + live queue + pending appends.
	//Exact float time (a hasted step is a third of a tick, and so
	//on); the UI formats it to two decimals.
	public static float localTicks() {
		return totalTicks(role != Role.GUEST);
	}

	public static float partnerTicks() {
		return totalTicks(role == Role.GUEST);
	}

	private static float totalTicks(boolean heroSide) {
		float pending;
		synchronized (queueLock) {
			pending = role == Role.HOST
					? (heroSide ? hostHeroPendingTicks : hostAllyPendingTicks)
					: (heroSide ? guestHeroPendingTicks : guestAllyPendingTicks);
		}
		return simTicks(heroSide) + pending;
	}

	//the local player's not-yet-merged appends, in ticks: what the
	//clear (X) button can still take back
	public static float localPendingTicks() {
		synchronized (queueLock) {
			return role == Role.HOST ? hostHeroPendingTicks : guestAllyPendingTicks;
		}
	}

	public static boolean isFrozen() {
		synchronized (queueLock) {
			return frozen;
		}
	}

	//***
	// Building queues: appends go to the host's pending buffer
	//***

	//input from the local player, for their own character (the hero
	//on the host, player 2's character on the guest). Never applied
	//directly and never touches a live queue: it becomes a pending
	//append on the host, which merges at the next freeze point (or
	//right away, if the game is already frozen).
	public static void submitLocalInput(String kind, int cell) {
		if (!active) return;
		if (role == Role.HOST) {
			synchronized (queueLock) {
				pendingHeroQueue.add(new Order(kind, cell));
				recomputePendingTicksLocked();
			}
			broadcastQueueInfo();
			hostMergeAndMaybeRelease();
		} else if (role == Role.GUEST) {
			//the guest holds no queues of its own: the host appends
			//on receipt and its queueInfo corrects the guest's
			//display
			netSend("{\"type\":\"qadd\",\"order\":\""
					+ encodeOrder(new Order(kind, cell)) + "\"}");
		}
	}

	//the clear (X) button: takes back the local player's pending
	//appends. Live queues belong to the running simulation and are
	//never cleared from outside it.
	public static void clearLocalQueue() {
		if (!active) return;
		if (role == Role.HOST) {
			synchronized (queueLock) {
				pendingHeroQueue.clear();
				recomputePendingTicksLocked();
			}
			broadcastQueueInfo();
		} else if (role == Role.GUEST) {
			netSend("{\"type\":\"qclear\"}");
		}
	}

	//host only: tell the guest both pending tick totals after any
	//change, so both clients display the same numbers
	private static void broadcastQueueInfo() {
		if (!active || role != Role.HOST) return;
		float hero, ally;
		synchronized (queueLock) {
			hero = hostHeroPendingTicks;
			ally = hostAllyPendingTicks;
		}
		netSend("{\"type\":\"queueInfo\",\"heroPending\":\"" + fmt2(hero)
				+ "\",\"allyPending\":\"" + fmt2(ally) + "\"}");
	}

	//***
	// Feeding: the characters' in-sim input points
	//***

	private static Order pollLive(boolean heroSide) {
		synchronized (queueLock) {
			ArrayList<Order> q = heroSide ? liveHeroQueue : liveAllyQueue;
			return q.isEmpty() ? null : q.remove(0);
		}
	}

	//called on the actor thread from Hero.act()'s input point:
	//consume the hero's next queued order, if any. A cell order is
	//set up exactly as a tap would set it up (Hero.handle), and the
	//caller executes one step of it in the same act() call; a wait
	//order spends its time here via Hero.rest, exactly like the
	//wait button. Returns false when the queue is empty (the caller
	//then parks, freezing time). O(1): a queue poll and one vanilla
	//input call, no I/O, no sleeps.
	public static boolean feedHero(Hero hero) {
		if (!active || hero == null) return false;
		Order o = pollLive(true);
		if (o == null) return false;
		if ("WAIT".equals(o.kind)) {
			hero.rest(false);
			return true;
		}
		hero.handle(o.cell);
		return true;
	}

	//called on the actor thread from PlayerAlly.act()'s input point:
	//consume player 2's next queued order into the ally's order
	//fields, exactly as a tap would (handleCell/queueWait); the
	//caller then executes one step of it. False when the queue is
	//empty. Same O(1) contract as feedHero.
	public static boolean feedAlly(PlayerAlly ally) {
		if (!active || ally == null) return false;
		Order o = pollLive(false);
		if (o == null) return false;
		if ("WAIT".equals(o.kind)) {
			ally.queueWait();
			return true;
		}
		return ally.handleCell(o.cell);
	}

	//***
	// Freezes and checkpoints
	//***

	//called on the actor thread when a session character parks for
	//input with an empty queue: the simulation is now frozen at an
	//identical logical state on both clients. The first park of a
	//freeze episode runs the checkpoint; then the host merges its
	//pending appends and broadcasts the live queues, and the guest
	//applies any buffered broadcast. Either way, if both queues end
	//up non-empty the freeze is over and the parked character is
	//released.
	public static void onCharacterParked() {
		if (!active) return;
		boolean firstPark;
		synchronized (queueLock) {
			firstPark = !frozen;
			frozen = true;
		}
		if (firstPark) {
			beginCheckpoint();
		}
		if (role == Role.HOST) {
			hostMergeAndMaybeRelease();
		} else {
			guestApplyBufferedAndMaybeRelease();
		}
	}

	//host only, and only while frozen: fold the pending appends into
	//the live queues, broadcast the result, and if both queues are
	//non-empty end the freeze by releasing the parked character.
	//Called at the host's own park and whenever an append arrives
	//while frozen.
	private static void hostMergeAndMaybeRelease() {
		String msg;
		boolean release;
		synchronized (queueLock) {
			if (!active || role != Role.HOST || !frozen) return;
			liveHeroQueue.addAll(pendingHeroQueue);
			liveAllyQueue.addAll(pendingAllyQueue);
			pendingHeroQueue.clear();
			pendingAllyQueue.clear();
			hostHeroPendingTicks = 0;
			hostAllyPendingTicks = 0;
			msg = "{\"type\":\"queues\",\"hero\":" + encodeOrders(liveHeroQueue)
					+ ",\"ally\":" + encodeOrders(liveAllyQueue) + "}";
			release = !liveHeroQueue.isEmpty() && !liveAllyQueue.isEmpty();
			if (release) frozen = false;
		}
		netSend(msg);
		broadcastQueueInfo();
		if (release) releaseParked();
	}

	//guest only: apply the buffered queues broadcast, if we are at a
	//freeze point. If both queues end up non-empty, end the freeze
	//by releasing the parked character.
	private static void guestApplyBufferedAndMaybeRelease() {
		boolean release;
		synchronized (queueLock) {
			if (!active || role != Role.GUEST || !frozen) return;
			if (bufferedHeroQueue != null) {
				liveHeroQueue.clear();
				liveHeroQueue.addAll(bufferedHeroQueue);
				liveAllyQueue.clear();
				liveAllyQueue.addAll(bufferedAllyQueue);
				bufferedHeroQueue = null;
				bufferedAllyQueue = null;
			}
			release = !liveHeroQueue.isEmpty() && !liveAllyQueue.isEmpty();
			if (release) frozen = false;
		}
		if (release) releaseParked();
	}

	//releases whichever character is parked: next() is a no-op for
	//an actor that isn't the parked one, and for the parked one it
	//is the only exit from the park (the render thread's update
	//loop then wakes the actor thread, as with ordinary input)
	private static void releaseParked() {
		if (Dungeon.hero != null) {
			Dungeon.hero.next();
		}
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally != null) {
			ally.next();
		}
	}

	//both sides hash the frozen state once per freeze episode. The
	//probe draw inside the hash advances the shared generator, so
	//this must happen exactly once per episode per client, here and
	//nowhere else.
	private static void beginCheckpoint() {
		String hash = CoopState.stateHashHex();
		final long n;
		boolean armedResolved;
		synchronized (queueLock) {
			n = ++checkpointCounter;
			hashPendingCheck = n;
			desyncWarned = false;
			if (role == Role.HOST) {
				localCheckHash = hash;
				checkResolved = false;
				armedResolved = false;
			} else {
				localCheckHash = null;
				//a confirmation for this checkpoint may have beaten
				//our own park here (the host can resolve as soon as
				//it has both hashes, and its park can precede ours)
				armedResolved = lastCheckOk == n || lastDesyncCheck == n;
				checkResolved = armedResolved;
			}
			if (remoteCheckNum != n) {
				remoteCheckHash = null;
			}
		}
		if (role == Role.GUEST) {
			netSend("{\"type\":\"checkHash\",\"check\":" + n
					+ ",\"hash\":\"" + hash + "\"}");
			if (!armedResolved) startCheckWatchdog(n);
		} else {
			boolean resolveNow;
			synchronized (queueLock) {
				resolveNow = remoteCheckNum == n && remoteCheckHash != null;
			}
			if (resolveNow) {
				resolveCheck(n);
			} else {
				startCheckWatchdog(n);
			}
		}
	}

	//host only: once both sides' hashes for a checkpoint are in,
	//compare them and tell the guest the verdict
	private static void resolveCheck(long n) {
		String local, remote;
		boolean equal;
		synchronized (queueLock) {
			if (checkResolved || hashPendingCheck != n) return;
			local = localCheckHash;
			remote = remoteCheckHash;
			if (local == null || remote == null) return;
			equal = local.equals(remote);
			checkResolved = true;
			if (!equal) desyncWarned = true;
		}
		if (equal) {
			netSend("{\"type\":\"checkOk\",\"check\":" + n + "}");
		} else {
			GLog.w("Desync at checkpoint " + n + ": the two games have diverged!");
			netSend("{\"type\":\"desync\",\"check\":" + n + "}");
			fireListenerDesync(n);
		}
	}

	//if the partner's half of a checkpoint doesn't arrive in time,
	//say so: silence here would look exactly like sync
	private static void startCheckWatchdog(final long n) {
		Thread t = new Thread(() -> {
			sleep(15_000);
			synchronized (queueLock) {
				if (!active || checkResolved || hashPendingCheck != n) return;
				checkResolved = true; //warn only once per checkpoint
			}
			GLog.w("Partner did not confirm sync for checkpoint " + n + ".");
		}, "CoopCheckWatchdog");
		t.setDaemon(true);
		t.start();
	}

	//***
	// Interrupts
	//***

	//called from the simulation's interrupt funnels (see Hero.damage,
	//Hero.checkVisibleMobs, Char.hit, PlayerAlly.interruptMove and
	//PlayerAlly.act's new-enemy branch) when an interrupt cancels
	//either character's action: damage, an attack attempt, a newly
	//seen enemy. Both clients' simulations fire this at the same
	//logical point, so both zero their queues identically with no
	//network message involved: the live queues here, and on the host
	//the pending buffer too (the guest's pending is just qadds in
	//flight; one landing after the host's zero is a new append in a
	//changed world, and the freeze checkpoint will catch anything
	//it corrupts). The interrupted character's own action is
	//already cancelled by the game's mechanics; the other character
	//finishes its current action, then parks at its empty queue.
	//Runs on the actor thread: keep it brief and synchronized.
	public static void noteInterrupt() {
		if (!active) return;
		boolean cleared;
		synchronized (queueLock) {
			cleared = !liveHeroQueue.isEmpty() || !liveAllyQueue.isEmpty();
			liveHeroQueue.clear();
			liveAllyQueue.clear();
			if (role == Role.HOST) {
				cleared = cleared || !pendingHeroQueue.isEmpty() || !pendingAllyQueue.isEmpty();
				pendingHeroQueue.clear();
				pendingAllyQueue.clear();
				hostHeroPendingTicks = 0;
				hostAllyPendingTicks = 0;
			} else {
				//a queues broadcast sent before the interrupt must
				//not resurrect what was just zeroed when applied
				bufferedHeroQueue = null;
				bufferedAllyQueue = null;
			}
		}
		if (cleared) {
			GLog.w("Interrupted: both queues cleared.");
			if (role == Role.HOST) broadcastQueueInfo();
		}
	}

	//***
	// Tick accounting, for the queue readout
	//***

	//in-flight action remainder + live queue cost for one character,
	//computed from the current simulation state. Both clients hold
	//identical state and run this same code, so both readouts agree,
	//up to the in-flight estimates noted inline.
	private static float simTicks(boolean heroSide) {
		if (Dungeon.level == null) return 0;
		ArrayList<Order> queue;
		synchronized (queueLock) {
			queue = new ArrayList<>(heroSide ? liveHeroQueue : liveAllyQueue);
		}
		Char ch;
		int from;
		float total = 0;
		if (heroSide) {
			Hero hero = Dungeon.hero;
			if (hero == null || !hero.isAlive()) return 0;
			ch = hero;
			from = hero.pos;
			if (hero.curAction instanceof HeroAction.Move) {
				int dst = ((HeroAction.Move) hero.curAction).dst;
				total += cellCost(hero, from, dst);
				from = dst;
			} else if (hero.curAction instanceof HeroAction.Attack) {
				Char target = ((HeroAction.Attack) hero.curAction).target;
				if (target != null) {
					total += cellCost(hero, from, target.pos);
					from = target.pos;
				}
			} else if (hero.curAction != null) {
				//any other action (pickup, unlock, interact, ...):
				//a flat one-tick estimate, chained from its target
				total += Actor.TICK;
				int dst = ((HeroAction) hero.curAction).dst;
				if (dst >= 0) from = dst;
			}
		} else {
			PlayerAlly ally = PlayerAlly.findAlly();
			if (ally == null || !ally.isAlive()) return 0;
			ch = ally;
			from = ally.pos;
			if (ally.waitIsQueued()) {
				total += Actor.TICK;
			} else {
				int target = ally.inFlightTargetCell();
				if (target >= 0) {
					total += cellCost(ally, from, target);
					from = target;
				}
			}
		}
		for (Order o : queue) {
			if ("WAIT".equals(o.kind)) {
				total += Actor.TICK;
			} else {
				total += cellCost(ch, from, o.cell);
				from = o.cell;
			}
		}
		return total;
	}

	//host only: recompute both pending tick totals. Caller must hold
	//queueLock. The totals chain from wherever each character's
	//committed actions end, so an append's cost is priced against
	//the position the character will actually start it from.
	private static void recomputePendingTicksLocked() {
		if (role != Role.HOST) return;
		hostHeroPendingTicks = pendingTicks(true);
		hostAllyPendingTicks = pendingTicks(false);
	}

	private static float pendingTicks(boolean heroSide) {
		ArrayList<Order> pending;
		synchronized (queueLock) {
			pending = new ArrayList<>(heroSide ? pendingHeroQueue : pendingAllyQueue);
		}
		if (pending.isEmpty() || Dungeon.level == null) return 0;
		Char ch = heroSide ? Dungeon.hero : PlayerAlly.findAlly();
		if (ch == null || !ch.isAlive()) return 0;
		int from = chainEndCell(heroSide, ch);
		float total = 0;
		for (Order o : pending) {
			if ("WAIT".equals(o.kind)) {
				total += Actor.TICK;
			} else {
				total += cellCost(ch, from, o.cell);
				from = o.cell;
			}
		}
		return total;
	}

	//where a character's already-committed chain ends: its
	//in-flight destination, then each live order's destination
	private static int chainEndCell(boolean heroSide, Char ch) {
		int from = ch.pos;
		if (heroSide) {
			Hero hero = (Hero) ch;
			if (hero.curAction instanceof HeroAction.Move) {
				from = ((HeroAction.Move) hero.curAction).dst;
			} else if (hero.curAction instanceof HeroAction.Attack) {
				Char target = ((HeroAction.Attack) hero.curAction).target;
				if (target != null) from = target.pos;
			}
		} else {
			int target = ((PlayerAlly) ch).inFlightTargetCell();
			if (target >= 0) from = target;
		}
		synchronized (queueLock) {
			for (Order o : (heroSide ? liveHeroQueue : liveAllyQueue)) {
				if (!"WAIT".equals(o.kind)) from = o.cell;
			}
		}
		return from;
	}

	//cost of one cell order for a character standing at fromCell.
	//If the cell holds an enemy, the order plays out as a walk up
	//to the enemy plus one attack, so it costs the walk to beside
	//the enemy plus the character's own attack time; otherwise it
	//costs the walk. Unreachable targets cost 0: the order will
	//fizzle at feed time, exactly as a tap on an unreachable cell
	//fizzles in local play.
	private static float cellCost(Char ch, int fromCell, int cell) {
		if (Dungeon.level == null || fromCell < 0 || cell < 0
				|| fromCell >= Dungeon.level.length() || cell >= Dungeon.level.length()) {
			return 0;
		}
		int[] dist = bfsDistances(ch, fromCell, cell);
		int steps = stepsTo(dist, cell);
		Char target = Actor.findChar(cell);
		if (target != null && target != ch && target.alignment == Char.Alignment.ENEMY) {
			return (steps < 0 ? 0 : steps * stepTime(ch)) + attackTime(ch);
		}
		return steps < 0 ? 0 : steps * stepTime(ch);
	}

	//steps from the distance map to a cell, or to beside it when
	//the cell itself can't be entered (occupied, most often): the
	//walk ends adjacent in that case. -1 when neither is reachable.
	private static int stepsTo(int[] dist, int cell) {
		if (dist[cell] >= 0) return dist[cell];
		Level level = Dungeon.level;
		int width = level.width();
		int x = cell % width;
		int y = cell / width;
		int best = -1;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dy = -1; dy <= 1; dy++) {
				if (dx == 0 && dy == 0) continue;
				int nx = x + dx, ny = y + dy;
				if (nx < 0 || ny < 0 || nx >= width || ny >= level.height()) continue;
				int d = dist[ny * width + nx];
				if (d >= 0 && (best < 0 || d < best)) best = d;
			}
		}
		return best;
	}

	//shortest-path distances from a cell over the level, from a
	//private breadth-first search (local arrays only). The game's
	//PathFinder keeps its distance map in shared statics, which the
	//render and network threads must never touch while the actor
	//thread is pathfinding for real; a plain BFS over the same
	//passable grid reports the same step counts PathFinder.find
	//would. The grid mirrors the character's own pathing: the hero
	//paths only through explored floor (as its getCloser builds
	//it), mobs path anywhere passable, and other characters block
	//their cells.
	private static int[] bfsDistances(Char ch, int from, int targetCell) {
		Level level = Dungeon.level;
		int len = level.length();
		int width = level.width();
		boolean[] passable = new boolean[len];
		for (int i = 0; i < len; i++) {
			passable[i] = level.passable[i]
					&& (!(ch instanceof Hero) || level.visited[i] || level.mapped[i]);
		}
		for (Char other : Actor.chars()) {
			if (other != ch) {
				passable[other.pos] = false;
			}
		}
		passable[from] = true;

		int[] dist = new int[len];
		Arrays.fill(dist, -1);
		ArrayDeque<Integer> queue = new ArrayDeque<>();
		dist[from] = 0;
		queue.add(from);
		while (!queue.isEmpty()) {
			int cell = queue.poll();
			int x = cell % width;
			int y = cell / width;
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					if (dx == 0 && dy == 0) continue;
					int nx = x + dx, ny = y + dy;
					if (nx < 0 || ny < 0 || nx >= width || ny >= level.height()) continue;
					int n = ny * width + nx;
					if (dist[n] < 0 && passable[n]) {
						dist[n] = dist[cell] + 1;
						queue.add(n);
					}
				}
			}
		}
		return dist;
	}

	//time one step of movement takes this character right now: the
	//same 1/speed its own move code spends (Hero.getCloser and
	//PlayerAlly.act both spend 1/speed per step). Speed effects
	//(haste, cripple, ...) are inside speed(), so a hasted step
	//costs its real fraction of a tick.
	private static float stepTime(Char ch) {
		return 1f / ch.speed();
	}

	//time one attack takes this character: the same attackDelay()
	//its onAttackComplete spends (the hero's includes its weapon's
	//speed factor)
	private static float attackTime(Char ch) {
		if (ch instanceof Hero) return ((Hero) ch).attackDelay();
		if (ch instanceof Mob) return ((Mob) ch).attackDelay();
		return Actor.TICK;
	}

	//tick totals travel and display at two decimals, exactly (no
	//rounding up to whole ticks): four hasted steps at a third of
	//a tick each are "1.33" on both clients.
	private static String fmt2(float v) {
		return String.format(Locale.US, "%.2f", v);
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

	private static void fireListenerDesync(long check) {
		Listener l = listener;
		if (l != null) postToRender(() -> l.onDesync(check));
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

	private static float jsonFloat(String line, String key, float fallback) {
		String v = jsonStr(line, key);
		if (v == null) return fallback;
		try {
			return Float.parseFloat(v);
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	//orders travel as strings: "C:<cell>" for a tap on a cell, "W"
	//for a wait; queues broadcasts carry them in arrays
	private static String encodeOrder(Order o) {
		if ("WAIT".equals(o.kind)) {
			return "W";
		}
		return "C:" + o.cell;
	}

	private static String encodeOrders(ArrayList<Order> orders) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < orders.size(); i++) {
			if (i > 0) sb.append(',');
			sb.append('"').append(encodeOrder(orders.get(i))).append('"');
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
		if (s == null) {
			return null;
		}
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
