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
//play would park it for input), feeds its one slotted action
//instead: the hero from player 1's slot in Hero.act(), player 2's
//character from its slot in PlayerAlly.act(). The action is
//executed by the game's own action code, one step per turn, so
//both players advance simultaneously, interleaved with enemies by
//accumulated time, at their real speeds.
//
//Like the base game, each player has ONE current action, not a
//list: a fresh click replaces the previous action. A click for a
//character with nothing in flight replaces its pending slot (which
//becomes the live slot at the next freeze merge); a click for a
//character mid-action becomes a redirect, broadcast by the host
//with the in-flight action's serial and an effective time a short
//delay out, and applied in-sim at the first actuation at or after
//that time, exactly like a click landing mid-action in local play.
//
//A character with no action to feed parks, exactly like a local
//player who hasn't clicked yet, and a parked character freezes the
//whole actor thread: time stops for everyone until both characters
//have work again. A park is a freeze point. Every park runs a
//checkpoint (both clients hash the state and cross-check for
//desyncs; the checkpoint number is the park count, which is a
//deterministic simulation quantity, unlike freeze episodes), and
//the host uses the freeze to merge
//the players' pending slots into the live slots and broadcast
//them; a parked character is released when it has a live action
//and the other character has work (a live action or one in
//flight), and play resumes.
//
//Inputs never touch the live slots directly. The host sequences
//every input (its own directly, the guest's via qadd messages)
//into a pending slot or a redirect, and pending slots merge into
//the live slots only at freeze points, so the live slots change
//only at identical logical points on both clients (in-sim
//consumption, in-sim interrupt zeroing, and the freeze broadcast).
//An interrupt for either character (damage, an attack whiff, a
//newly seen enemy) zeroes both live slots, the host's pending
//slots, and any stored redirects, in-sim, identically on both
//clients. Entirely inert when no session is active.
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
				//host only: the guest's click for player 2's
				//character. The host sequences it like its own
				//inputs: a pending-slot replace, or a redirect when
				//the character is mid-action. Nothing merges into
				//the live slots outside freeze points.
				if (role != Role.HOST) return;
				Order o = decodeOrder(jsonStr(line, "order"));
				if (o == null) return;
				hostSequenceInput(false, o);
				break;
			}
			case "qclear": {
				//host only: the guest takes back its pending slot
				//and any stored redirect for its character. Live
				//slots belong to the running simulation and are
				//never cleared from outside it.
				if (role != Role.HOST) return;
				synchronized (queueLock) {
					pendingAlly = null;
					allyRedirect = null;
					recomputePendingTicksLocked();
				}
				broadcastQueueInfo();
				break;
			}
			case "redirect": {
				//guest only: the host sequenced a click against a
				//character's in-flight action. Stored as-is; the
				//in-sim apply check decides if and when it lands,
				//identically on both clients. (The host stores its
				//own copy at sequencing time, through the same
				//storeRedirect path.)
				if (role != Role.GUEST) return;
				String ch = jsonStr(line, "char");
				long serial = jsonLong(line, "serial", -1);
				float at = jsonFloat(line, "at", -1);
				Order o = decodeOrder(jsonStr(line, "order"));
				if (ch == null || serial < 0 || at < 0 || o == null) return;
				if (ch.equals("hero")) {
					storeRedirect(true, serial, at, o);
				} else if (ch.equals("ally")) {
					storeRedirect(false, serial, at, o);
				}
				break;
			}
			case "queueInfo": {
				//guest only: the host's pending-append tick totals,
				//so the guest's readout can include pending slots that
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
				//guest only: the live slots as merged by the host at
				//a freeze point, one order per character at most
				//(the arrays carry 0 or 1 elements). Buffered on
				//receipt, and applied only at our own freeze point
				//(or immediately if we are already frozen there),
				//which is the same logical point the host broadcast
				//from. Applying it mid-flow could skip a park the
				//host's checkpoint expects.
				if (role != Role.GUEST) return;
				ArrayList<Order> heroOrders = parseOrders(line, "hero");
				ArrayList<Order> allyOrders = parseOrders(line, "ally");
				synchronized (queueLock) {
					bufferedHero = heroOrders.isEmpty() ? null : heroOrders.get(0);
					bufferedAlly = allyOrders.isEmpty() ? null : allyOrders.get(0);
					bufferedQueuesPresent = true;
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
					remoteCheckHashes.put(n, hash);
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
	// Action slots
	//***

	//one slotted order for a character. Whose character it belongs
	//to is implied by which slot holds it, so it only needs its
	//kind ("CELL" or "WAIT") and, for CELL, the target cell.
	private static class Order {
		final String kind;
		final int cell;

		Order(String kind, int cell) {
			this.kind = kind;
			this.cell = cell;
		}
	}

	//a click sequenced against a character's in-flight action: at
	//the first actuation at or after atTime whose in-flight action
	//still carries serial, the action is replaced by order. Stored
	//identically on both clients (the host at sequencing time, the
	//guest on receipt), and evaluated only in-sim, so both clients
	//switch at the identical step.
	private static class Redirect {
		final long serial;
		final float atTime;
		final Order order;

		Redirect(long serial, float atTime, Order order) {
			this.serial = serial;
			this.atTime = atTime;
			this.order = order;
		}
	}

	//how far past the in-flight character's current time a
	//redirect takes effect, in time units: enough slack for the
	//broadcast to reach the guest before the effective actuation,
	//short enough to feel like the click landed mid-action
	private static final float REDIRECT_DELAY = 1.5f;

	private static final Object queueLock = new Object();

	//the live slots, identical on both clients: the one action
	//each character will feed next, or null. They are consumed only
	//at the characters' in-sim input points, zeroed only by in-sim
	//interrupts, and replaced only by the host's freeze broadcasts
	//(applied at freeze points), so both clients always feed from
	//the same action at the same logical points.
	private static Order liveHero = null;
	private static Order liveAlly = null;

	//host only: the players' latest clicks that haven't merged
	//yet, one per character (a new click replaces the slot). The
	//host's own inputs land here directly; the guest's arrive as
	//qadd messages. They merge into the live slots only while
	//frozen.
	private static Order pendingHero = null;
	private static Order pendingAlly = null;
	//the host's tick totals for the pending slots, recomputed on
	//every mutation and carried to the guest by queueInfo
	private static float hostHeroPendingTicks = 0;
	private static float hostAllyPendingTicks = 0;

	//guest only: pending tick totals from the host's queueInfo,
	//and the latest queues broadcast, buffered until a freeze
	//point (bufferedQueuesPresent distinguishes a buffered
	//broadcast whose slots are both null from no broadcast at all)
	private static float guestHeroPendingTicks = 0;
	private static float guestAllyPendingTicks = 0;
	private static Order bufferedHero = null;
	private static Order bufferedAlly = null;
	private static boolean bufferedQueuesPresent = false;

	//per-character action serials, incremented in-sim at every
	//feed (both clients feed identically, so these stay in sync),
	//and the redirects stored against them, one per character
	private static long heroActionSerial = 0;
	private static long allyActionSerial = 0;

	//per-character "has an action in flight" flags, mutated ONLY
	//in-sim at the characters' input points: a feed attempt means
	//the previous action has completed (busy = false), a
	//successful feed starts a new one (busy = true). The release
	//rule reads these instead of the characters' transient action
	//fields: those fields are sampled from input/net threads at
	//wall-clock moments that differ per client, and a character
	//whose action finished while the thread was blocked on its
	//partner's park reads as neither busy nor parked, which
	//deadlocked the release in coop13. The flags flip only when
	//the character's input point actually runs, which is exactly
	//the condition the release decision needs, and they hold
	//identical values on both clients at every logical point.
	private static boolean heroBusy = false;
	private static boolean allyBusy = false;
	private static Redirect heroRedirect = null;
	private static Redirect allyRedirect = null;

	//true while the simulation is halted at a freeze point
	private static boolean frozen = false;

	//checkpoint confirmation, one per park: both sides
	//hash the frozen state, the guest sends its hash to the host,
	//and the host answers checkOk or desync. The watchdog flags a
	//confirmation that never arrives, so silence can't pass for sync.
	private static long checkpointCounter = 0;
	private static long hashPendingCheck = -1;
	private static String localCheckHash = null;
	//host only: the guest's checkpoint hashes by checkpoint
	//number. A small map, not a single slot: the guest can be a
	//park or two ahead in wall-clock time, and a single slot
	//would drop the earlier hash before the host's matching park
	//arrives. Entries are evicted once they fall well behind.
	private static final java.util.HashMap<Long, String> remoteCheckHashes
			= new java.util.HashMap<>();
	private static boolean checkResolved = true;
	private static boolean desyncWarned = false;
	//guest only: confirmations that arrived before our own park
	//armed the checkpoint they belong to
	private static long lastCheckOk = -1;
	private static long lastDesyncCheck = -1;

	private static void resetQueueState() {
		synchronized (queueLock) {
			liveHero = null;
			liveAlly = null;
			pendingHero = null;
			pendingAlly = null;
			hostHeroPendingTicks = 0;
			hostAllyPendingTicks = 0;
			guestHeroPendingTicks = 0;
			guestAllyPendingTicks = 0;
			bufferedHero = null;
			bufferedAlly = null;
			bufferedQueuesPresent = false;
			heroActionSerial = 0;
			allyActionSerial = 0;
			heroBusy = false;
			allyBusy = false;
			heroRedirect = null;
			allyRedirect = null;
			frozen = false;
			checkpointCounter = 0;
			hashPendingCheck = -1;
			localCheckHash = null;
			remoteCheckHashes.clear();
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
	//in-flight action remainder (or a stored redirect's cost,
	//which is the player's actual intent) + live slot + pending
	//slot. Exact float time (a hasted step is a third of a tick,
	//and so on); the UI formats it to two decimals.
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

	//whether the clear (X) button has anything to take back for
	//the local player's character: a pending slot, or a stored
	//redirect that hasn't landed yet
	public static boolean localCanClear() {
		synchronized (queueLock) {
			if (role == Role.HOST) {
				return pendingHero != null || heroRedirect != null;
			}
			if (role == Role.GUEST) {
				return guestAllyPendingTicks > 0 || allyRedirect != null;
			}
			return false;
		}
	}

	public static boolean isFrozen() {
		synchronized (queueLock) {
			return frozen;
		}
	}

	//***
	// Building actions: every input is sequenced by the host
	//***

	//input from the local player, for their own character (the hero
	//on the host, player 2's character on the guest). Never applied
	//directly and never touches a live slot: the host sequences it
	//(see hostSequenceInput), on receipt for the guest's inputs.
	public static void submitLocalInput(String kind, int cell) {
		if (!active) return;
		if (role == Role.HOST) {
			hostSequenceInput(true, new Order(kind, cell));
		} else if (role == Role.GUEST) {
			//the guest holds no slots of its own: the host
			//sequences on receipt and its queueInfo corrects the
			//guest's display
			netSend("{\"type\":\"qadd\",\"order\":\""
					+ encodeOrder(new Order(kind, cell)) + "\"}");
		}
	}

	//host only: sequence one click for one character, the single
	//path both players' inputs take. If the character has an
	//action in flight, the click is a redirect against that
	//action: stored here and broadcast, to be applied in-sim at
	//the first actuation at or after the character's current time
	//plus REDIRECT_DELAY. Otherwise the click replaces the
	//character's pending slot (and drops any stale redirect left
	//over from an earlier action), merging right away if the game
	//is frozen.
	//
	//Runs on the input and net reader threads: the in-flight check
	//reads the character's action fields off-thread, as the tick
	//accounting already does. There is a narrow race if the
	//in-flight action ends between this read and the sim's next
	//feed; the serial check at apply time then drops the redirect
	//identically on both clients, and the freeze checkpoint is
	//the net for anything else.
	private static void hostSequenceInput(boolean heroSide, Order o) {
		if (!active || role != Role.HOST) return;
		Char ch = heroSide ? Dungeon.hero : PlayerAlly.findAlly();
		boolean inFlight = false;
		if (ch != null && ch.isAlive()) {
			inFlight = heroSide
					? ((Hero) ch).curAction != null
					: ((PlayerAlly) ch).hasOrders();
		}
		if (inFlight) {
			long serial;
			synchronized (queueLock) {
				serial = heroSide ? heroActionSerial : allyActionSerial;
			}
			float at = charTime(ch) + REDIRECT_DELAY;
			storeRedirect(heroSide, serial, at, o);
			netSend("{\"type\":\"redirect\",\"char\":\""
					+ (heroSide ? "hero" : "ally")
					+ "\",\"serial\":" + serial
					+ ",\"at\":" + Float.toString(at)
					+ ",\"order\":\"" + encodeOrder(o) + "\"}");
			//the redirect changes where the pending slot's chain
			//starts, so refresh the pending totals too
			synchronized (queueLock) {
				recomputePendingTicksLocked();
			}
			broadcastQueueInfo();
		} else {
			synchronized (queueLock) {
				if (heroSide) {
					pendingHero = o;
					heroRedirect = null;
				} else {
					pendingAlly = o;
					allyRedirect = null;
				}
				recomputePendingTicksLocked();
			}
			broadcastQueueInfo();
			//if the game is frozen, this click may be the one
			//that unfreezes it: merge and broadcast right away
			hostMergeAndMaybeRelease();
		}
	}

	//stores a redirect for a character, replacing any already
	//stored (a second click mid-action is the player's newer
	//intent). Called by the host at sequencing time and by the
	//guest on receipt of the broadcast: the same code path, so
	//both clients hold the same redirect.
	private static void storeRedirect(boolean heroSide, long serial, float at, Order o) {
		synchronized (queueLock) {
			Redirect r = new Redirect(serial, at, o);
			if (heroSide) {
				heroRedirect = r;
			} else {
				allyRedirect = r;
			}
		}
	}

	//a character's own clock, read off-thread: Actor.now() is the
	//time of whoever is acting right now and cooldown() is how
	//far this character's own time sits ahead of it, so the sum
	//is the character's scheduled time, the same value its
	//actuations compare Actor.now() against. (Actor's time field
	//itself is private; this is the clean public read of it.)
	private static float charTime(Char ch) {
		return Actor.now() + ch.cooldown();
	}

	//the clear (X) button: takes back the local player's pending
	//slot and any stored redirect for their character. Live slots
	//and in-flight actions belong to the running simulation and
	//are never cleared from outside it.
	public static void clearLocalQueue() {
		if (!active) return;
		if (role == Role.HOST) {
			synchronized (queueLock) {
				pendingHero = null;
				heroRedirect = null;
				recomputePendingTicksLocked();
			}
			broadcastQueueInfo();
		} else if (role == Role.GUEST) {
			//drop our stored copy now, so our own readout follows
			//the click; the host drops its copy (and the pending
			//slot) on receipt of the qclear
			synchronized (queueLock) {
				allyRedirect = null;
			}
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

	//takes a character's live slot: the slotted action, and the
	//slot is empty afterwards
	private static Order takeLive(boolean heroSide) {
		synchronized (queueLock) {
			Order o = heroSide ? liveHero : liveAlly;
			if (heroSide) {
				liveHero = null;
			} else {
				liveAlly = null;
			}
			return o;
		}
	}

	//called on the actor thread from Hero.act()'s input point:
	//consume the hero's slotted action, if any. A cell order is
	//set up exactly as a tap would set it up (Hero.handle), and the
	//caller executes one step of it in the same act() call; a wait
	//order spends its time here via Hero.rest, exactly like the
	//wait button. Returns false when the slot is empty (the caller
	//then parks, freezing time). O(1): a slot take and one vanilla
	//input call, no I/O, no sleeps.
	//
	//Every feed also mints the action's serial: redirects are
	//sequenced against the in-flight action's serial, and a
	//redirect left over from an earlier action is dropped here,
	//at the identical in-sim point on both clients.
	public static boolean feedHero(Hero hero) {
		if (!active || hero == null) return false;
		//reaching this input point means the previous action (if
		//any) has completed; a successful feed below starts the
		//next one. These flips are the release rule's busy signal.
		synchronized (queueLock) {
			heroBusy = false;
		}
		Order o = takeLive(true);
		if (o == null) return false;
		synchronized (queueLock) {
			heroBusy = true;
			heroActionSerial++;
			if (heroRedirect != null && heroRedirect.serial < heroActionSerial) {
				heroRedirect = null;
			}
		}
		if ("WAIT".equals(o.kind)) {
			hero.rest(false);
			return true;
		}
		hero.handle(o.cell);
		return true;
	}

	//called on the actor thread from PlayerAlly.act()'s input point:
	//consume player 2's slotted action into the ally's order
	//fields, exactly as a tap would (handleCell/queueWait); the
	//caller then executes one step of it. False when the slot is
	//empty. Same O(1) contract and serial minting as feedHero.
	public static boolean feedAlly(PlayerAlly ally) {
		if (!active || ally == null) return false;
		//the hero's busy-signal pattern, at the ally's input point
		synchronized (queueLock) {
			allyBusy = false;
		}
		Order o = takeLive(false);
		if (o == null) return false;
		synchronized (queueLock) {
			allyBusy = true;
			allyActionSerial++;
			if (allyRedirect != null && allyRedirect.serial < allyActionSerial) {
				allyRedirect = null;
			}
		}
		if ("WAIT".equals(o.kind)) {
			ally.queueWait();
			return true;
		}
		return ally.handleCell(o.cell);
	}

	//***
	// Redirects: replacing an in-flight action, in-sim
	//***

	//called on the actor thread from Hero.act() whenever an action
	//is in flight, before it steps: if a redirect is stored for
	//the in-flight action's serial and its time has come, replace
	//the action with the redirect's order. A cell order goes
	//through Hero.handle, which overwrites the current action
	//exactly as a mid-action click does in local play; a wait
	//order cancels the action via Hero.interrupt (the game's own
	//cancel path) and spends the wait via Hero.rest, exactly like
	//a fed wait. A redirect whose serial no longer matches is
	//stale (its action already ended) and is dropped. O(1), no
	//I/O: a lock, two comparisons, at most one vanilla input call.
	public static void applyRedirectHero(Hero hero) {
		if (!active || hero == null) return;
		Redirect r;
		synchronized (queueLock) {
			r = heroRedirect;
			if (r == null) return;
			if (r.serial != heroActionSerial) {
				heroRedirect = null;
				return;
			}
			if (Actor.now() < r.atTime) return;
			heroRedirect = null;
		}
		if ("WAIT".equals(r.order.kind)) {
			hero.interrupt();
			hero.rest(false);
		} else {
			hero.handle(r.order.cell);
		}
	}

	//called on the actor thread from PlayerAlly.act() whenever an
	//order is in flight, before it steps: the ally's counterpart
	//of applyRedirectHero. handleCell/queueWait overwrite the
	//ally's order fields, which is how local play already
	//replaces an in-progress order mid-order.
	public static void applyRedirectAlly(PlayerAlly ally) {
		if (!active || ally == null) return;
		Redirect r;
		synchronized (queueLock) {
			r = allyRedirect;
			if (r == null) return;
			if (r.serial != allyActionSerial) {
				allyRedirect = null;
				return;
			}
			if (Actor.now() < r.atTime) return;
			allyRedirect = null;
		}
		if ("WAIT".equals(r.order.kind)) {
			ally.queueWait();
		} else {
			ally.handleCell(r.order.cell);
		}
	}

	//***
	// Freezes and checkpoints
	//***

	//called on the actor thread when a session character parks for
	//input with an empty slot: the simulation is now frozen at an
	//identical logical state on both clients. The park runs a
	//checkpoint; then the host merges its
	//pending slots and broadcasts the live slots, and the guest
	//applies any buffered broadcast. Either way, the freeze ends
	//when the release rule (see computeReleaseLocked) says both
	//characters have work again.
	public static void onCharacterParked() {
		if (!active) return;
		synchronized (queueLock) {
			frozen = true;
		}
		//every park is a checkpoint (see beginCheckpoint): parks
		//are deterministic simulation events, identical on both
		//clients, so counting them keeps the checkpoint numbers
		//aligned. Freeze episodes do not: whether a park starts a
		//new episode depends on release timing, which is driven by
		//wall-clock input arrival and drifted the numbering apart
		//in coop13/14 ("did not confirm sync" for a checkpoint the
		//partner had numbered differently).
		beginCheckpoint();
		if (role == Role.HOST) {
			hostMergeAndMaybeRelease();
		} else {
			guestApplyBufferedAndMaybeRelease();
		}
	}

	//host only, and only while frozen: fold the pending slots into
	//the live slots as replacements (a pending slot replaces the
	//live one; no pending slot leaves the live one as it was, so a
	//character can keep an un-fed action across a freeze),
	//broadcast the result, and end the freeze if the release rule
	//passes. Called at the host's own park and whenever an input
	//is sequenced while frozen.
	private static void hostMergeAndMaybeRelease() {
		String msg;
		boolean release;
		synchronized (queueLock) {
			if (!active || role != Role.HOST || !frozen) return;
			if (pendingHero != null) {
				liveHero = pendingHero;
				pendingHero = null;
			}
			if (pendingAlly != null) {
				liveAlly = pendingAlly;
				pendingAlly = null;
			}
			hostHeroPendingTicks = 0;
			hostAllyPendingTicks = 0;
			msg = "{\"type\":\"queues\",\"hero\":" + encodeSlot(liveHero)
					+ ",\"ally\":" + encodeSlot(liveAlly) + "}";
			release = computeReleaseLocked();
			if (release) frozen = false;
		}
		netSend(msg);
		broadcastQueueInfo();
		if (release) releaseParked();
	}

	//guest only: apply the buffered queues broadcast, if we are at
	//a freeze point. End the freeze if the release rule passes.
	private static void guestApplyBufferedAndMaybeRelease() {
		boolean release;
		synchronized (queueLock) {
			if (!active || role != Role.GUEST || !frozen) return;
			if (bufferedQueuesPresent) {
				liveHero = bufferedHero;
				liveAlly = bufferedAlly;
				bufferedHero = null;
				bufferedAlly = null;
				bufferedQueuesPresent = false;
			}
			release = computeReleaseLocked();
			if (release) frozen = false;
		}
		if (release) releaseParked();
	}

	//the release rule, shared by the host's merge and the guest's
	//apply: the freeze ends when both characters have work, where
	//work means a live action waiting or an action in flight (a
	//character can be busy with a fed action, its slot empty,
	//while the other parks). A character that is dead or gone
	//counts as having work: there is nothing to wait for on its
	//behalf. Caller must hold queueLock.
	//
	//"In flight" is the busy flags, NOT the characters' live
	//action fields. coop13 read Hero.curAction / the ally's order
	//fields / the parked flags directly, from input and net
	//threads, at wall-clock moments that differ per client: when
	//a character's action finished while the actor thread was
	//blocked on its partner's park, that character read as
	//neither busy nor parked on one client and still busy on the
	//other, the two clients decided the same freeze differently,
	//and the refusing side deadlocked (its release required work
	//from a character whose input point could not run until the
	//release it was blocking). The busy flags flip only in-sim,
	//at the characters' input points, so both clients hold the
	//same values at every logical point and decide identically.
	private static boolean computeReleaseLocked() {
		Hero hero = Dungeon.hero;
		PlayerAlly ally = PlayerAlly.findAlly();
		boolean heroWork = liveHero != null || heroBusy
				|| hero == null || !hero.isAlive();
		boolean allyWork = liveAlly != null || allyBusy
				|| ally == null || !ally.isAlive();
		return heroWork && allyWork;
	}

	//a live slot on the wire: the queues arrays kept their shape,
	//with 0 elements for an empty slot and 1 for a slotted action
	private static String encodeSlot(Order o) {
		return o == null ? "[]" : "[\"" + encodeOrder(o) + "\"]";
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

	//both sides hash the state once per park, and the checkpoint
	//number is the park count. The probe draw inside the hash
	//advances the shared generator, so this must happen exactly
	//once per park per client, here and nowhere else: the parks
	//are the same events in the same order on both clients, so
	//the draws (and the numbers) line up.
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
			remoteCheckHashes.keySet().removeIf(k -> k < n - 8);
		}
		if (role == Role.GUEST) {
			netSend("{\"type\":\"checkHash\",\"check\":" + n
					+ ",\"hash\":\"" + hash + "\"}");
			if (!armedResolved) startCheckWatchdog(n);
		} else {
			boolean resolveNow;
			synchronized (queueLock) {
				resolveNow = remoteCheckHashes.containsKey(n);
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
			remote = remoteCheckHashes.get(n);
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
	//say so: silence here would look exactly like sync. The wait
	//is generous on purpose: pairing is by park count, and the
	//partner's matching park can legitimately lag well behind
	//this one (a long action on their side, a player thinking),
	//so the warning is only for a confirmation that never comes
	private static void startCheckWatchdog(final long n) {
		Thread t = new Thread(() -> {
			sleep(45_000);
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
	//logical point, so both zero their slots identically with no
	//network message involved: the live slots and stored redirects
	//here, and on the host the pending slots too (the guest's
	//pending is just qadds in flight; one landing after the host's
	//zero is a new click in a changed world, and the freeze
	//checkpoint will catch anything it corrupts). The interrupted
	//character's own action is already cancelled by the game's
	//mechanics; the other character finishes its current action,
	//then parks at its empty slot.
	//Runs on the actor thread: keep it brief and synchronized.
	public static void noteInterrupt() {
		if (!active) return;
		boolean cleared;
		synchronized (queueLock) {
			cleared = liveHero != null || liveAlly != null
					|| heroRedirect != null || allyRedirect != null;
			liveHero = null;
			liveAlly = null;
			heroRedirect = null;
			allyRedirect = null;
			if (role == Role.HOST) {
				cleared = cleared || pendingHero != null || pendingAlly != null;
				pendingHero = null;
				pendingAlly = null;
				hostHeroPendingTicks = 0;
				hostAllyPendingTicks = 0;
			} else {
				//a queues broadcast sent before the interrupt must
				//not resurrect what was just zeroed when applied
				bufferedHero = null;
				bufferedAlly = null;
				bufferedQueuesPresent = false;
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

	//in-flight action remainder + live slot cost for one character,
	//computed from the current simulation state. Both clients hold
	//identical state and run this same code, so both readouts agree,
	//up to the in-flight estimates noted inline. If a redirect is
	//stored against the in-flight action, its order is priced
	//instead of the in-flight remainder: it is the player's actual
	//intent, and both clients know it (the host from sequencing,
	//the guest from the broadcast, one hop later).
	private static float simTicks(boolean heroSide) {
		if (Dungeon.level == null) return 0;
		Order live;
		Redirect redirect;
		long serial;
		synchronized (queueLock) {
			live = heroSide ? liveHero : liveAlly;
			redirect = heroSide ? heroRedirect : allyRedirect;
			serial = heroSide ? heroActionSerial : allyActionSerial;
		}
		Char ch;
		int from;
		float total = 0;
		boolean inFlight;
		if (heroSide) {
			Hero hero = Dungeon.hero;
			if (hero == null || !hero.isAlive()) return 0;
			ch = hero;
			from = hero.pos;
			inFlight = hero.curAction != null;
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
			inFlight = ally.hasOrders();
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
		if (redirect != null && inFlight && redirect.serial == serial) {
			//the in-flight action is about to be replaced: price
			//the redirect's order from where the character stands
			//now, not the remainder it is abandoning
			total = 0;
			from = ch.pos;
			if ("WAIT".equals(redirect.order.kind)) {
				total += Actor.TICK;
			} else {
				total += cellCost(ch, from, redirect.order.cell);
				from = redirect.order.cell;
			}
		}
		if (live != null) {
			if ("WAIT".equals(live.kind)) {
				total += Actor.TICK;
			} else {
				total += cellCost(ch, from, live.cell);
			}
		}
		return total;
	}

	//host only: recompute both pending tick totals. Caller must hold
	//queueLock. The totals chain from wherever each character's
	//committed actions end, so a pending slot's cost is priced
	//against the position the character will actually start it
	//from.
	private static void recomputePendingTicksLocked() {
		if (role != Role.HOST) return;
		hostHeroPendingTicks = pendingTicks(true);
		hostAllyPendingTicks = pendingTicks(false);
	}

	private static float pendingTicks(boolean heroSide) {
		Order pending;
		synchronized (queueLock) {
			pending = heroSide ? pendingHero : pendingAlly;
		}
		if (pending == null || Dungeon.level == null) return 0;
		Char ch = heroSide ? Dungeon.hero : PlayerAlly.findAlly();
		if (ch == null || !ch.isAlive()) return 0;
		int from = chainEndCell(heroSide, ch);
		if ("WAIT".equals(pending.kind)) {
			return Actor.TICK;
		}
		return cellCost(ch, from, pending.cell);
	}

	//where a character's already-committed chain ends: its
	//in-flight destination (or a current redirect's destination,
	//which is set to replace the in-flight action), then the live
	//slot's destination. Mirrors simTicks' chaining, without the
	//costs.
	private static int chainEndCell(boolean heroSide, Char ch) {
		int from = ch.pos;
		boolean inFlight;
		if (heroSide) {
			Hero hero = (Hero) ch;
			inFlight = hero.curAction != null;
			if (hero.curAction instanceof HeroAction.Move) {
				from = ((HeroAction.Move) hero.curAction).dst;
			} else if (hero.curAction instanceof HeroAction.Attack) {
				Char target = ((HeroAction.Attack) hero.curAction).target;
				if (target != null) from = target.pos;
			}
		} else {
			PlayerAlly ally = (PlayerAlly) ch;
			inFlight = ally.hasOrders();
			int target = ally.inFlightTargetCell();
			if (target >= 0) from = target;
		}
		Order live;
		synchronized (queueLock) {
			Redirect redirect = heroSide ? heroRedirect : allyRedirect;
			long serial = heroSide ? heroActionSerial : allyActionSerial;
			if (redirect != null && inFlight && redirect.serial == serial
					&& !"WAIT".equals(redirect.order.kind)) {
				from = redirect.order.cell;
			}
			live = heroSide ? liveHero : liveAlly;
		}
		if (live != null && !"WAIT".equals(live.kind)) {
			from = live.cell;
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
