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
import java.util.HashMap;
import java.util.HashSet;
import java.util.TreeMap;
import java.util.function.Consumer;

//multiplayer fork (phase 3): an online co-op session over the relay,
//using input lockstep. Both clients run the full simulation; only
//player inputs cross the network. The host assigns every input a
//sequence number and broadcasts it as an order; both clients apply
//orders strictly in sequence through the applier thread, driving the
//characters exactly the way the determinism harness does. Every 10th
//order both sides compare a state hash and report desyncs.
//Entirely inert when no session is active.
public class CoopSession {

	public enum Role { HOST, GUEST }

	//UI-facing session events. All callbacks fire on the render thread.
	public interface Listener {
		void onPeerJoined();
		void onPeerLeft();
		void onDesync(long seq);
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
	// Hooks, called from the same places as CoopHarness's hooks
	//***

	//called from Dungeon.init() right after CoopHarness.onRunInit()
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

	//called from GameScene.create() right after
	//CoopHarness.onGameSceneCreate()
	public static void onGameSceneCreate() {
		if (!active) return;

		//Dungeon.init() calls Random.resetGenerators() after onRunInit(),
		//discarding the seeded base generator, so seed it again now that
		//the run is live (same fix as the harness hook)
		Random.seedBase(Dungeon.seed);

		startApplierOnce();

		if (role == Role.HOST && !started && guestPresent) {
			sendStart();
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
		resetPipeline();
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
		resetPipeline();
		intentionalClose = false;
		partnerHintShown = false;
		handshake = 2;
		pendingOnError = onError;
		final String room = code;
		connectAsync(() -> netSend("{\"type\":\"join\",\"room\":\"" + esc(room) + "\"}"));
	}

	public static void endSession() {
		intentionalClose = true;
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
		resetPipeline();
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

	private static void onPeerGone() {
		GLog.w("partner disconnected");
		Listener l = listener;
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
			case "start": {
				if (role != Role.GUEST || started) return;
				started = true;
				pendingSeed = jsonLong(line, "seed", 0);
				pendingHeroClass = parseHeroClass(jsonStr(line, "heroClass"));
				pendingStart = true;
				postToRender(CoopSession::autoStartGuestRun);
				break;
			}
			case "input": {
				if (role != Role.HOST) return;
				String kind = jsonStr(line, "kind");
				if (kind == null) return;
				assignOrder("ally", kind, jsonInt(line, "cell", -1));
				break;
			}
			case "order": {
				long seq = jsonLong(line, "seq", -1);
				String charName = jsonStr(line, "char");
				String kind = jsonStr(line, "kind");
				if (seq <= 0 || charName == null || kind == null) return;
				enqueueOrder(seq, new Order(charName, kind, jsonInt(line, "cell", -1)));
				break;
			}
			case "hash": {
				if (role != Role.HOST) return;
				long seq = jsonLong(line, "seq", -1);
				String hash = jsonStr(line, "hash");
				if (seq <= 0 || hash == null) return;
				synchronized (hashLock) {
					remoteHashes.put(seq, hash);
				}
				checkHash(seq);
				break;
			}
			case "desync": {
				if (role != Role.GUEST) return;
				long seq = jsonLong(line, "seq", -1);
				GLog.w("Desync at order " + seq + ": the two games have diverged!");
				fireListenerDesync(seq);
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
	//is forced in Dungeon.init via onRunInit. Mirrors the harness's
	//auto-start in CoopHarness.onTitleScene.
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
	// The lockstep order pipeline
	//***

	private static class Order {
		final String charName; //"hero" or "ally"
		final String kind;     //"CELL" or "WAIT"
		final int cell;

		Order(String charName, String kind, int cell) {
			this.charName = charName;
			this.kind = kind;
			this.cell = cell;
		}
	}

	private static final Object pipelineLock = new Object();
	private static final TreeMap<Long, Order> pending = new TreeMap<>();
	private static long lastSeq = 0;      //host only: last sequence assigned
	private static long nextApplySeq = 1; //next sequence to apply, both sides
	private static boolean applierStarted = false;

	private static void resetPipeline() {
		synchronized (pipelineLock) {
			pending.clear();
			lastSeq = 0;
			nextApplySeq = 1;
		}
		synchronized (hashLock) {
			localHashes.clear();
			remoteHashes.clear();
			desyncReported.clear();
		}
	}

	//input from the local player, for their own character (the hero on
	//the host, player 2's character on the guest). Never applied
	//directly: it becomes an order in the shared sequence.
	public static void submitLocalInput(String kind, int cell) {
		if (!active || net == null) return;
		if (role == Role.HOST) {
			assignOrder("hero", kind, cell);
		} else if (role == Role.GUEST) {
			netSend("{\"type\":\"input\",\"kind\":\"" + kind + "\",\"cell\":" + cell + "}");
		}
	}

	//host only: give an input the next sequence number, broadcast it
	//as an order, and queue it locally, all as one step
	private static void assignOrder(String charName, String kind, int cell) {
		long seq;
		synchronized (pipelineLock) {
			seq = ++lastSeq;
			pending.put(seq, new Order(charName, kind, cell));
			pipelineLock.notifyAll();
		}
		netSend("{\"type\":\"order\",\"seq\":" + seq
				+ ",\"char\":\"" + charName + "\""
				+ ",\"kind\":\"" + kind + "\""
				+ ",\"cell\":" + cell + "}");
	}

	private static void enqueueOrder(long seq, Order order) {
		synchronized (pipelineLock) {
			pending.put(seq, order);
			pipelineLock.notifyAll();
		}
	}

	private static void startApplierOnce() {
		synchronized (pipelineLock) {
			if (applierStarted) return;
			applierStarted = true;
		}
		Thread t = new Thread(CoopSession::applyLoop, "CoopOrderApplier");
		t.setDaemon(true);
		t.start();
	}

	//applies orders strictly in sequence, one at a time. This is the
	//only place session orders are ever applied.
	private static void applyLoop() {
		while (true) {
			Order order = null;
			long seq = -1;
			synchronized (pipelineLock) {
				if (active && Dungeon.hero != null && Dungeon.level != null) {
					order = pending.get(nextApplySeq);
					if (order != null) {
						seq = nextApplySeq;
						pending.remove(nextApplySeq);
					}
				}
			}
			if (order == null) {
				sleep(15);
				continue;
			}

			applyOrder(order);

			synchronized (pipelineLock) {
				nextApplySeq = seq + 1;
			}

			if (seq % 10 == 0) {
				hashCheckpoint(seq);
			}
		}
	}

	//drives one order's character the way a player's input would,
	//mirroring CoopHarness.runOrder: control sits with the acting
	//character while the order runs, then returns to the local
	//player's character
	private static void applyOrder(Order order) {
		PlayerAlly ally = PlayerAlly.findAlly();
		boolean allyTarget = "ally".equals(order.charName);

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

		//then wait for the whole simulation to settle (hero parked
		//with nothing in progress, player 2's character without
		//orders) before the next order or a hash checkpoint, so hash
		//points here mean exactly what they mean in the determinism
		//harness: a fully quiesced state on both clients
		long settleDeadline = System.currentTimeMillis() + 30_000;
		while (System.currentTimeMillis() < settleDeadline) {
			PlayerAlly a = PlayerAlly.findAlly();
			boolean heroSettled = Dungeon.hero == null
					|| (Dungeon.hero.ready && Dungeon.hero.curAction == null);
			boolean allySettled = a == null || !a.hasOrders();
			if (heroSettled && allySettled) break;
			//release the hero's park so a still-busy ally's turns run
			if (heroSettled) {
				Dungeon.hero.next();
			}
			sleep(15);
		}
	}

	//***
	// Periodic hash checks (every 10th applied order)
	//***

	private static final Object hashLock = new Object();
	private static final HashMap<Long, String> localHashes = new HashMap<>();
	private static final HashMap<Long, String> remoteHashes = new HashMap<>();
	private static final HashSet<Long> desyncReported = new HashSet<>();

	private static void hashCheckpoint(long seq) {
		String hash = CoopHarness.stateHashHex();
		if (role == Role.HOST) {
			synchronized (hashLock) {
				localHashes.put(seq, hash);
			}
			checkHash(seq);
		} else if (role == Role.GUEST) {
			netSend("{\"type\":\"hash\",\"seq\":" + seq + ",\"hash\":\"" + hash + "\"}");
		}
	}

	//host only: once both sides' hashes for a sequence are in, compare
	private static void checkHash(long seq) {
		synchronized (hashLock) {
			String local = localHashes.get(seq);
			String remote = remoteHashes.get(seq);
			if (local == null || remote == null) return;
			localHashes.remove(seq);
			remoteHashes.remove(seq);
			if (local.equals(remote)) return;
			if (!desyncReported.add(seq)) return;
		}
		GLog.w("Desync at order " + seq + ": the two games have diverged!");
		netSend("{\"type\":\"desync\",\"seq\":" + seq + "}");
		fireListenerDesync(seq);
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

	private static void fireListenerDesync(long seq) {
		Listener l = listener;
		if (l != null) postToRender(() -> l.onDesync(seq));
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
}
