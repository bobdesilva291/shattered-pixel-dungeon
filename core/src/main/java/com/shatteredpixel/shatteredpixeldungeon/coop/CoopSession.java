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
import com.shatteredpixel.shatteredpixeldungeon.QuickSlot;
import com.shatteredpixel.shatteredpixeldungeon.ShatteredPixelDungeon;
import com.shatteredpixel.shatteredpixeldungeon.Statistics;
import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.blobs.Blob;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroSubClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroAction;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.items.KindOfWeapon;
import com.shatteredpixel.shatteredpixeldungeon.items.KindofMisc;
import com.shatteredpixel.shatteredpixeldungeon.items.armor.Armor;
import com.shatteredpixel.shatteredpixeldungeon.items.artifacts.Artifact;
import com.shatteredpixel.shatteredpixeldungeon.items.keys.Key;
import com.shatteredpixel.shatteredpixeldungeon.sprites.HeroSprite;
import com.shatteredpixel.shatteredpixeldungeon.ui.AttackIndicator;
import com.shatteredpixel.shatteredpixeldungeon.ui.BuffIndicator;
import com.shatteredpixel.shatteredpixeldungeon.items.potions.Potion;
import com.shatteredpixel.shatteredpixeldungeon.items.rings.Ring;
import com.shatteredpixel.shatteredpixeldungeon.items.scrolls.Scroll;
import com.shatteredpixel.shatteredpixeldungeon.journal.Notes;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.levels.Terrain;
import com.shatteredpixel.shatteredpixeldungeon.levels.features.LevelTransition;
import com.shatteredpixel.shatteredpixeldungeon.levels.traps.Trap;
import com.shatteredpixel.shatteredpixeldungeon.plants.Plant;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.TitleScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite;
import com.shatteredpixel.shatteredpixeldungeon.sprites.PlayerAllySprite;
import com.shatteredpixel.shatteredpixeldungeon.ui.QuickSlotButton;
import com.shatteredpixel.shatteredpixeldungeon.ui.Toolbar;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.watabou.noosa.Game;
import com.watabou.noosa.audio.Sample;
import com.watabou.utils.Bundle;
import com.watabou.utils.Callback;
import com.watabou.utils.PathFinder;
import com.watabou.utils.Reflection;
import com.watabou.utils.Signal;
import com.watabou.utils.SparseArray;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.function.Consumer;

//multiplayer fork (phase 3): an online co-op session over the relay,
//host-authoritative. The HOST runs the one true simulation —
//essentially the phase 2 local game, with player 2's inputs
//arriving over the network as intents. The GUEST NEVER SIMULATES:
//it holds a puppet copy of the floor, built from a host-sent floor
//snapshot and kept current by host-sent deltas, and sends intents
//only. There is one simulation, so the two clients cannot diverge;
//a lost or stale delta is cosmetic and self-heals on the next
//update or snapshot. (This replaced the coop7–16 input lockstep,
//whose two simulations kept desyncing on viewer-dependent state.)
//
//On the host there is no driver thread for play: the game's own
//Actor system is the scheduler. Each character, at its in-sim
//input point (where local play would park it for input), feeds its
//one slotted action instead: the hero from player 1's slot in
//Hero.act(), player 2's character from its slot in
//PlayerAlly.act(). The action is executed by the game's own action
//code, one step per turn, so both players advance simultaneously,
//interleaved with enemies by accumulated time, at their real
//speeds.
//
//Like the base game, each player has ONE current action, not a
//list: a fresh input replaces the previous one. An input for a
//character with nothing in flight replaces its pending slot (which
//becomes the live slot at the next freeze merge); an input for a
//character mid-action replaces the in-flight action directly, the
//phase 2 local way (Hero.handle / PlayerAlly.handleCell, exactly
//like a click landing mid-action in local play). The host makes
//that call at routing time from the per-character busy flags the
//sim flips at its input points; it is a single-machine decision,
//so there is nothing to agree on.
//
//A character with no action to feed parks, exactly like a local
//player who hasn't clicked yet, and a parked character freezes the
//whole actor thread: time stops for everyone until both characters
//have work again. A park is a freeze point, and the host uses the
//freeze to merge the players' pending slots into the live slots; a
//parked character is released when it has a live action and the
//other character has work (a live action or one in flight), and
//play resumes.
//
//An interrupt for either character (damage, an attack whiff, a
//newly seen enemy) zeroes both characters' slots, host-side only:
//the guest has no slots and no simulation to interrupt. Entirely
//inert when no session is active.
public class CoopSession {

	public enum Role { HOST, GUEST }

	//UI-facing session events. All callbacks fire on the render thread.
	public interface Listener {
		void onPeerJoined();
		void onPeerLeft();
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

	//guest only: puppet mode, true once a floor snapshot has been
	//loaded and until the guest reaches the title screen. While it
	//is set, the guest's restored actors are display puppets and
	//Actor.process() is gated off (see Actor), so they never act.
	public static volatile boolean puppetMode = false;

	private static volatile Listener listener = null;

	//relay handshake: 0 = none, 1 = host awaiting "created",
	//2 = guest awaiting "joined"
	private static volatile int handshake = 0;
	private static volatile boolean connecting = false;
	private static volatile boolean intentionalClose = false;
	private static volatile Consumer<String> pendingOnCode = null;
	private static volatile Consumer<String> pendingOnError = null;

	private static boolean partnerHintShown = false;

	//coop34 (W3): the floor the host's last GameScene showed
	private static int lastSceneDepth = -1;
	private static int lastSceneBranch = -1;

	public static void setListener(Listener l) {
		listener = l;
	}

	public static boolean isHost() {
		return active && role == Role.HOST;
	}

	//coop38 (W8): vanilla's first-run tutorial ("intro" mode:
	//SPDSettings.intro(), a per-device setting) never runs in an online
	//session, on either screen: the in-game checks read this instead of the
	//setting. It hid the guest's toolbar/status/inventory until he read the
	//guidebook page (endIntro), stopped hunger, hid floor 1's entrance doors
	//and blocked searching, all per device, so the two screens disagreed.
	//The setting itself is left alone (an offline run later still gets the
	//tutorial). Offline: exactly SPDSettings.intro()
	public static boolean tutorialOn() {
		return com.shatteredpixel.shatteredpixeldungeon.SPDSettings.intro() && !active;
	}

	//coop38 (W8): the Adventurer's Guide hint flashes (journal button flash,
	//"you found a guide page" lines, the hero status hint) are suppressed in
	//a session (GameScene.flashForDocument)
	public static boolean blockGuideHints() {
		return active;
	}

	public static boolean isGuest() {
		return active && role == Role.GUEST;
	}

	//***
	// Hooks
	//***

	//called from GameScene.create()
	public static void onGameSceneCreate() {
		if (!active) return;

		if (role == Role.HOST) {
			//coop33 (W1): player 1 never controls player 2's character
			//on the host; a stale static control flag (left on by a
			//loaded save's local play or an earlier guest session in
			//this process) rerouted the host's viewer and keys
			PlayerAlly.forceControlFlag(false);
			//coop34 (W3): a new floor starts with empty queues. Cells
			//are per-floor indices: a slotted order, or player 2's
			//in-flight order fields (the ally object is carried across
			//by holdAllies, fields and all), would otherwise walk toward
			//the same index on the new map
			if (Dungeon.depth != lastSceneDepth || Dungeon.branch != lastSceneBranch) {
				lastSceneDepth = Dungeon.depth;
				lastSceneBranch = Dungeon.branch;
				synchronized (queueLock) {
					slotHero = null;
					slotAlly = null;
					flightPrice[0] = flightPrice[1] = -1;
					recomputeSlotTicksLocked();
				}
				PlayerAlly carried = PlayerAlly.findAlly();
				if (carried != null) carried.clearOrders();
			}
		}

		if (role == Role.GUEST) {
			//the guest's view belongs to player 2's character: fog
			//and camera follow it (Dungeon.viewer keys off the
			//control flag). Bind control for THIS scene: the flag
			//is a static that survives scene changes on the guest,
			//so the setControlled toggle would do nothing here on
			//any scene after the first, and the camera would stay
			//on the hero (the floor-change / rejoin bug).
			//coop37 (W3): GameScene.create just snapped the camera onto
			//player 1 (the hero sprite) and panned to him, so every guest
			//scene (floor change, any resync snapshot) opened on player 1
			//and visibly slid over. Open on player 2 instead.
			PlayerAlly own = PlayerAlly.findAlly();
			if (own != null && own.sprite != null) {
				com.watabou.noosa.Camera.main.snapTo(own.sprite.center());
			}
			if (PlayerAlly.bindControl()) {
				guestControlBound = true;
			}
			//coop38 (W7): the snapshot's level was restored with a fresh,
			//all-false heroFOV (Level.restoreFromBundle; vanilla's
			//Dungeon.switchLevel computes it, which the snapshot path
			//bypasses), and nothing recomputed it until a delta reported
			//player 2 moving or terrain changing: after every floor change
			//and every resync he saw only darkness until he acted. Compute
			//his sight now, and redraw the whole fog from it
			if (Dungeon.level != null && Dungeon.hero != null) {
				Dungeon.observe();
				GameScene.updateFog();
			}
			//the guest enters this scene directly from a snapshot,
			//bypassing InterlevelScene, and GameScene.create never
			//assigns the cell selector a listener: in the normal
			//flow the transition scene installs the default tap
			//listener via GameScene.ready() when it finishes. Do
			//that here instead, or every tap on the guest dies at
			//the selector's listener check and no intent is ever
			//sent (the coop19/20 no-movement failure).
			GameScene.ready();
		}

		//coop34 (W5): freshly built sprites take the downed pose
		refreshDownedPoses();

		if (role == Role.HOST) {
			maybeStartGuestRun();
		}
	}

	//***
	// coop37 (W3): the guest's camera belongs to player 2
	//***

	//the local player's own character sprite on the co-op guest (player
	//2's), for UI "show me" camera moves that vanilla aims at
	//Dungeon.hero (player 1's puppet there). Null everywhere else
	//(offline and the host): callers keep their vanilla line.
	public static com.watabou.noosa.Visual guestOwnSprite() {
		if (!puppetMode || role != Role.GUEST) return null;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null || ally.sprite == null || ally.sprite.parent == null) return null;
		return ally.sprite;
	}

	//guest, render thread, every frame (GameScene.update): the follow
	//target is player 2's sprite, authoritatively. Camera.panTo/snapTo
	//null the follow target and panFollow can retarget it; on the guest
	//nothing else re-binds it until player 2's sprite next moves or is
	//placed (PlayerAllySprite.move/place), so any such call left the view
	//on player 1 (or wherever) while he stood, fought or used items. Any
	//target other than his sprite is re-bound here the next frame.
	//A map drag (Camera.shift) keeps the target and only stops the pan,
	//so the vanilla look-around drag is untouched, as in vanilla until the
	//character's next move. Idle before the first bind (bindControl's
	//job) and once his body is gone (dead: no sprite to follow).
	//coop38 (W4): the camera-level lock behind the guard. coop37's guard
	//below only re-bound the follow TARGET, after the fact, with a slow pan
	//(5f): any move that had already shifted the view (GameScene.create's
	//snapTo/panTo onto the hero on every guest scene build, before the hook
	//re-snapped; a one-frame panFollow at 20f from a hero-sprite move;
	//a follow left on a dead, re-created ally sprite) showed player 1 and
	//slid back, which reads exactly as "snapped onto P1". The lock makes
	//Camera itself redirect every snapTo/panTo/panFollow onto player 2's
	//live sprite at the call, and re-bind the follow inside Camera.update
	//before it pans. It answers null (vanilla camera) everywhere except the
	//co-op guest with player 2's sprite on screen (guestOwnSprite).
	static {
		com.watabou.noosa.Camera.followLock = new com.watabou.noosa.Camera.FollowLock() {
			@Override
			public com.watabou.noosa.Visual target() {
				return guestOwnSprite();
			}
		};
	}

	public static void guestCameraGuard() {
		if (!guestControlBound) return;
		com.watabou.noosa.Visual own = guestOwnSprite();
		if (own == null) return;
		if (com.watabou.noosa.Camera.main.followTarget() != own) {
			com.watabou.noosa.Camera.main.panFollow(own, 5f);
		}
	}

	//called from TitleScene.create(): reaching the title screen after
	//a run was started means the player left the game, which ends the
	//session. A session whose run hasn't started yet (host waiting
	//with a room open, guest waiting for the start) lives on the title
	//screen and must survive it.
	public static void onTitleScene() {
		//reaching the title also ends any puppet display: the actor
		//gate must not outlive the game scene it was gating
		if (puppetMode) {
			//coop33 (W1): the guest's bound control flag must not leak
			//into this process's next offline (or hosted) game
			PlayerAlly.forceControlFlag(false);
		}
		puppetMode = false;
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
		resetSyncState();
		intentionalClose = false;
		partnerHintShown = false;
		handshake = 1;
		//coop34 (W5): the option the host chose before hosting holds for
		//this whole session
		downedEnabled = downedOptionChosen;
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
		resetSyncState();
		intentionalClose = false;
		partnerHintShown = false;
		handshake = 2;
		//coop34 (W5): the guest doesn't choose: off until the host's
		//"start" message carries the host's setting
		downedEnabled = false;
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
		handshake = 0;
		connecting = false;
		listener = null;
		downedEnabled = false;
		stopDeltaThread();
		detachLogListener();
		Sample.playListener = null;
		resetQueueState();
		resetSyncState();
		//puppetMode is deliberately NOT cleared here: if the guest
		//is still in its game scene, its actor thread must stay
		//gated until the title scene clears it (onTitleScene)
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
			onPeerGone(GONE_NET);
		}
	}

	//coop33 (W8): why the partner is gone, for the guest's title
	//screen notice
	private static final int GONE_BYE = 0;   //the partner said goodbye (closed their game / left the run)
	private static final int GONE_LEFT = 1;  //the relay reports the partner's connection gone
	private static final int GONE_NET = 2;   //our own relay connection dropped

	//coop33 (W8): a notice for the next title screen, shown once
	//(see showPendingNotice). Set when the guest is thrown out of
	//a running session.
	private static volatile String pendingTitleNotice = null;

	//the partner is gone, by their own goodbye or by a dropped
	//connection: the session is over either way, so no client is left
	//stuck in session state afterwards
	private static void onPeerGone(int why) {
		if (!active) return;
		//coop33 (W8): the teardown runs on the render thread. It used
		//to run right here on the net reader thread, where endSession's
		//resetSyncState cleared the puppet maps while the render thread
		//could be inside applyDelta iterating them (a concurrent-
		//modification crash on the guest exactly when the host leaves).
		//Every posted applier re-checks role/puppetMode, and those are
		//cleared by this teardown, so anything queued behind it is inert.
		postToRender(() -> onPeerGoneOnRender(why));
	}

	private static void onPeerGoneOnRender(int why) {
		if (!active) return;
		boolean wasGuest = role == Role.GUEST;
		boolean wasPuppet = puppetMode;
		if (!wasGuest) {
			//the host stays in its run: say so in its log
			GLog.w(why == GONE_NET ? "Lost the connection to the co-op relay."
					: "Player 2 left the game.");
		}
		Listener l = listener;
		endSession();
		if (l != null) postToRender(l::onPeerLeft);
		if (wasGuest && wasPuppet) {
			//coop33 (W8): every route by which a guest loses its
			//host lands here (the host's goodbye, the relay's
			//peer_left, and any drop or read/send failure of our
			//own relay connection, via CoopNet's single
			//disconnect callback). The guest has no game of its
			//own to continue, so it always returns to the title
			//screen, with a notice saying what happened.
			pendingTitleNotice = why == GONE_BYE ? "The host closed the game."
					: why == GONE_LEFT ? "The host left the game (their connection closed)."
					: "The connection to the co-op relay was lost.";
		}
		if (wasPuppet) {
			//the guest was displaying a puppet floor: leave the game
			//scene for the title (which clears puppetMode; the actor
			//gate parks the actor thread on the scene teardown, see
			//Actor.process)
			postToRender(() -> {
				if (!(ShatteredPixelDungeon.scene() instanceof TitleScene)) {
					Game.switchScene(TitleScene.class);
				}
			});
		}
	}

	//coop33 (W8): called from TitleScene.create, after onTitleScene:
	//shows the pending session notice, if any, exactly once
	public static void showPendingNotice(com.watabou.noosa.Scene title) {
		String notice = pendingTitleNotice;
		pendingTitleNotice = null;
		if (notice == null || title == null) return;
		title.addToFront(new com.shatteredpixel.shatteredpixeldungeon.windows.WndMessage(notice));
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
				//if the host is already inside a run, the guest's run
				//starts right away; otherwise the GameScene hook
				//starts it once the host begins one
				postToRender(CoopSession::maybeStartGuestRun);
				break;
			}
			case "peer_left": {
				if (active) onPeerGone(GONE_LEFT);
				break;
			}
			case "bye": {
				if (active) onPeerGone(GONE_BYE);
				break;
			}
			case "start": {
				//guest only: the host has begun the shared run. The
				//guest does NOT start a run of its own: it waits for
				//the first floor snapshot and loads that as a puppet
				//display (see applyFloor)
				if (role != Role.GUEST || started) return;
				//coop34 (W5): the host's downed/revive setting, session
				//config for the session's life (absent from an older host:
				//off, the coop33 behavior)
				downedEnabled = "true".equals(jsonStr(line, "downed"));
				started = true;
				break;
			}
			case "intent": {
				//host only: the guest's input for player 2's
				//character. The host routes it through the same
				//slot logic as its own taps (see hostRouteInput)
				if (role != Role.HOST) return;
				Order o = decodeOrder(jsonStr(line, "order"));
				if (o == null) return;
				//coop38 (W3): a targeted item order remembers the enemy the
				//guest aimed at (the world is waiting on his input, so the
				//host's map is the one he composed against). A choice index
				//rides tCell for the mask/crown (0..3, border wall cells, so
				//never an enemy), and runAllyItemAction ignores tChar there
				if ("ITEM".equals(o.kind) && o.tCell >= 0) {
					o.tChar = trackedEnemyAt(PlayerAlly.findAlly(), o.tCell);
				}
				hostRouteInput(false, o);
				break;
			}
			case "talent": {
				//coop35 run 3: player 2 spends a talent point (zero time,
				//never an order: see hostApplyAllyTalent)
				if (role != Role.HOST) return;
				final com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent t = parseTalent(jsonStr(line, "talent"));
				if (t == null) return;
				postToRender(() -> hostApplyAllyTalent(t, 0));
				break;
			}
			case "qslot": {
				//coop37 (W1): player 2 binds a quickslot (zero time,
				//never an order: see hostApplyAllyQuickslot)
				if (role != Role.HOST) return;
				final String ref = jsonStr(line, "ref");
				final int slot;
				try {
					slot = Integer.parseInt(jsonStr(line, "slot"));
				} catch (RuntimeException e) {
					return;
				}
				if (ref == null) return;
				postToRender(() -> hostApplyAllyQuickslot(slot, ref, 0));
				break;
			}
			case "qclear": {
				//host only: the guest takes back its pending slot.
				//Live slots and in-flight actions belong to the
				//running simulation and are never cleared from
				//outside it.
				if (role != Role.HOST) return;
				//coop33 (W5b): X clears the clicker's slot AND stops
				//their in-flight action at its next step boundary
				//(vanilla cancel semantics); never the partner's
				clearSide(false);
				break;
			}
			case "needFloor": {
				//host only: the guest's recovery path. Snapshots are
				//idempotent, so just send the current floor again.
				//Posted to the render thread, where snapshot building
				//races the simulation least.
				if (role != Role.HOST || !started) return;
				postToRender(CoopSession::sendFloorSnapshot);
				break;
			}
			case "floor": {
				//guest only: a full floor snapshot; loads as the
				//puppet display on the render thread
				if (role != Role.GUEST) return;
				String data = jsonStr(line, "data");
				if (data == null) return;
				//coop38 (W10): the host's interrupt counter at the snapshot
				final String qiStr = jsonStr(line, "qi");
				postToRender(() -> {
					if (qiStr != null) {
						try {
							guestInterruptSeq = Integer.parseInt(qiStr);
						} catch (NumberFormatException e) {
							//older host: learned from the first delta as before
						}
					}
					applyFloor(data);
				});
				break;
			}
			case "delta": {
				//guest only: one batch of state changes from the
				//host, applied to the puppets on the render thread
				if (role != Role.GUEST) return;
				postToRender(() -> applyDelta(line));
				break;
			}
			case "allyWnd": {
				//coop35 run 3: guest only: a window player 2's item action
				//opened on the host, to answer here (guestShowAllyWindow)
				if (role != Role.GUEST) return;
				final String wid = jsonStr(line, "id");
				final String wdata = jsonStr(line, "data");
				final String wen = jsonStr(line, "en");
				if (wid == null || wdata == null) return;
				postToRender(() -> guestShowAllyWindow(wid, wdata, wen));
				break;
			}
			case "allyInfo": {
				//coop35 run 4: guest only: an info-only window player 2's
				//action opened on the host (Divination's list)
				if (role != Role.GUEST) return;
				final String idata = jsonStr(line, "data");
				if (idata == null) return;
				postToRender(() -> guestShowAllyInfo(idata));
				break;
			}
			case "allyWndClose": {
				if (role != Role.GUEST) return;
				postToRender(CoopSession::guestCloseAllyWindow);
				break;
			}
			case "allyWndAnswer": {
				//coop35 run 3: host only: the guest's answer to a relayed window
				if (role != Role.HOST) return;
				try {
					final int aid = Integer.parseInt(jsonStr(line, "id"));
					final int aidx = Integer.parseInt(jsonStr(line, "index"));
					postToRender(() -> applyAllyWindowAnswer(aid, aidx));
				} catch (RuntimeException e) {
					//malformed: ignore
				}
				break;
			}
			case "allyClass": {
				if (role != Role.HOST) return;
				HeroClass hc = parseHeroClass(jsonStr(line, "class"));
				if (hc == null) return;
				//coop38 (W5): the guest resends its pick until the host's
				//data shows his class; once the kit is given the class is
				//the sheet's and a late resend must not change it
				PlayerAlly given = PlayerAlly.findAlly();
				if (given != null && given.kitGiven() && hasClassTalents(given.sheet())) return;
				PlayerAlly.chosenClass = hc;
				allyClassReceived = true;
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

	//host only: the single place a guest run is kicked off, called
	//when the guest joins (if the host is already in a run) and
	//from the GameScene hook (when the host enters a run, and on
	//every later floor: the fresh snapshot is what moves the guest
	//to the new floor). Sends the start handshake once, then a
	//floor snapshot every time.
	private static void maybeStartGuestRun() {
		if (!active || role != Role.HOST || !guestPresent) return;
		if (Dungeon.hero == null || Dungeon.level == null) return;
		if (!(ShatteredPixelDungeon.scene() instanceof GameScene)) return;
		if (!started) {
			started = true;
			sendStart();
			attachLogListener();
			Sample.playListener = CoopSession::onSamplePlay;
			startDeltaThread();
		}
		sendFloorSnapshot();
	}

	private static void sendStart() {
		if (net == null || Dungeon.hero == null) return;
		netSend("{\"type\":\"start\",\"heroClass\":\""
				+ Dungeon.hero.heroClass.name() + "\""
				//coop34 (W5): the session's downed/revive setting
				+ ",\"downed\":" + (downedEnabled ? "true" : "false") + "}");
	}

	//called from the guest's class-choice window: tells the host which
	//class player 2 picked, so the host shows the same appearance
	public static void sendAllyClass(HeroClass heroClass) {
		if (!active || role != Role.GUEST || heroClass == null) return;
		netSend("{\"type\":\"allyClass\",\"class\":\"" + heroClass.name() + "\"}");
	}

	//the control-switch key in a session: explain once why nothing
	//happened. (coop33: a TAP on the partner's cell is no longer
	//refused, it is a move onto that cell; see W3 co-occupancy.)
	public static void notePartnerTap() {
		if (partnerHintShown) return;
		partnerHintShown = true;
		//coop34 (W4): input feedback, local to the key presser
		localWarning("Each player controls only their own character.");
	}

	//***
	// coop33 (W3): player co-occupancy, by the owner's direction
	//***

	//The owner directed (coop33) that the two player characters may
	//walk through each other and stand on the same cell, to end the
	//doorway deadlocks. Scoped to hero <-> player 2's character
	//ONLY: mobs still block everyone and both players still block
	//mobs. True when mover and other are the two player characters
	//in a live session; false offline, so every caller is vanilla
	//outside a session.
	public static boolean playersPassThrough(Char mover, Char other) {
		if (!active || mover == null || other == null || mover == other) return false;
		return (mover instanceof Hero && other instanceof PlayerAlly)
				|| (mover instanceof PlayerAlly && other instanceof Hero);
	}

	//the character standing on cell that blocks mover: Actor.findChar
	//minus mover itself and, in a session, mover's player partner
	//(co-occupancy above). Offline this is exactly Actor.findChar.
	public static Char blockingCharAt(Char mover, int cell) {
		if (!active) return Actor.findChar(cell);
		for (Char c : Actor.chars()) {
			if (c.pos == cell && c != mover && !playersPassThrough(mover, c)) {
				return c;
			}
		}
		return null;
	}

	//***
	// coop33 (W2/W4): which player's character is acting right now
	//***

	//Set (actor thread, host only) while player 2's character runs
	//an action that reuses hero code paths (pickups into the shared
	//inventory via item.doPickUp(Dungeon.hero, ...), chest opening,
	//NPC interaction, its attacks/kills). Log attribution reads it so
	//those lines credit Player 2 instead of "you". Always false
	//offline. Nesting-safe via a depth counter.
	private static int allyActingDepth = 0;

	public static void beginAllyAction() {
		if (active) allyActingDepth++;
	}

	public static void endAllyAction() {
		if (allyActingDepth > 0) allyActingDepth--;
	}

	public static boolean allyActing() {
		return active && allyActingDepth > 0;
	}

	//coop33 (W4): log attribution. The display name of the player
	//whose character is acting right now ("Player 1" / "Player 2"):
	//player 2 while allyActing(), else player 1. Only meaningful in a
	//session; every caller checks CoopSession.active first and keeps
	//the vanilla message offline.
	public static String actor() {
		return playerName( allyActing() );
	}

	public static String playerName( boolean player2 ) {
		return com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(
				PlayerAlly.class, player2 ? "coop_p2" : "coop_p1" );
	}

	//the character a pickup's floating text (gold / energy amounts)
	//belongs over: player 2's character while it is the one picking
	//up, else the hero (always the hero offline)
	public static com.shatteredpixel.shatteredpixeldungeon.actors.Char pickupChar( Hero hero ) {
		if (allyActing()) {
			PlayerAlly ally = PlayerAlly.findAlly();
			if (ally != null && ally.sprite != null) return ally;
		}
		return hero;
	}

	//"Player N: <msg>" for status-style lines written in the second
	//person (buff hero messages and the like)
	//coop35 run 2: a status line about character ch: unchanged offline
	//(and for player 1 when no session runs), "Player N: <msg>" in a
	//session, player 2 when ch is his body or his sheet
	public static String attributedFor( Object ch, String msg ) {
		if (!active) return msg;
		return attributed( ch instanceof CoopAllyHero || ch instanceof PlayerAlly, msg );
	}

	//coop35 run 2: the Hero behind a character: the hero himself, or
	//player 2's sheet for his PlayerAlly body; null for anyone else.
	//Used where vanilla casts (Hero) on an owner/attacker/target that,
	//for player 2, is his body
	public static Hero heroOf( Object ch ) {
		if (ch instanceof Hero) return (Hero) ch;
		if (ch instanceof PlayerAlly) return ((PlayerAlly) ch).sheet();
		return null;
	}

	//coop36 (W3): whether a player has an action in flight that an
	//interrupt would cut (the hero's curAction; player 2's orders, read
	//through his sheet or body)
	public static boolean hasActionInFlight( Object ch ) {
		if (ch instanceof CoopAllyHero) {
			Char b = ((CoopAllyHero) ch).body();
			return b instanceof PlayerAlly && ((PlayerAlly) b).hasOrders();
		}
		if (ch instanceof PlayerAlly) return ((PlayerAlly) ch).hasOrders();
		if (ch instanceof Hero) return ((Hero) ch).curAction != null;
		return false;
	}

	//coop35 run 3: player 2's sheet in a session (host, or the guest's
	//display copy), else null. Offline: always null
	public static Hero partnerSheet() {
		if (!active) return null;
		if (role == Role.GUEST) return guestSheet();
		PlayerAlly ally = PlayerAlly.findAlly();
		return ally == null ? null : ally.sheet();
	}

	//coop35 run 3: whose stats an item reads when it takes no user
	//parameter (missile damage/durability rings and talents, read in a
	//throw's deferred landing, where Dungeon.hero is player 1): the Hero
	//carrying it, else the current item user (a thrown copy is in nobody's
	//belongings while it flies), else Dungeon.hero. Offline: always
	//Dungeon.hero, unchanged.
	public static Hero holderOf( Item item ) {
		Hero h = Dungeon.hero;
		if (!active || item == null || h == null) return h;
		if (h.belongings.contains(item)) return h;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally != null && ally.sheet().belongings.contains(item)) return ally.sheet();
		if (Item.currentUser() != null) return Item.currentUser();
		return h;
	}

	//coop35 run 2: the character on the map for a Hero: player 2's body
	//for his sheet, the hero himself otherwise (positions, teleports)
	public static Char bodyOf( Char ch ) {
		if (ch instanceof CoopAllyHero && ((CoopAllyHero) ch).body() != null) return ((CoopAllyHero) ch).body();
		return ch;
	}

	//coop36 (W5 F2b): the player a revealed mimic hunts, from the cause of
	//the reveal (an attacker, a damage source, a death cause, or null for
	//a buff of unknown origin). Player 2's body when he is the cause (his
	//body or sheet) or the reveal happens inside his action (the same
	//attribution as kill credit, allyGetsKillCredit); otherwise the hero,
	//which is the only answer offline (vanilla: Dungeon.hero)
	public static Char revealerOf( Object cause ) {
		if (active && role == Role.HOST) {
			Object c = cause instanceof Char ? bodyOf((Char) cause) : cause;
			if (c instanceof PlayerAlly && ((PlayerAlly) c).isAlive()) return (Char) c;
			if (!(c instanceof Hero) && allyGetsKillCredit(c)) {
				PlayerAlly ally = PlayerAlly.findAlly();
				if (ally != null) return ally;
			}
		}
		return bodyOf(Dungeon.hero);
	}

	//coop35 run 4: the BLESS talent's ally aura (a metamorphosed BLESS on a
	//non-Cleric). Vanilla reads Dungeon.hero only; in a session either
	//player's aura counts for every ally (the best of the two). Offline:
	//exactly vanilla's test (0 = no bonus)
	public static int partyBlessPoints() {
		int best = blessPointsOf( realHero() );
		if (active) best = Math.max( best, blessPointsOf( partnerSheet() ) );
		return best;
	}

	private static int blessPointsOf( Hero h ) {
		if (h == null || h.heroClass == HeroClass.CLERIC
				|| !h.hasTalent( com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent.BLESS )) return 0;
		return h.pointsInTalent( com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent.BLESS );
	}

	//***
	// coop35 run 4: TIME-BENDING blocks (owner-approved, Nov 28, 2026).
	// The metronome has no meaning yet for an effect that freezes the
	// world for one character (Swiftthistle's TimeBubble), hastes a
	// character's clock by item (Adrenaline from the Adrenaline Dart and
	// the Corrupting enchant), or takes a player's turns away (Paralysis
	// on a player). In a session these effects are blocked with the
	// standard notice; implementing them properly is queued future work.
	// Offline (and local, non-session play) nothing changes.
	//***

	private static final HashMap<String, Float> timeBendNoticeAt = new HashMap<>();

	//a player character: the hero, player 2's body, or his sheet
	public static boolean isPlayerChar( Char ch ) {
		return ch instanceof Hero || ch instanceof PlayerAlly;
	}

	//true (and the notice) when a time-bending effect must not happen
	//because a session runs. subject: the player it concerns, for the
	//log's attribution (null = no player, e.g. a corrupted mob)
	public static boolean blockTimeBending( Char subject, String what ) {
		if (!active) return false;
		timeBendNotice( subject, what );
		return true;
	}

	//as blockTimeBending, but only when the target is a player character
	public static boolean blockTimeBendingOnPlayer( Char target, String what ) {
		if (!active || !isPlayerChar( target )) return false;
		timeBendNotice( target, what );
		return true;
	}

	//rate-limited (once per effect, per player, per 10 game turns): a
	//paralytic gas cloud re-applies every turn and must not flood the log
	private static void timeBendNotice( Char subject, String what ) {
		boolean p2 = subject instanceof PlayerAlly || subject instanceof CoopAllyHero;
		String key = what + "|" + (subject == null ? 0 : (p2 ? 2 : 1));
		float now = Actor.now();
		synchronized (timeBendNoticeAt) {
			Float last = timeBendNoticeAt.get( key );
			if (last != null && now >= last && now - last < 10f) return;
			timeBendNoticeAt.put( key, now );
		}
		String msg = what + " is a time-bending effect, which isn't available in online play.";
		GLog.w( subject == null ? msg : attributed( p2, msg ) );
	}

	//coop35 run 4: can player h see this cell? Ability target checks read
	//Dungeon.level.heroFOV, which is player 1's vision even inside the
	//swap; player 2's is his body's own fieldOfView (refreshed at the top
	//of each of his acts). Offline / player 1: exactly heroFOV[cell]
	public static boolean seesCell( Hero h, int cell ) {
		if (h instanceof CoopAllyHero) {
			PlayerAlly b = ((CoopAllyHero) h).body();
			boolean[] fov = b == null ? null : b.fieldOfView;
			return fov != null && cell >= 0 && cell < fov.length && fov[cell];
		}
		return Dungeon.level.heroFOV[cell];
	}

	//coop35 run 4: is ch the character of player h himself (his body for
	//player 2's sheet)? Offline: exactly ch == h
	public static boolean isSelf( Hero h, Char ch ) {
		return ch != null && (ch == h || ch == bodyOf(h));
	}

	//coop35 run 4: the enemy a player is focused on (the metamorphosed
	//Shield of Light passive): player 1's is the host's target indicator,
	//as vanilla; player 2's is his body's attack target
	public static Char focusTargetOf( Hero h ) {
		if (h instanceof CoopAllyHero) {
			PlayerAlly b = ((CoopAllyHero) h).body();
			return b == null ? null : b.coopTargetEnemy();
		}
		return com.shatteredpixel.shatteredpixeldungeon.ui.TargetHealthIndicator.instance.target();
	}

	public static String attributed( boolean player2, String msg ) {
		return com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(
				PlayerAlly.class, "coop_status", playerName( player2 ), msg );
	}

	//***
	// Action slots (host only: the guest holds no slots)
	//***

	//one slotted order for a character. Whose character it belongs
	//to is implied by which slot holds it, so it only needs its
	//kind ("CELL" or "WAIT") and, for CELL, the target cell.
	private static class Order {
		final String kind;
		final int cell;
		//coop33 (W10): kind "ABILITY" only, host-local and hero-only
		//(never encoded or sent): the vanilla activation to run on
		//the render thread once the hero's input point consumes it
		final Runnable ability;

		Order(String kind, int cell) {
			this.kind = kind;
			this.cell = cell;
			this.ability = null;
		}

		Order(Runnable ability) {
			this.kind = "ABILITY";
			this.cell = -1;
			this.ability = ability;
		}

		//coop35: kind "ITEM", player 2 only (player 1's item actions are
		//ABILITY closures): which of player 2's items (itemRef, see
		//itemRefOf), which action, and the pre-composed target (a cell,
		//or another of player 2's items), chosen on the guest's screen
		String itemRef = null;
		String action = null;
		int tCell = -1;
		String tItem = null;
		//coop36 (W1): player 1's routed item action (an ABILITY closure)
		//also records its item, action and composed target, for the
		//readout's price only (host-local, never encoded)
		Item priceItem = null;
		//coop38 (W3): the visible enemy standing on tCell when the targeted
		//action was composed (host-local, never encoded: the host resolves
		//it on receipt of the guest's intent). The action re-resolves its
		//target to this enemy's CURRENT cell at execution, the way a melee
		//order holds its target Char (resolveTrackedCell)
		Char tChar = null;

		Order(String itemRef, String action, int tCell, String tItem) {
			this.kind = "ITEM";
			this.cell = -1;
			this.ability = null;
			this.itemRef = itemRef;
			this.action = action;
			this.tCell = tCell;
			this.tItem = tItem;
		}
	}

	private static final Object queueLock = new Object();

	//one order slot per character (coop23, the engine-native
	//queue core): the next order the character will take at its
	//in-sim input point, or null. A new input for an idle
	//character replaces its slot; an input for a character with
	//an action in flight replaces that action directly instead
	//(see hostRouteInput). There is deliberately no other queue
	//state: no freeze flag, no busy flags, no merge step. Whether
	//the world may stop is decided in-sim, at each input point,
	//from the engine's own facts (the slots and the characters'
	//in-flight actions), never from a shadow copy maintained at
	//wall-clock moments. The coop12-22 freeze/release protocol
	//kept such a copy, and every freeze it produced was the copy
	//disagreeing with the engine.
	private static Order slotHero = null;
	private static Order slotAlly = null;
	//the tick totals for the slots, recomputed on every mutation
	//for the queue readout
	private static float hostHeroSlotTicks = 0;
	private static float hostAllySlotTicks = 0;
	private static void resetQueueState() {
		//coop35 run 3: no relayed window survives a queue reset
		pendingAllyWnd = null;
		clearTie(); //coop38 (W14)
		heroAbilityInFlight = false;
		heroAbilityMetering = false; //coop36 (W1)
		heroPresetCell = -1;
		pendingHeroAbility = null;
		synchronized (queueLock) {
			slotHero = null;
			slotAlly = null;
			hostHeroSlotTicks = 0;
			hostAllySlotTicks = 0;
			flightPrice[0] = flightPrice[1] = -1;
			clearPhaseLocked(); //coop38 (W3b)
		}
	}

	//***
	// Queue state, for the GameScene co-op controls
	//***

	//total queued time for the local player's character, in ticks:
	//in-flight action remainder + the slotted order's planned
	//cost. Exact float time (a hasted step is a third of a tick,
	//and so on); the UI formats it to two decimals. On the guest
	//there is no local accounting: the numbers arrive in the
	//host's deltas.
	public static float localTicks() {
		if (role == Role.GUEST) return guestAllyTicks;
		return totalTicks(true);
	}

	public static float partnerTicks() {
		if (role == Role.GUEST) return guestHeroTicks;
		return totalTicks(false);
	}

	//host only: in-flight action remainder + the slotted order's
	//planned cost. These are estimates for display only: they
	//never feed the gate (see partnerCommitted), because a plan's
	//priced length is not its real length.
	private static float totalTicks(boolean heroSide) {
		float slot;
		synchronized (queueLock) {
			slot = heroSide ? hostHeroSlotTicks : hostAllySlotTicks;
		}
		return simTicks(heroSide) + slot;
	}

	//whether the clear (X) button has anything to take back for the
	//local player's character. coop33 run 4 (F1): a slotted order OR
	//an action in flight (X clears both: clearSide). Run 3 enabled X
	//for the slot only, so on the host X was disabled (and its taps
	//swallowed) for the whole of every in-flight action, the very case
	//X exists for.
	//Host: the slot, the hero's in-flight action (curAction), or a
	//consumed W10 activation still open as a prompt.
	//Guest: the guest knows neither the host's slot nor the ally's
	//fields directly, only (1) the intent it just sent and (2) the
	//host's delta facts: guestAllyBusy (the ally's order fields are
	//set: in flight) and guestAllyTicks (in-flight remainder + slot
	//price, > 0 while anything is queued). guestIntentSent covers the
	//window before the host's first delta reflecting the intent; it is
	//dropped in applyDelta once a delta shows player 2 has work (from
	//then on the delta facts carry it), so X goes dark again when the
	//work is done instead of staying lit forever after any input.
	public static boolean localCanClear() {
		if (role == Role.GUEST) {
			return guestIntentSent || guestAllyBusy || guestAllyTicks > 0;
		}
		Hero hero = Dungeon.hero;
		if (hero != null && hero.isAlive()
				&& (hero.curAction != null || (heroAbilityInFlight && hero.ready))) {
			return true;
		}
		synchronized (queueLock) {
			return slotHero != null;
		}
	}

	//***
	// Session blocks: voluntary activations that bypass the queue
	//***

	//Item use executes on the render thread and charges time via
	//spendAndNext, entirely outside the actor step structure the
	//queue is built on, so it is blocked for the whole session.
	//Item.execute's own early return cannot stop subclass overrides
	//(they run their effects after super.execute returns), so every
	//UI entry point that can invoke an item action checks here
	//first. Returns true when the caller must not proceed.
	public static boolean blockItemUse() {
		//coop35: item use is routed (routeItemAction); the backstop stays
		//closed only for direct, unrouted calls
		if (itemActionOpen()) return false;
		if (active) {
			//coop34 (W4): input feedback, local to the clicker
			localWarning("Item use isn't available in online play yet.");
			return true;
		}
		return false;
	}

	//Activated abilities (armor abilities, combo moves, monk
	//abilities, preparation, weapon abilities, tome spells) have
	//the same shape as item use: render-thread execution, time
	//charged via spendAndNext, no actor step anywhere. Blocked for
	//the whole session at their two dispatch funnels.
	public static boolean blockAbilityUse() {
		if (active) {
			//coop34 (W4): input feedback, local to the clicker
			localWarning("Abilities aren't available in online play yet.");
			return true;
		}
		return false;
	}

	//coop33 (W10): fitted abilities. Instead of running at click
	//time, a fitted activation becomes a hero order ("ABILITY")
	//routed by hostRouteInput like a tap. heroInputPoint consumes
	//it (gate passed) by parking the hero and stashing the closure;
	//Hero.act then calls heroParked() right after ready(), which
	//posts the closure to the render thread. So the vanilla
	//activation runs in exactly the vanilla context: render thread,
	//actor thread parked with the hero as current, Hero.ready true
	//and the default cell listener already installed (a targeting
	//selector the ability opens can't be cancelled by that ready()).
	//Its own spendAndNext / next() releases the park as in vanilla;
	//costs are untouched.
	//
	//heroAbilityInFlight: set at consumption, cleared by the first
	//release of the hero (Hero.next, the vanilla end of every
	//activation that charges time or starts an action), by the
	//hero's own next input when he is still parked (a cancelled
	//target prompt or a zero-time activation: see hostRouteInput),
	//at the hero's next input point (backstop) and on queue reset.
	//While set, wakeParty does not release the hero, so a player 2
	//input can't re-run Hero.act mid-activation (that would re-park
	//via ready(), cancelling the target prompt, or feed a slotted
	//order while an activation animation is still running).
	private static volatile boolean heroAbilityInFlight = false;
	private static volatile Runnable pendingHeroAbility = null;

	//host: slot a fitted activation for the hero. Guest: player 2
	//has no abilities, so it stays blocked there. Render thread.
	public static void submitHeroAbility(Runnable activation) {
		if (!active) return;
		if (role != Role.HOST) {
			blockAbilityUse();
			return;
		}
		hostRouteInput(true, new Order(activation));
	}

	//Hero.act, actor thread, immediately after the input-point
	//park's ready(): launch the activation consumed there, if any
	public static void heroParked() {
		if (!active) return;
		final Runnable r = pendingHeroAbility;
		pendingHeroAbility = null;
		if (r == null) return;
		postToRender(() -> {
			Hero hero = Dungeon.hero;
			//dropped if abandoned before it ran (the hero's next
			//input cleared the flag), or the session/hero is gone
			if (!active || !heroAbilityInFlight || hero == null || !hero.isAlive()) {
				heroAbilityInFlight = false;
				return;
			}
			r.run();
		});
	}

	//Hero.next: the hero was released, so the activation is over
	//(its time charged, or the action it set up is now in flight
	//and counted by curAction)
	public static void noteHeroReleased() {
		//coop36 (W1): the activation charged its time at this release, but
		//the world has not metered that time yet: player 1 stays committed
		//until his next turn comes around (heroTurnBegins), exactly as a
		//walk's last step stays committed until the act that finds it
		//arrived. Before coop36 he went uncommitted at the release itself,
		//so player 2's next step parked with player 1's throw tick still
		//unmetered, and that tick ran only when player 1 queued again (the
		//owner's "the world ticks 2: 1 for the throw, 1 for the walk")
		//run 2: only when the release actually charged time (the hero was
		//consumed at his input point with cooldown 0, so a positive
		//cooldown here is exactly the activation's charge). A zero-time
		//release (Lethal Momentum's free throw, a refused action) leaves
		//nothing to meter, so he must not stay committed for it
		if (heroAbilityInFlight && active) {
			Hero h = Dungeon.hero;
			if (h != null && h.cooldown() > 0) heroAbilityMetering = true;
		}
		heroAbilityInFlight = false;
	}

	//coop36 (W1): see noteHeroReleased. Read by partnerCommitted only;
	//never by wakeParty (the hero is not parked while it is set)
	private static volatile boolean heroAbilityMetering = false;

	//Hero.act, first thing: the hero's turn came around, so any time his
	//released activation charged has been metered out
	public static void heroTurnBegins() {
		heroAbilityMetering = false;
	}

	//***
	// coop35: item use for both players, and player 2's sheet
	//***

	//Item.execute's session backstop (blockItemUse) is open while a
	//routed item action runs: player 1's ABILITY closure, player 2's
	//runAllyItemAction. Render thread only.
	private static int itemActionDepth = 0;

	//true while Dungeon.hero / Dungeon.quickslot are temporarily player
	//2's sheet (asAlly). Off-thread readers that must see player 1
	//(the delta thread, input routing) use realHero().
	private static volatile int allySwapDepth = 0;
	//run 2: bumped on every swap entry. The off-thread delta pass and
	//snapshot builder read Dungeon.hero; a pass that overlapped a swap
	//may have read player 2's sheet as "the hero" and is discarded
	private static volatile int swapEpoch = 0;
	private static volatile Hero swapRealHero = null;
	//a release requested while the swap was active, performed once the
	//swap is undone (so no actor can run against the swapped globals)
	private static PlayerAlly deferredRelease = null;

	public static boolean allySwapActive() {
		return allySwapDepth > 0;
	}

	//player 1's Hero, even while Dungeon.hero is player 2's sheet
	public static Hero realHero() {
		Hero h = swapRealHero;
		return (allySwapDepth > 0 && h != null) ? h : Dungeon.hero;
	}

	//runs r with Dungeon.quickslot = player 2's quickslot bar: item
	//bundles store/restore their quickslot position against it, and
	//collect/detach keep it up to date
	public static void withAllyQuickslot(CoopAllyHero sheet, Runnable r) {
		QuickSlot prev = Dungeon.quickslot;
		if (prev == sheet.quickslot) {
			r.run();
			return;
		}
		Dungeon.quickslot = sheet.quickslot;
		try {
			r.run();
		} finally {
			Dungeon.quickslot = prev;
		}
	}

	//runs r with player 2's sheet as THE hero: Dungeon.hero and
	//Dungeon.quickslot point at the sheet, synced from the body first
	//and copied back after. Every synchronous Dungeon.hero read inside
	//an item's code paths therefore resolves to player 2 (his
	//belongings, his class, his stats, his buffs via delegation). Host
	//only. Used where the actor thread is parked on the ally (item
	//actions, render thread) or IS the ally (pickups, the starting kit,
	//actor thread), so no other actor runs against the swapped globals.
	public static void asAlly(PlayerAlly ally, Runnable r) {
		CoopAllyHero sheet = ally.sheet();
		if (Dungeon.hero == sheet) {
			r.run();
			return;
		}
		Hero real = Dungeon.hero;
		QuickSlot realQ = Dungeon.quickslot;
		sheet.syncFromBody();
		swapRealHero = real;
		swapEpoch++;
		allySwapDepth++;
		beginAllyAction();
		Dungeon.hero = sheet;
		Dungeon.quickslot = sheet.quickslot;
		try {
			r.run();
		} finally {
			Dungeon.hero = real;
			Dungeon.quickslot = realQ;
			endAllyAction();
			allySwapDepth--;
			if (allySwapDepth == 0) swapRealHero = null;
			sheet.syncToBody();
			if (allySwapDepth == 0 && deferredRelease != null) {
				PlayerAlly rel = deferredRelease;
				deferredRelease = null;
				releaseAllyNow(rel);
			}
		}
	}

	//host: give player 2 his class's starting kit, once per run
	//(mirrors Dungeon.init's HeroClass.initHero for a fresh hero: the
	//same items, equipped/collected/quickslotted the same way, into his
	//own sheet). Actor thread, from PlayerAlly.act.
	public static void ensureAllyKit(PlayerAlly ally) {
		if (!active || role != Role.HOST || ally == null || ally.kitGiven()) return;
		HeroClass cls = PlayerAlly.chosenClass;
		if (cls == null) return;
		//coop38 (W5): only a class the guest picked in THIS session. The
		//static can be stale from an earlier run or session in this process
		//(Dungeon.init resets it for a new run, a loaded save does not), and
		//granting that would skip his prompt and give him the wrong kit
		if (!allyClassReceived) return;
		ally.markKitGiven();
		CoopAllyHero sheet = ally.sheet();
		//coop35 crashfix: class init over a clean classless structure (a
		//sheet restored before the kit carries default-ROGUE talents that
		//initClassTalents would otherwise keep beside the picked class's)
		sheet.resetClassTalents();
		asAlly(ally, () -> cls.initHero(sheet));
		//run 2: the hero's Hero.live() (Regeneration + Hunger), for him
		sheet.ensureLife();
		sheet.updateHT(false);
		sheet.HP = sheet.HT;
		ally.HT = sheet.HT;
		ally.HP = Math.min(ally.HP, ally.HT);
		GLog.i(playerName(true) + " starts with the " + cls.title() + "'s kit.");
	}

	//***
	// coop38 (W5): player 2 always gets the class prompt and his kit
	//***

	//host: whether the class in PlayerAlly.chosenClass came from the guest
	//in this session (see ensureAllyKit). Reset per room
	private static volatile boolean allyClassReceived = false;

	//a sheet whose class init ran: class init fills tier 1 with the class's
	//talents (HeroClass.initHero -> Talent.initClassTalents, its 2nd line,
	//before any item); a classless sheet keeps every tier empty
	//(CoopAllyHero.resetClassTalents)
	public static boolean hasClassTalents(Hero sheet) {
		return sheet != null && !sheet.talents.isEmpty() && !sheet.talents.get(0).isEmpty();
	}

	//host, actor thread (PlayerAlly.act, before the kit check): a kit marked
	//given on a sheet with no class (the grant threw before class init, or
	//an old save) is not a kit. Clear the mark so it is granted again (with
	//the guest's pick; if none is known yet, his screen prompts him, see
	//guestClassPrompt). Class init runs before any item, so a classless sheet
	//holds no kit items to duplicate
	public static void repairAllyKit(PlayerAlly ally) {
		if (!active || role != Role.HOST || ally == null || !ally.kitGiven()) return;
		if (hasClassTalents(ally.sheet())) return;
		ally.coopClearKitGiven();
		GLog.w(playerName(true) + "'s starting kit was missing: it will be granted now.");
	}

	//guest: the class picked on this screen, resent until the host's data
	//shows player 2 with a class (a message lost or raced on a slow link
	//must never leave him kitless), and the prompt window while it is up
	private static HeroClass guestPickedClass = null;
	private static long guestPickSentAt = 0;
	private static com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions guestClassWnd = null;
	private static final long CLASS_RESEND_MS = 3000;

	//guest, from the latest host data: player 2 has no class yet
	private static boolean guestAllyNeedsClass(PlayerAlly ally) {
		if (ally == null) return false;
		if (ally.kitGiven()) return false;
		CoopAllyHero sh = guestSheet();
		return !hasClassTalents(sh);
	}

	//guest, render thread, every frame (GameScene.update). Before coop38
	//the prompt was a one-shot at the end of GameScene.create guarded by a
	//process-wide flag (PlayerAlly.classChoiceOffered) set the moment the
	//window was ADDED. The failure on a slow link: the first floor
	//snapshot builds a scene and adds the window, the next snapshot (a
	//resync / needFloor answer, or the host's per-floor resend) rebuilds
	//the scene a moment later and the window dies with the old one, never
	//seen; the flag is already set, so no later scene offers it again.
	//No pick -> no allyClass message -> the host's kit check
	//(chosenClass != null) never passes: player 2 plays classless and
	//kitless for the whole run. Also lost: the window dismissed with
	//back/Esc, an ally not yet in the first snapshot (no window), and a
	//stale chosenClass/flag left in this process by an earlier game (no
	//window at all). Now the prompt is driven by the host's data: as long
	//as player 2 has no class, a prompt is up on every scene (it can't be
	//dismissed), and a pick is resent until the host's data confirms it
	public static void guestClassPrompt() {
		if (!active || role != Role.GUEST || !puppetMode) return;
		if (!(ShatteredPixelDungeon.scene() instanceof GameScene)) return;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (!guestAllyNeedsClass(ally)) {
			guestPickedClass = null;
			if (guestClassWnd != null && guestClassWnd.parent != null) guestClassWnd.hide();
			guestClassWnd = null;
			return;
		}
		if (guestPickedClass != null) {
			long now = System.currentTimeMillis();
			if (now - guestPickSentAt >= CLASS_RESEND_MS) {
				guestPickSentAt = now;
				sendAllyClass(guestPickedClass);
			}
			return;
		}
		if (guestClassWnd != null && guestClassWnd.parent != null) return;
		guestClassWnd = null;
		//never stacked over another window; offered as soon as it closes
		if (GameScene.showingWindow()) return;
		String[] classNames = new String[HeroClass.values().length];
		for (int i = 0; i < classNames.length; i++) {
			classNames[i] = HeroClass.values()[i].title();
		}
		guestClassWnd = new com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions(
				com.shatteredpixel.shatteredpixeldungeon.ui.Icons.get(com.shatteredpixel.shatteredpixeldungeon.ui.Icons.INFO),
				com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(PlayerAlly.class, "choose_class_title"),
				com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(PlayerAlly.class, "choose_class_msg"),
				classNames) {
			@Override
			protected void onSelect(int index) {
				HeroClass cls = HeroClass.values()[index];
				guestPickedClass = cls;
				guestPickSentAt = System.currentTimeMillis();
				PlayerAlly.chosenClass = cls;
				PlayerAlly.classChoiceOffered = true;
				PlayerAlly cur = PlayerAlly.findAlly();
				if (cur != null && cur.sprite instanceof PlayerAllySprite) {
					((PlayerAllySprite) cur.sprite).refreshAppearance();
				}
				GLog.i(com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(PlayerAlly.class, "class_chosen"), cls.title());
				sendAllyClass(cls);
			}

			@Override
			public void onBackPressed() {
				//the pick is required: player 2 has no class and no kit yet
			}
		};
		GameScene.show(guestClassWnd);
	}

	//player 2's item reference: "e<k>" for equipped slot k (weapon,
	//armor, artifact, misc, ring, secondWep), "b<i>" for the backpack's
	//i-th top-level item, "b<i>.<j>" for item j inside the bag at i.
	//Both sides hold the same sheet state (the guest's is restored from
	//the host's bundle), so a ref resolves to the same item; the host
	//re-validates on execution.
	public static String itemRefOf(Hero sheet, Item item) {
		if (sheet == null || item == null) return null;
		Item[] eq = equippedItems(sheet);
		for (int k = 0; k < eq.length; k++) {
			if (eq[k] == item) return "e" + k;
		}
		ArrayList<Item> pack = sheet.belongings.backpack.items;
		for (int i = 0; i < pack.size(); i++) {
			Item it = pack.get(i);
			if (it == item) return "b" + i;
			if (it instanceof com.shatteredpixel.shatteredpixeldungeon.items.bags.Bag) {
				ArrayList<Item> inner = ((com.shatteredpixel.shatteredpixeldungeon.items.bags.Bag) it).items;
				for (int j = 0; j < inner.size(); j++) {
					if (inner.get(j) == item) return "b" + i + "." + j;
				}
			}
		}
		return null;
	}

	public static Item resolveItemRef(Hero sheet, String ref) {
		if (sheet == null || ref == null || ref.length() < 2) return null;
		//run 2: an intent's ref carries the item's class ("b3~Name"): the
		//guest composed it against its last synced copy, so a pack that
		//changed meanwhile must not resolve it to a different item
		int tilde = ref.indexOf('~');
		if (tilde > 0) {
			Item it = resolveItemRef(sheet, ref.substring(0, tilde));
			return it != null && it.getClass().getSimpleName().equals(ref.substring(tilde + 1)) ? it : null;
		}
		try {
			if (ref.charAt(0) == 'e') {
				int k = Integer.parseInt(ref.substring(1));
				Item[] eq = equippedItems(sheet);
				return k >= 0 && k < eq.length ? eq[k] : null;
			}
			if (ref.charAt(0) == 'b') {
				String[] f = ref.substring(1).split("\\.");
				ArrayList<Item> pack = sheet.belongings.backpack.items;
				int i = Integer.parseInt(f[0]);
				if (i < 0 || i >= pack.size()) return null;
				Item it = pack.get(i);
				if (f.length == 1) return it;
				if (!(it instanceof com.shatteredpixel.shatteredpixeldungeon.items.bags.Bag)) return null;
				ArrayList<Item> inner = ((com.shatteredpixel.shatteredpixeldungeon.items.bags.Bag) it).items;
				int j = Integer.parseInt(f[1]);
				return j >= 0 && j < inner.size() ? inner.get(j) : null;
			}
		} catch (NumberFormatException e) {
			return null;
		}
		return null;
	}

	//the single UI entry for item actions in a session (WndUseItem,
	//quickslots, the inventory pane's default action, right-click
	//menus). Returns true when the caller must NOT run the vanilla
	//execute itself (the session took it, or refused it).
	//Host: player 1's action becomes an ABILITY order (coop33 W10):
	//consumed at his input point once the metronome gate passes, run on
	//the render thread against the parked hero exactly as a vanilla
	//click, its own vanilla time charge (spendAndNext) releasing him.
	//Guest: player 2's action is composed here (target cell / target
	//item picked on the guest's screen) and sent as an ITEM intent; the
	//host executes it (runAllyItemAction). The guest never executes.
	public static boolean routeItemAction(Item item, String action) {
		if (!active) return false;
		if (item == null || action == null) return true;
		if (localDowned()) {
			localWarning("You are down. Your partner can revive you.");
			return true;
		}
		String refusal = sessionItemRefusal(item, action);
		if (refusal != null) {
			localWarning(refusal);
			return true;
		}
		if (role == Role.HOST) {
			final Hero hero = Dungeon.hero;
			//coop36 (W1): a stale composed target must never feed this
			//action's own composing selector (see presuppliedCell)
			heroPresetCell = -1;
			//coop36 (W1): a targeted action (throw, zap, shoot, cast, ...)
			//is composed NOW, on player 1's screen, exactly as player 2's
			//is composed on the guest's: the order carries its target and
			//is queued like a walk. Before coop36 the target prompt opened
			//only when the input point consumed the order, so the throw
			//flew the moment the cell was clicked, its order never showed
			//in the queue, and the click itself was the commitment
			if (actionNeedsCell(item, action)) {
				GameScene.selectCell(new com.shatteredpixel.shatteredpixeldungeon.scenes.CellSelector.Listener() {
					@Override
					public void onSelect(Integer cell) {
						if (cell != null) submitHeroItemAction(hero, item, action, cell);
					}

					@Override
					public String prompt() {
						return Item.AC_THROW.equals(action)
								? com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(Item.class, "prompt")
								: "Choose a target";
					}
				});
				return true;
			}
			submitHeroItemAction(hero, item, action, -1);
			return true;
		}
		if (role == Role.GUEST) {
			final CoopAllyHero sheet = guestSheet();
			final String ref = itemRefOf(sheet, item);
			if (ref == null) return true;
			if (actionNeedsChoice(item, action)) {
				final boolean mask = item instanceof com.shatteredpixel.shatteredpixeldungeon.items.TengusMask;
				ArrayList<String> names = new ArrayList<>();
				if (mask) {
					for (HeroSubClass w : sheet.heroClass.subClasses()) names.add(w.title());
				} else {
					if (sheet.belongings.armor() == null) {
						localWarning("You need to wear armor to use the crown.");
						return true;
					}
					for (com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.ArmorAbility a
							: sheet.heroClass.armorAbilities()) names.add(a.name());
				}
				GameScene.show(new com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions(
						item.name(), mask ? "Choose your subclass." : "Choose your armor ability.",
						names.toArray(new String[0])) {
					@Override
					protected void onSelect(int index) {
						sendItemIntent(ref, action, index, null);
					}
				});
				return true;
			}
			if (actionNeedsCell(item, action)) {
				GameScene.selectCell(new com.shatteredpixel.shatteredpixeldungeon.scenes.CellSelector.Listener() {
					@Override
					public void onSelect(Integer cell) {
						if (cell != null) sendItemIntent(ref, action, cell, null);
					}

					@Override
					public String prompt() {
						return "Choose a target";
					}
				});
				return true;
			}
			if (actionNeedsItem(item, action)) {
				GameScene.selectItem(new com.shatteredpixel.shatteredpixeldungeon.windows.WndBag.ItemSelector() {
					@Override
					public String textPrompt() {
						return "Choose an item";
					}

					@Override
					public boolean itemSelectable(Item i) {
						return i != item;
					}

					@Override
					public void onSelect(Item i) {
						if (i == null) return;
						String t = itemRefOf(sheet, i);
						if (t != null) sendItemIntent(ref, action, -1, t);
					}
				});
				return true;
			}
			sendItemIntent(ref, action, -1, null);
			return true;
		}
		return true;
	}

	//coop36 (W1): player 1's routed item action, as an ABILITY order
	//(coop33 W10) that also carries its composed target. The input point
	//consumes it once the metronome gate passes; the closure then runs the
	//vanilla execute against the parked hero, and the composed cell feeds
	//the action's own cell selector (presuppliedCell), so the zap/throw,
	//its flight, onThrow and its vanilla time charge all happen inside
	//the consumed order, charged to player 1
	private static void submitHeroItemAction(final Hero hero, final Item item, final String action, final int cell) {
		if (!active || role != Role.HOST) return;
		//coop38 (W3): the visible enemy he aimed at, re-resolved when the
		//order executes (see resolveTrackedCell)
		final Char tracked = cell >= 0 ? trackedEnemyAt(hero, cell) : null;
		Order o = new Order(() -> {
			//coop38 (W3b): a targeted order whose item is gone by the time
			//it runs (thrown, used up or lost since it was queued; possible
			//once a phase-1 resolution runs ahead of it) fizzles with the
			//standard warning. Nothing was charged; the activation is over,
			//so the hero is left parked at his input point with an empty
			//slot, waiting for player 1 like any fizzled order (never stuck)
			if (cell >= 0 && !hero.belongings.contains(item)) {
				heroAbilityInFlight = false;
				heroPresetCell = -1;
				noteFedFizzle(true);
				return;
			}
			itemActionDepth++;
			heroPresetCell = resolveTrackedCell(hero, tracked, cell);
			try {
				item.execute(hero, action);
			} finally {
				itemActionDepth--;
				//a composed target nothing consumed (the action refused, or
				//it opened a confirm window first) stays only while that
				//window is up, to feed the selector its "yes" opens
				if (!GameScene.showingWindow()) heroPresetCell = -1;
			}
		});
		o.action = action;
		o.tCell = cell;
		o.tChar = tracked;
		o.priceItem = item;
		hostRouteInput(true, o);
	}

	//***
	// coop38 (W3): targeted item orders track their enemy
	//***

	//Compose-at-click (coop36) gave a targeted order a CELL captured when it
	//was queued; by the time the order executes (after the partner commits
	//and turns pass) the enemy may have walked off it, and the throw / zap /
	//shot hit empty ground. Vanilla aims and fires in one instant, so that
	//never happens there. A targeted order composed on a cell holding an
	//enemy the composer could see remembers that enemy (Order.tChar), and
	//its target is re-resolved to the enemy's current cell when the order
	//executes, exactly as a melee order holds its target Char. Dead, gone
	//from the level, or no longer visible to the user at execution: the
	//composed cell (vanilla throws at empty ground fine). Session only: an
	//Order exists only in a session.

	//the visible, living enemy standing on cell for viewer (the composer:
	//player 1's hero or player 2's body), or null
	private static Char trackedEnemyAt(Char viewer, int cell) {
		Level level = Dungeon.level;
		if (viewer == null || level == null || cell < 0 || cell >= level.length()) return null;
		Char ch = Actor.findChar(cell);
		if (ch == null || ch == viewer || !ch.isAlive() || ch.alignment != Char.Alignment.ENEMY) return null;
		if (!userSees(viewer, cell) || ch.invisible > 0) return null;
		return ch;
	}

	//the cell a targeted order fires at, decided at execution (host,
	//render thread, inside the user's own consumed step)
	private static int resolveTrackedCell(Char user, Char tracked, int composed) {
		if (tracked == null || user == null) return composed;
		if (!tracked.isAlive() || !Actor.chars().contains(tracked)) return composed;
		int at = tracked.pos;
		if (at < 0 || Dungeon.level == null || at >= Dungeon.level.length()) return composed;
		if (!userSees(user, at) || tracked.invisible > 0) return composed;
		return at;
	}

	//the user's own sight: player 1's heroFOV, player 2's body's FOV
	private static boolean userSees(Char user, int cell) {
		if (user instanceof CoopAllyHero && ((CoopAllyHero) user).body() != null) {
			user = ((CoopAllyHero) user).body();
		}
		boolean[] fov = user instanceof Hero ? Dungeon.level.heroFOV : user.fieldOfView;
		return fov != null && cell >= 0 && cell < fov.length && fov[cell];
	}

	//coop36 (W1): player 1's composed target, fed to the cell selector
	//his consumed item action opens (host, render thread). -1 = none
	private static volatile int heroPresetCell = -1;

	private static void sendItemIntent(String ref, String action, int cell, String tItem) {
		if (!active || role != Role.GUEST) return;
		ref = typedRef(ref);
		tItem = typedRef(tItem);
		guestIntentSent = true;
		netSend("{\"type\":\"intent\",\"order\":\""
				+ encodeOrder(new Order(ref, action, cell, tItem)) + "\"}");
	}

	//run 2: "<ref>~<class simple name>" (see resolveItemRef)
	private static String typedRef(String ref) {
		if (ref == null) return null;
		Item it = resolveItemRef(guestSheet(), ref);
		return it == null ? ref : ref + "~" + it.getClass().getSimpleName();
	}

	//actions whose vanilla execute opens a cell selector (the guest
	//picks the cell first; the host feeds it to the selector)
	private static boolean actionNeedsCell(Item item, String action) {
		if (Item.AC_THROW.equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand && "ZAP".equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MagesStaff && "ZAP".equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.weapon.SpiritBow && "SHOOT".equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.spells.TargetedSpell && "CAST".equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.EtherealChains && "CAST".equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.MasterThievesArmband && "STEAL".equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.LiquidMetal && "APPLY".equals(action)) return false;
		//coop35 (W6): a targeting armor ability (the guest's own sheet)
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.armor.ClassArmor && "ABILITY".equals(action)) {
			Hero u = uiHero();
			return u != null && u.armorAbility != null && u.armorAbility.targetingPrompt() != null;
		}
		return false;
	}

	//actions whose vanilla execute opens an item selector
	private static boolean actionNeedsItem(Item item, String action) {
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.scrolls.InventoryScroll && Scroll.AC_READ.equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.stones.InventoryStone && "USE".equals(action)) return true;
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.spells.InventorySpell && "CAST".equals(action)) return true;
		return false;
	}

	//items/actions that stay blocked in sessions: effects inseparable
	//from a hero-global or time-bending system (see the coop35 report's
	//decisions list). null = allowed.
	private static String sessionItemRefusal(Item item, String action) {
		return sessionItemRefusal(item, action, role == Role.GUEST, uiHero());
	}

	//forAlly: the action is player 2's (the guest composing it, or the
	//host re-checking his intent); u: the acting character's Hero
	private static String sessionItemRefusal(Item item, String action, boolean forAlly, Hero u) {
		//time-bending (coop33 rule: blocked for both players)
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.TimekeepersHourglass) {
			return "Time-bending items aren't available in online play.";
		}
		//the alchemy pot is blocked for both players (coop34); the
		//toolkit and the energize/brew paths ride on it
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.AlchemistsToolkit) {
			return "Alchemy isn't available in online play yet.";
		}
		//coop35 (W6): armor abilities run through the routed item path
		//(metered). Blocked: the Warp Beacon (its return crosses floors,
		//which the party floor sync can't follow) for both players, and
		//for player 2 the summoning abilities whose summons follow and
		//obey Dungeon.hero (shadow clone, spirit hawk, power of many)
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.armor.ClassArmor && "ABILITY".equals(action)) {
			Object ab = u == null ? null : u.armorAbility;
			if (ab instanceof com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.mage.WarpBeacon) {
				return "That ability isn't available in online play.";
			}
			if (forAlly && (ab instanceof com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.rogue.ShadowClone
					|| ab instanceof com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.huntress.SpiritHawk
					|| ab instanceof com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.cleric.PowerOfMany)) {
				return "That ability isn't available to Player 2 yet.";
			}
		}
		//run 3: the Dried Rose's ghost follows, obeys and is sustained by
		//Dungeon.hero (its rose must be in the HERO's belongings and
		//equipped, GhostHero reads Dungeon.hero for stats and leash): for
		//player 2 it would fade at once or serve player 1. Blocked for him,
		//like his summoning armor abilities
		if (forAlly && item instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.DriedRose
				&& com.shatteredpixel.shatteredpixeldungeon.items.artifacts.DriedRose.AC_SUMMON.equals(action)) {
			return "That item isn't available to Player 2 yet.";
		}
		//level-teleport items move the whole party through a hero-only
		//scene transition that the co-op floor sync doesn't handle
		if (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.spells.BeaconOfReturning
				|| item instanceof com.shatteredpixel.shatteredpixeldungeon.items.LostBackpack) {
			if (forAlly) return "That item isn't available to Player 2 yet.";
		}
		return null;
	}

	//coop35: the armor-appearance refresh vanilla does with a
	//(HeroSprite) cast, safe for player 2's PlayerAllySprite
	public static void updateArmorSprite(CharSprite s) {
		if (s instanceof HeroSprite) {
			((HeroSprite) s).updateArmor();
		} else if (s instanceof PlayerAllySprite) {
			((PlayerAllySprite) s).refreshAppearance();
		}
	}

	//***
	// coop35 (W1): player 2's inventory on the guest's screen
	//***

	//guest: the sheet the host last sent in a delta ("allySheet"), or
	//null to use the snapshot's (the guest ally's own restored sheet)
	private static volatile CoopAllyHero guestSheetOverride = null;

	//guest: player 2's sheet as last synced from the host; null off the
	//guest or with no player 2 on the floor
	public static CoopAllyHero guestSheet() {
		if (role != Role.GUEST) return null;
		CoopAllyHero o = guestSheetOverride;
		if (o != null) return o;
		PlayerAlly ally = PlayerAlly.findAlly();
		return ally == null ? null : ally.sheet();
	}

	//whose inventory the local inventory UI shows (bag window, inventory
	//pane, quickslot validity, equipped display, item windows): player
	//2's sheet on the co-op guest, the hero everywhere else (offline and
	//the host: unchanged)
	public static Hero uiHero() {
		if (puppetMode && role == Role.GUEST) {
			CoopAllyHero s = guestSheet();
			if (s != null) return s;
		}
		return Dungeon.hero;
	}

	//run 3: the character on the map whose live HP/shield/buffs the local
	//hero window shows: player 2's body on the co-op guest (his display
	//sheet is unbound and carries no live HP or buffs), the hero elsewhere
	public static Char uiBody() {
		if (puppetMode && role == Role.GUEST) {
			PlayerAlly ally = PlayerAlly.findAlly();
			if (ally != null) return ally;
		}
		return Dungeon.hero;
	}

	//run 3 (REMAINING item 6): player 1 as seen on the guest's screen: the
	//puppet hero carries his live level, exp and HP from the host's
	//heroState deltas. Shown when the guest examines player 1.
	public static com.shatteredpixel.shatteredpixeldungeon.ui.Window partnerInfoWindow() {
		Hero p1 = Dungeon.hero;
		StringBuilder sb = new StringBuilder();
		sb.append(com.shatteredpixel.shatteredpixeldungeon.messages.Messages.titleCase(p1.className()));
		sb.append(", level ").append(p1.lvl);
		sb.append("\n\nHealth: ").append(p1.HP).append('/').append(p1.HT);
		sb.append("\nExperience: ").append(p1.exp).append('/').append(p1.maxExp());
		return new com.shatteredpixel.shatteredpixeldungeon.windows.WndTitledMessage(
				HeroSprite.avatar(p1), playerName(false) + " (level " + p1.lvl + ")", sb.toString());
	}

	//guest, render thread: the toolbar's quickslots are player 2's own
	//bar (the guest never simulates, so Dungeon.quickslot has no other
	//reader there)
	private static void guestAdoptSheet(CoopAllyHero sheet) {
		if (role != Role.GUEST || sheet == null) return;
		Dungeon.quickslot = sheet.quickslot;
		if (ShatteredPixelDungeon.scene() instanceof GameScene) {
			QuickSlotButton.refresh();
			com.shatteredpixel.shatteredpixeldungeon.ui.InventoryPane.refresh();
			com.shatteredpixel.shatteredpixeldungeon.ui.Toolbar.updateLayout();
			//run 4: the Champion swap button draws his synced weapons
			if (com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.action instanceof GuestAllyAction) {
				com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.refresh();
			}
		}
	}

	//player 2's quickslot bar as item refs (itemRefOf), "" per empty
	//slot. Stored beside his sheet instead of swapping Dungeon.quickslot
	//during the store, which ran off-thread for snapshots (a visible
	//global swap under the render thread)
	public static String[] allyQuickslotRefs(CoopAllyHero sheet) {
		String[] refs = new String[QuickSlot.SIZE];
		for (int s = 0; s < QuickSlot.SIZE; s++) {
			Item it = sheet.quickslot.isPlaceholder(s) ? null : sheet.quickslot.getItem(s);
			String r = it == null ? null : itemRefOf(sheet, it);
			refs[s] = r == null ? "" : r;
		}
		return refs;
	}

	public static void applyAllyQuickslotRefs(CoopAllyHero sheet, String[] refs) {
		sheet.quickslot.reset();
		if (refs == null) return;
		for (int s = 0; s < Math.min(refs.length, QuickSlot.SIZE); s++) {
			if (refs[s] == null || refs[s].isEmpty()) continue;
			Item it = resolveItemRef(sheet, refs[s]);
			if (it != null) sheet.quickslot.setSlot(s, it);
		}
	}

	private static final String SHEET_QS = "coop_qs";
	//run 4: the tiers his Potion of Divine Inspiration boosted. The tracker
	//buff lives on his body, which the guest's unbound display sheet
	//doesn't carry, so its star count undercounted a boosted tier
	private static final String SHEET_BOOST = "coop_boost";
	//coop38 (W2): the Duelist's weapon charges (his body's
	//MeleeWeapon.Charger), resend payload only (never in a save)
	private static final String SHEET_DCHG = "coop_dchg";
	private static final String SHEET_DPART = "coop_dpart";

	private static boolean[] allyBoostedTiers(PlayerAlly ally) {
		boolean[] out = new boolean[Talent.MAX_TALENT_TIERS + 1];
		com.shatteredpixel.shatteredpixeldungeon.items.potions.exotic.PotionOfDivineInspiration.DivineInspirationTracker t =
				ally.buff(com.shatteredpixel.shatteredpixeldungeon.items.potions.exotic.PotionOfDivineInspiration.DivineInspirationTracker.class);
		if (t != null) {
			for (int i = 1; i <= Talent.MAX_TALENT_TIERS; i++) out[i] = t.isBoosted(i);
		}
		return out;
	}

	//host, delta thread: a cheap change signature for player 2's sheet
	//(level, exp, HT, STR, class/subclass, talent points, every item's
	//class/quantity/level/status/ID state, equipped slots, quickslots)
	private static String allySheetSignature() {
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null) return "";
		CoopAllyHero sh = ally.sheet();
		StringBuilder sb = new StringBuilder();
		sb.append(sh.lvl).append('|').append(sh.exp).append('|').append(sh.HT).append('|')
				.append(sh.STR).append('|').append(sh.heroClass).append('|').append(sh.subClass)
				.append('|').append(sh.armorAbility == null ? "" : sh.armorAbility.getClass().getSimpleName())
				.append('|').append(sh.talents.toString());
		for (Item it : sh.belongings) {
			sb.append('|').append(it.getClass().getSimpleName()).append(',').append(it.quantity())
					.append(',').append(it.level()).append(',').append(it.status())
					.append(',').append(it.isIdentified()).append(',').append(it.cursedKnown)
					.append(',').append(it.isEquipped(sh));
			//coop38 (W2): charge state that status() can hide (an
			//unidentified wand/artifact, a cursed artifact): a change must
			//still resend, or the guest's copy keeps stale charges and the
			//actions gated on them (ZAP, STEALTH, ...) stay missing there
			if (it instanceof com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand) {
				com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand w =
						(com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand) it;
				sb.append(",w").append(w.curCharges).append(w.curChargeKnown);
			} else if (it instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.Artifact) {
				sb.append(",a").append(((com.shatteredpixel.shatteredpixeldungeon.items.artifacts.Artifact) it).coopChargeSig());
			}
		}
		//coop38 (W2): the Duelist's weapon charges live on a buff of his
		//body (MeleeWeapon.Charger), not on an item: carried separately
		com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger dch =
				ally.buff(com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger.class);
		if (dch != null) sb.append("|D").append(dch.charges);
		sb.append("|Q");
		for (String r : allyQuickslotRefs(sh)) sb.append(r).append(',');
		sb.append("|B");
		for (boolean x : allyBoostedTiers(ally)) sb.append(x ? '1' : '0');
		return sb.toString();
	}

	//host, delta thread: player 2's whole sheet (the save format) plus
	//his quickslot refs, base64. Built off-thread like snapshotFloor
	//(a racing failure returns null and the next pass retries)
	private static String buildAllySheet() {
		try {
			PlayerAlly ally = PlayerAlly.findAlly();
			if (ally == null) return null;
			Bundle b = new Bundle();
			ally.sheet().storeInBundle(b);
			b.put(SHEET_QS, allyQuickslotRefs(ally.sheet()));
			b.put(SHEET_BOOST, allyBoostedTiers(ally));
			com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger dch =
					ally.buff(com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger.class);
			if (dch != null) {
				b.put(SHEET_DCHG, dch.charges);
				b.put(SHEET_DPART, dch.partialCharge);
			}
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			Bundle.write(b, out);
			return Base64.getEncoder().encodeToString(out.toByteArray());
		} catch (Exception e) {
			return null;
		}
	}

	//guest, render thread: a fresh display sheet from the host's data
	private static void applyAllySheet(String data) {
		if (role != Role.GUEST || data == null || data.isEmpty()) return;
		try {
			Bundle b = Bundle.read(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(data)));
			CoopAllyHero sh = new CoopAllyHero();
			sh.restoreFromBundle(b);
			applyAllyQuickslotRefs(sh, b.contains(SHEET_QS) ? b.getStringArray(SHEET_QS) : null);
			if (b.contains(SHEET_BOOST)) sh.coopSetGuestBoost(b.getBooleanArray(SHEET_BOOST));
			//coop38 (W2): a display copy of his weapon charger, listed on the
			//unbound sheet with no side effects (never acts on the guest), so
			//MeleeWeapon.status / the ability's charge checks read his charges
			if (b.contains(SHEET_DCHG)) {
				//(the restore's weapon activate may already have listed a
				//default one on this unbound copy: overwrite that one)
				com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger dch =
						sh.buff(com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger.class);
				if (dch == null) {
					dch = new com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger();
					sh.coopPuppetAddBuff(dch);
				}
				dch.charges = b.getInt(SHEET_DCHG);
				dch.partialCharge = b.getFloat(SHEET_DPART);
			}
			guestSheetOverride = sh;
			guestAdoptSheet(sh);
		} catch (Exception e) {
			//a bad payload: keep the last good sheet; the next change resends
		}
	}

	//***
	// coop35 run 3: player 2's talent points
	//***

	private static com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent parseTalent(String name) {
		if (name == null) return null;
		try {
			return com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent.valueOf(name);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	//which tier of the sheet's talents holds t (1-based), or 0
	private static int talentTier(Hero sheet, com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent t) {
		for (int i = 0; i < sheet.talents.size(); i++) {
			if (sheet.talents.get(i).containsKey(t)) return i + 1;
		}
		return 0;
	}

	//vanilla's TalentButton precondition for an upgrade, on any sheet
	private static boolean talentUpgradable(Hero sheet, com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent t) {
		int tier = talentTier(sheet, t);
		return tier > 0 && sheet.talentPointsAvailable(tier) > 0 && sheet.pointsInTalent(t) < t.maxPoints();
	}

	//guest, render thread (TalentButton.upgradeTalent): player 2 spends a
	//point. The guest never simulates, so the upgrade is an intent the host
	//executes on his real sheet (Talent.onTalentUpgraded's side effects
	//included). The guest's display sheet takes the point at once (the
	//count only, no side effects) so the talent window and its "spend all"
	//loop see it immediately; the host's next allySheet delta replaces the
	//display sheet with the authoritative one (and re-sends it when the
	//host refused, so a refused point never sticks on the guest). Returns
	//false when the point can't be spent (nothing changed).
	public static boolean guestUpgradeTalent(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent t) {
		if (!active || role != Role.GUEST || t == null) return false;
		CoopAllyHero sheet = guestSheet();
		if (sheet == null || !talentUpgradable(sheet, t)) return false;
		//(no local downed refusal: TalentsPane's "spend all" loop relies on
		//a true result whenever the point is available on this sheet. The
		//host refuses a downed player 2 and re-sends the true sheet.)
		for (java.util.LinkedHashMap<com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent, Integer> tier : sheet.talents) {
			if (tier.containsKey(t)) tier.put(t, tier.get(t) + 1);
		}
		netSend("{\"type\":\"talent\",\"talent\":\"" + t.name() + "\"}");
		return true;
	}

	//host, render thread: apply one of player 2's talent upgrades. Vanilla
	//upgrades a talent on the render thread while the actor thread is
	//parked (the hero is ready). The co-op equivalent: only while the actor
	//thread is idle (waiting: GameScene.actorThreadIdle), which on the render
	//thread holds for this whole call (only the render loop wakes it), so no
	//actor runs against the swap. Otherwise retried next frame. Zero time:
	//no order, no slot, no clock touched, exactly as vanilla charges none.
	//Runs inside asAlly, so Talent.onTalentUpgraded's Dungeon.hero reads
	//(Thief's Intuition, Light Cloak, Light Reading, Unencumbered Spirit's
	//items, Spirit Form's HT) resolve to player 2's own sheet.
	private static final int TALENT_RETRY_FRAMES = 600;

	private static void hostApplyAllyTalent(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent t, int tries) {
		if (!active || role != Role.HOST) return;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null || !ally.isAlive() || ally.isDowned()) {
			GLog.w(playerName(true) + "'s talent point couldn't be spent right now.");
			shadowAllySheet = null;
			wakeDeltaThread();
			return;
		}
		if (!GameScene.actorThreadIdle() || allySwapActive()) {
			if (tries < TALENT_RETRY_FRAMES) {
				postToRender(() -> hostApplyAllyTalent(t, tries + 1));
			} else {
				GLog.w(playerName(true) + "'s talent point couldn't be spent right now.");
				shadowAllySheet = null;
				wakeDeltaThread();
			}
			return;
		}
		CoopAllyHero sheet = ally.sheet();
		if (!talentUpgradable(sheet, t)) {
			//a stale or duplicate intent: resend the truth to the guest
			shadowAllySheet = null;
			wakeDeltaThread();
			return;
		}
		try {
			asAlly(ally, () -> sheet.upgradeTalent(t));
			GLog.i(playerName(true) + " learned "
					+ com.shatteredpixel.shatteredpixeldungeon.messages.Messages.titleCase(t.title()) + ".");
		} catch (RuntimeException e) {
			GLog.w(playerName(true) + "'s talent upgrade failed.");
		}
		//always resend: the guest's display copy took the point optimistically
		shadowAllySheet = null;
		wakeDeltaThread();
	}

	//coop37 (W1): guest, render thread (QuickSlotButton.set): player 2
	//bound an item to one of his quickslots. The guest's bar is his synced
	//display sheet's (guestAdoptSheet), so a purely local binding was
	//overwritten by the host's next allySheet resend and never reached his
	//real sheet. Like a talent point: the display copy takes it at once
	//(QuickSlotButton.set already did), the host applies it to the real
	//sheet and its sheet signature (which carries the quickslot refs)
	//resends the authoritative bar. Zero time: no order, no slot.
	public static void guestQuickslotAssigned(int slot, Item item) {
		if (!active || role != Role.GUEST || item == null) return;
		CoopAllyHero sheet = guestSheet();
		if (sheet == null || Dungeon.quickslot != sheet.quickslot) return;
		String ref = itemRefOf(sheet, item);
		if (ref == null) return;
		netSend("{\"type\":\"qslot\",\"slot\":\"" + slot + "\",\"ref\":\"" + esc(typedRef(ref)) + "\"}");
	}

	//coop37 (W1): host, render thread: apply one of player 2's quickslot
	//bindings to his real sheet. Same thread discipline as
	//hostApplyAllyTalent (the actor thread reads sheet.quickslot inside
	//asAlly / withAllyQuickslot): only while it is idle and no swap is up,
	//else retried next frame. A stale ref (his pack changed meanwhile) is
	//refused and the truth resent, so the guest's optimistic copy reverts.
	private static void hostApplyAllyQuickslot(int slot, String ref, int tries) {
		if (!active || role != Role.HOST) return;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null) return;
		if (!GameScene.actorThreadIdle() || allySwapActive()) {
			if (tries < TALENT_RETRY_FRAMES) {
				postToRender(() -> hostApplyAllyQuickslot(slot, ref, tries + 1));
			} else {
				shadowAllySheet = null;
				wakeDeltaThread();
			}
			return;
		}
		CoopAllyHero sheet = ally.sheet();
		Item item = resolveItemRef(sheet, ref);
		if (item != null && slot >= 0 && slot < QuickSlot.SIZE && item.defaultAction() != null) {
			sheet.quickslot.setSlot(slot, item);
		}
		shadowAllySheet = null;
		wakeDeltaThread();
	}

	//Item.execute's backstop (blockItemUse): open inside a routed action
	public static boolean itemActionOpen() {
		return active && (itemActionDepth > 0 || allySwapDepth > 0);
	}

	//pre-supplied targets for player 2's action (set only around the
	//synchronous execute in runAllyItemAction)
	private static boolean presetActive = false;
	private static int presetCell = -1;
	private static Item presetItem = null;
	//coop35 (W6): a composed choice (see suppressAllyWindow) and the item
	//whose action is running
	private static int presetChoice = -1;
	private static Item presetActionItem = null;

	//GameScene.selectCell: during player 2's action, never show a
	//selector on the host's screen: feed the guest's chosen cell (or
	//cancel when none was composed). Returns true when handled.
	public static boolean presuppliedCell(com.shatteredpixel.shatteredpixeldungeon.scenes.CellSelector.Listener listener) {
		if (!active || listener == null) return false;
		if (allySwapDepth == 0) {
			//coop36 (W1): player 1's consumed item action, composed when
			//he queued it (submitHeroItemAction): fed once, no selector
			int hc = heroPresetCell;
			//(run 2: only while his consumed item action is still in flight,
			//so a stale target can never feed an unrelated selector such as
			//the examine tool)
			if (role == Role.HOST && hc >= 0 && heroAbilityInFlight) {
				heroPresetCell = -1;
				listener.onSelect(hc);
				return true;
			}
			return false;
		}
		if (presetActive && presetCell >= 0) {
			int c = presetCell;
			presetCell = -1; //one selector per composed target
			listener.onSelect(c);
		} else {
			listener.onSelect(null);
		}
		return true;
	}

	public static boolean presuppliedItem(com.shatteredpixel.shatteredpixeldungeon.windows.WndBag.ItemSelector selector) {
		if (!active || allySwapDepth == 0 || selector == null) return false;
		Item it = presetActive ? presetItem : null;
		presetItem = null;
		if (it != null && selector.itemSelectable(it)) {
			selector.onSelect(it);
		} else {
			selector.onSelect(null);
		}
		return true;
	}

	//GameScene.show: a window opened by player 2's action (a confirm
	//prompt, an info window) would appear on the HOST's screen and wait
	//on player 1. Suppressed: the action proceeds as if dismissed.
	public static boolean suppressAllyWindow() {
		return suppressAllyWindow(null);
	}

	//coop35 (W6, run 2): the windows player 2 CAN answer. A choice the
	//guest composed before sending (presetChoice: his subclass for the
	//Tengu mask, his armor ability for the King's crown) is applied here,
	//inside the swap, exactly as the window's button would have. Every
	//other window opened by his action is suppressed with a notice (no
	//silent no-op): a guest window mechanism for confirm prompts and
	//item-choice windows is REMAINING in the report.
	public static boolean suppressAllyWindow(com.watabou.noosa.Group wnd) {
		if (!(active && allySwapDepth > 0)) return false;
		//run 3: never shown here, so it must not keep the host's keys
		if (wnd instanceof com.shatteredpixel.shatteredpixeldungeon.ui.Window) {
			((com.shatteredpixel.shatteredpixeldungeon.ui.Window) wnd).coopDetachInput();
		}
		Hero user = Dungeon.hero;
		Item it = presetActive ? presetActionItem : null;
		int choice = presetActive ? presetChoice : -1;
		if (choice >= 0 && it instanceof com.shatteredpixel.shatteredpixeldungeon.items.TengusMask
				&& wnd instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndChooseSubclass) {
			presetChoice = -1;
			HeroSubClass[] ways = user.heroClass.subClasses();
			if (choice < ways.length) {
				((com.shatteredpixel.shatteredpixeldungeon.items.TengusMask) it).choose(ways[choice]);
			}
			return true;
		}
		if (choice >= 0 && it instanceof com.shatteredpixel.shatteredpixeldungeon.items.KingsCrown
				&& wnd instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndChooseAbility) {
			presetChoice = -1;
			com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.ArmorAbility[] abs = user.heroClass.armorAbilities();
			if (choice < abs.length && user.belongings.armor() != null) {
				((com.shatteredpixel.shatteredpixeldungeon.items.KingsCrown) it).upgradeArmor(user, user.belongings.armor(), abs[choice]);
			}
			return true;
		}
		//run 3: option and upgrade-confirm windows are relayed to the guest
		//(the guest window mechanism); player 2 stays parked, his action in
		//flight, until the guest answers (applyAllyWindowAnswer)
		if (role == Role.HOST && pendingAllyWnd == null && relayAllyWindow(wnd)) {
			return true;
		}
		//run 4: an info-only window (Divination's list): shown on the guest,
		//one-way; player 2 is not parked for it (his action continues and
		//charges/releases as usual)
		if (role == Role.HOST && wnd instanceof CoopRelayWindow.Info) {
			CoopRelayWindow.Info info = (CoopRelayWindow.Info) wnd;
			String t = info.coopTitle();
			String m = info.coopMessage();
			String data = (t == null ? "" : t) + WND_SEP + (m == null ? "" : m);
			netSend("{\"type\":\"allyInfo\",\"data\":\""
					+ Base64.getEncoder().encodeToString(data.getBytes(java.nio.charset.StandardCharsets.UTF_8))
					+ "\"}");
			return true;
		}
		GLog.w(playerName(true) + ": that needs a choice window, which isn't available to Player 2 yet.");
		return true;
	}

	//***
	// coop35 run 3: the guest window mechanism (choice/confirm windows
	// opened by player 2's item actions)
	//***

	//host: the relayed window awaiting the guest's answer, and its id
	private static volatile Object pendingAllyWnd = null;
	private static int pendingAllyWndId = 0;
	private static final char WND_SEP = '\u0001';

	//host, render thread, inside the swap: relay a WndOptions (title,
	//message, options, which are enabled) or a WndUpgrade (as an
	//upgrade/back choice) to the guest. false = not a relayable window
	private static boolean relayAllyWindow(com.watabou.noosa.Group wnd) {
		String title;
		String msg;
		String[] opts;
		boolean[] en;
		if (wnd instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions) {
			com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions w =
					(com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions) wnd;
			title = w.coopTitle();
			msg = w.coopMessage();
			opts = w.coopOptions();
			en = new boolean[opts.length];
			for (int i = 0; i < opts.length; i++) en[i] = w.coopEnabled(i);
		} else if (wnd instanceof CoopRelayWindow) {
			//run 4: the custom choice windows (augmentation, intuition,
			//metamorphosis choose/replace, alchemize)
			CoopRelayWindow w = (CoopRelayWindow) wnd;
			title = w.coopTitle();
			msg = w.coopMessage();
			opts = w.coopOptions();
			if (opts == null) return false;
			en = new boolean[opts.length];
			for (int i = 0; i < opts.length; i++) en[i] = w.coopEnabled(i);
		} else if (wnd instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade) {
			com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade w =
					(com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade) wnd;
			title = com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(
					com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade.class, "title");
			msg = "Upgrade your " + w.coopItemName() + "?";
			opts = new String[]{
					com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(
							com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade.class, "upgrade"),
					com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(
							com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade.class, "back")};
			en = new boolean[]{true, true};
		} else {
			return false;
		}
		if (opts.length == 0) return false;
		StringBuilder sb = new StringBuilder();
		sb.append(title == null ? "" : title).append(WND_SEP).append(msg == null ? "" : msg);
		for (String o : opts) sb.append(WND_SEP).append(o == null ? "" : o);
		StringBuilder e = new StringBuilder();
		for (boolean b : en) e.append(b ? '1' : '0');
		pendingAllyWnd = wnd;
		int id = ++pendingAllyWndId;
		netSend("{\"type\":\"allyWnd\",\"id\":\"" + id + "\",\"data\":\""
				+ Base64.getEncoder().encodeToString(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))
				+ "\",\"en\":\"" + e + "\"}");
		return true;
	}

	//host: drop a pending relayed window (player 2 released, the action
	//abandoned, the session reset) and close the guest's copy
	private static void dropPendingAllyWindow() {
		if (pendingAllyWnd == null) return;
		Object w = pendingAllyWnd;
		pendingAllyWnd = null;
		if (w instanceof com.shatteredpixel.shatteredpixeldungeon.ui.Window) {
			((com.shatteredpixel.shatteredpixeldungeon.ui.Window) w).hide();
		}
		if (active && role == Role.HOST) netSend("{\"type\":\"allyWndClose\"}");
	}

	//host, render thread: the guest answered (index, or -1 for back).
	//Player 2 is still parked with his action in flight (the actor thread
	//waits on him, as the whole game waits while vanilla's window is
	//open). The answer runs inside the swap exactly as the window's button
	//would have; any time it charges lands on his clock and releases him
	//as usual. A cancel, or a choice that charges nothing, releases him
	//with nothing charged.
	private static void applyAllyWindowAnswer(int id, int index) {
		if (!active || role != Role.HOST) return;
		Object w = pendingAllyWnd;
		if (w == null || id != pendingAllyWndId) return;
		pendingAllyWnd = null;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null || !ally.itemInFlight()) {
			if (w instanceof com.shatteredpixel.shatteredpixeldungeon.ui.Window) {
				((com.shatteredpixel.shatteredpixeldungeon.ui.Window) w).hide();
			}
			return;
		}
		CoopAllyHero sheet = ally.sheet();
		boolean valid = index >= 0;
		if (valid && w instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions) {
			com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions o =
					(com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions) w;
			valid = index < o.coopOptions().length && o.coopEnabled(index);
		}
		if (valid && w instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade) {
			valid = index == 0;
		}
		if (valid && w instanceof CoopRelayWindow) {
			CoopRelayWindow r = (CoopRelayWindow) w;
			String[] ro = r.coopOptions();
			valid = ro != null && index < ro.length && r.coopEnabled(index);
		}
		if (!valid && (w instanceof CoopRelayWindow || (w instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions
				&& overridesBack((com.shatteredpixel.shatteredpixeldungeon.ui.Window) w)))) {
			//run 4: a custom window's back runs its own onBackPressed inside
			//the swap, as the host's back key would have (e.g. the
			//metamorphosis cancel confirm, itself relayed again; a re-opened
			//item selector gets nothing composed and ends)
			//coop36 (W5 F3): WndOptions subclasses with their own back
			//(Enchantment/Glyph select, metamorphosis and other cancel
			//confirms, ...) get the same treatment, and a back the window
			//REFUSES (its onBackPressed neither hid it nor opened another
			//relayed window: the vanilla "do nothing, reader has to cancel")
			//leaves it standing: it is relayed to the guest again and player
			//2 stays parked, exactly as player 1's back key does nothing on
			//that window. Before coop36 every relayed WndOptions treated the
			//guest's back as hide-and-release, so player 2 could dismiss
			//windows player 1 cannot
			final com.shatteredpixel.shatteredpixeldungeon.ui.Window win =
					(com.shatteredpixel.shatteredpixeldungeon.ui.Window) w;
			win.coopHideCalled = false;
			runAllyWindowStep(ally, sheet, () -> {
				win.onBackPressed();
				if (!win.coopHideCalled && pendingAllyWnd == null) {
					relayAllyWindow(win);
				}
			});
			return;
		}
		if (valid && w instanceof CoopRelayWindow) {
			final int ix = index;
			runAllyWindowStep(ally, sheet, () -> ((CoopRelayWindow) w).coopSelect(ix));
			return;
		}
		if (!valid) {
			//back / cancel: the window closes, nothing more happens (vanilla's
			//re-shown selectors would have nothing composed: same result)
			((com.shatteredpixel.shatteredpixeldungeon.ui.Window) w).hide();
			if (!sheet.actionCharged() && !sheet.actionAsync()) releaseAllyNow(ally);
			wakeDeltaThread();
			return;
		}
		sheet.resetActionFlags();
		presetActive = true;
		presetCell = -1;
		presetItem = null;
		presetChoice = -1;
		presetActionItem = null;
		try {
			asAlly(ally, () -> {
				itemActionDepth++;
				try {
					if (w instanceof com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade) {
						((com.shatteredpixel.shatteredpixeldungeon.windows.WndUpgrade) w).coopConfirm();
					} else {
						com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions o =
								(com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions) w;
						o.hide();
						o.coopSelect(index);
					}
				} finally {
					itemActionDepth--;
				}
			});
		} catch (RuntimeException e) {
			GLog.w(playerName(true) + "'s item action failed.");
			sheet.resetActionFlags();
		} finally {
			presetActive = false;
		}
		//a nested window (e.g. the next upgrade) keeps him parked again
		if (ally.itemInFlight() && pendingAllyWnd == null
				&& !sheet.actionCharged() && !sheet.actionAsync()) {
			releaseAllyNow(ally);
		}
		wakeDeltaThread();
	}

	//coop36 (W5 F3): whether a relayed window's class (an anonymous
	//subclass included) declares its own onBackPressed below WndOptions /
	//Window. A plain WndOptions keeps the hide-and-release path (its back
	//is Window.hide). Any reflection failure answers false: the old path
	private static boolean overridesBack(com.shatteredpixel.shatteredpixeldungeon.ui.Window w) {
		try {
			Class<?> decl = w.getClass().getMethod("onBackPressed").getDeclaringClass();
			return decl != com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions.class
					&& decl != com.shatteredpixel.shatteredpixeldungeon.ui.Window.class;
		} catch (Exception e) {
			return false;
		}
	}

	//run 4: one step of a relayed custom window (its answer or its back),
	//run exactly like the WndOptions answer above: inside the swap, as a
	//routed item action, with empty pre-supplied targets; then release
	//him unless the step charged time, went async, or opened another
	//relayed window
	private static void runAllyWindowStep(PlayerAlly ally, CoopAllyHero sheet, Runnable step) {
		sheet.resetActionFlags();
		presetActive = true;
		presetCell = -1;
		presetItem = null;
		presetChoice = -1;
		presetActionItem = null;
		try {
			asAlly(ally, () -> {
				itemActionDepth++;
				try {
					step.run();
				} finally {
					itemActionDepth--;
				}
			});
		} catch (RuntimeException e) {
			GLog.w(playerName(true) + "'s item action failed.");
			sheet.resetActionFlags();
		} finally {
			presetActive = false;
		}
		if (ally.itemInFlight() && pendingAllyWnd == null
				&& !sheet.actionCharged() && !sheet.actionAsync()) {
			releaseAllyNow(ally);
		}
		wakeDeltaThread();
	}

	//run 4, guest: an info-only window from player 2's action (no answer)
	private static void guestShowAllyInfo(String data) {
		if (!active || role != Role.GUEST) return;
		String[] f;
		try {
			f = new String(Base64.getDecoder().decode(data), java.nio.charset.StandardCharsets.UTF_8)
					.split(String.valueOf(WND_SEP), -1);
		} catch (IllegalArgumentException e) {
			return;
		}
		if (f.length < 2) return;
		String text = f[0].isEmpty() ? f[1] : f[0] + "\n\n" + f[1];
		GameScene.show(new com.shatteredpixel.shatteredpixeldungeon.windows.WndMessage(text));
	}

	//guest: the relayed window currently shown, and its id
	private static com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions guestAllyWnd = null;
	private static String guestAllyWndId = null;

	private static void guestShowAllyWindow(String id, String data, String en) {
		if (!active || role != Role.GUEST) return;
		String[] f;
		try {
			f = new String(Base64.getDecoder().decode(data), java.nio.charset.StandardCharsets.UTF_8)
					.split(String.valueOf(WND_SEP), -1);
		} catch (IllegalArgumentException e) {
			return;
		}
		if (f.length < 3) return;
		final String[] opts = Arrays.copyOfRange(f, 2, f.length);
		final String enabled = en == null ? "" : en;
		guestCloseAllyWindow();
		final boolean[] answered = {false};
		guestAllyWndId = id;
		guestAllyWnd = new com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions(
				f[0].isEmpty() ? null : f[0], f[1], opts) {
			@Override
			protected boolean enabled(int index) {
				return index >= enabled.length() || enabled.charAt(index) == '1';
			}

			@Override
			protected void onSelect(int index) {
				if (answered[0]) return;
				answered[0] = true;
				guestAllyWnd = null;
				netSend("{\"type\":\"allyWndAnswer\",\"id\":\"" + id + "\",\"index\":\"" + index + "\"}");
			}

			@Override
			public void onBackPressed() {
				super.onBackPressed();
				if (answered[0]) return;
				answered[0] = true;
				guestAllyWnd = null;
				netSend("{\"type\":\"allyWndAnswer\",\"id\":\"" + id + "\",\"index\":\"-1\"}");
			}
		};
		GameScene.show(guestAllyWnd);
	}

	private static void guestCloseAllyWindow() {
		com.shatteredpixel.shatteredpixeldungeon.windows.WndOptions w = guestAllyWnd;
		guestAllyWnd = null;
		guestAllyWndId = null;
		if (w != null && w.parent != null) w.hide();
	}

	//guest: actions whose vanilla execute opens a fixed choice window;
	//the guest picks first and the index travels as the order's tCell
	private static boolean actionNeedsChoice(Item item, String action) {
		return (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.TengusMask
				|| item instanceof com.shatteredpixel.shatteredpixeldungeon.items.KingsCrown)
				&& "WEAR".equals(action);
	}

	//***
	// coop35 run 3: player 2's ActionIndicator abilities (Berserk,
	// Momentum free-run, Preparation, the Champion's weapon swap)
	//***

	//the pseudo item ref an indicator-ability order carries ("A"; real
	//refs start with 'e' or 'b'). The order's action is the kind code
	//(indicatorKind), its tCell Preparation's composed target cell.
	private static final String INDICATOR_REF = "A";

	//host: player 2's current indicator action, as vanilla's buffs would
	//have put it on his own button (ActionIndicator.setAction routes his
	//hero-target buffs' calls here instead of onto player 1's button)
	private static volatile com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action hostAllyAction = null;

	public static void noteAllyAction(com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action a) {
		if (!active || role != Role.HOST) return;
		if (hostAllyAction == a) return;
		hostAllyAction = a;
		wakeDeltaThread();
	}

	public static void clearAllyAction(com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action a) {
		if (a != null && hostAllyAction == a) {
			hostAllyAction = null;
			wakeDeltaThread();
		}
	}

	//the four fitted indicator abilities (the same set ActionIndicator's
	//host click fits for player 1, coop33 W10); null = not fitted
	private static String indicatorKind(Object a) {
		if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Berserk) return "BERSERK";
		if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Momentum) return "MOMENTUM";
		if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation) return "PREP";
		if (a instanceof com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger) return "CHAMP";
		return null;
	}

	//host: the recorded action if it is still live (its buff still on
	//player 2's body, he is alive and not downed), else null
	private static com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action liveAllyAction() {
		com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action a = hostAllyAction;
		if (a == null || indicatorKind(a) == null) return null;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null || !ally.isAlive() || ally.isDowned()) return null;
		if (a instanceof Buff && !ally.buffs().contains(a)) return null;
		if (a instanceof com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger
				&& ally.sheet().subClass != HeroSubClass.CHAMPION) return null;
		return a;
	}

	//host, delta thread: "kind|icon|color|meter|name", or "" for no action.
	//run 4: meter = the text vanilla's secondary visual draws (rage %,
	//momentum stacks, preparation turns; empty for the Champion swap, whose
	//guest visuals come from his synced sheet's weapons)
	private static String allyActionDescriptor() {
		try {
			com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action a = liveAllyAction();
			if (a == null) return "";
			String name = a.actionName();
			name = name == null ? "" : name.replace("\"", "").replace("\\", "").replace("|", "");
			String meter = "";
			if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Berserk) {
				meter = ((com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Berserk) a).coopMeterText();
			} else if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Momentum) {
				meter = ((com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Momentum) a).coopMeterText();
			} else if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation) {
				meter = ((com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation) a).coopMeterText();
			}
			meter = meter == null ? "" : meter.replace("|", "").replace("\"", "").replace("\\", "");
			return indicatorKind(a) + "|" + a.actionIcon() + "|" + a.indicatorColor() + "|" + meter + "|" + name;
		} catch (RuntimeException e) {
			//a racing read: the next pass retries
			return shadowAllyAct == null ? "" : shadowAllyAct;
		}
	}

	//guest: the button the guest's ActionIndicator shows for player 2's
	//own ability. Display only: its click sends the intent; the host runs
	//the real buff's doAction for him
	public static class GuestAllyAction implements com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action {
		final String kind;
		final int icon;
		final int color;
		final String name;
		//run 4: the meter text (rage %, stacks, turns), "" for none
		final String meter;

		GuestAllyAction(String kind, int icon, int color, String meter, String name) {
			this.kind = kind;
			this.icon = icon;
			this.color = color;
			this.meter = meter == null ? "" : meter;
			this.name = name;
		}

		//run 4: vanilla's visuals, rebuilt from synced state: the meter as
		//the buffs draw it; the Champion swap's two weapons from his synced
		//sheet (MeleeWeapon.Charger's primary/secondary visuals)
		@Override
		public com.watabou.noosa.Visual primaryVisual() {
			Hero s = "CHAMP".equals(kind) ? guestSheet() : null;
			if (s == null) return new com.shatteredpixel.shatteredpixeldungeon.ui.HeroIcon(this);
			com.watabou.noosa.Image ico = s.belongings.weapon == null
					? new com.shatteredpixel.shatteredpixeldungeon.ui.HeroIcon(this)
					: new com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSprite(s.belongings.weapon);
			ico.width += 4;
			return ico;
		}

		@Override
		public com.watabou.noosa.Visual secondaryVisual() {
			if ("CHAMP".equals(kind)) {
				Hero s = guestSheet();
				if (s == null) return null;
				com.watabou.noosa.Image ico = s.belongings.secondWep == null
						? new com.shatteredpixel.shatteredpixeldungeon.ui.HeroIcon(this)
						: new com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSprite(s.belongings.secondWep);
				ico.scale.set(com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene.align(0.51f));
				ico.brightness(0.6f);
				return ico;
			}
			if (meter.isEmpty()) return null;
			com.watabou.noosa.BitmapText txt = new com.watabou.noosa.BitmapText(
					com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene.pixelFont);
			txt.text(meter);
			txt.hardlight(com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite.POSITIVE);
			txt.measure();
			return txt;
		}

		@Override
		public String actionName() {
			return name;
		}

		@Override
		public int actionIcon() {
			return icon;
		}

		@Override
		public int indicatorColor() {
			return color;
		}

		@Override
		public void doAction() {
			guestUseAllyAction(this);
		}
	}

	//guest, render thread (delta)
	private static void applyAllyAction(String data) {
		if (role != Role.GUEST) return;
		if (data.isEmpty()) {
			com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action cur =
					com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.action;
			if (cur instanceof GuestAllyAction) {
				com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.clearAction(cur);
			}
			return;
		}
		//run 4: "kind|icon|color|meter|name" (name last: it is sanitized)
		String[] f = data.split("\\|", 5);
		if (f.length != 5) return;
		try {
			com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.setAction(
					new GuestAllyAction(f[0], Integer.parseInt(f[1]), Integer.parseInt(f[2]), f[3], f[4]));
		} catch (NumberFormatException e) {
			//malformed: ignore
		}
	}

	//guest, render thread: the button was clicked. Preparation's target is
	//composed here (the host feeds no selector for it); the rest have none
	private static void guestUseAllyAction(GuestAllyAction a) {
		if (!active || role != Role.GUEST) return;
		if (localDowned()) {
			localWarning("You are down. Your partner can revive you.");
			return;
		}
		if ("PREP".equals(a.kind)) {
			GameScene.selectCell(new com.shatteredpixel.shatteredpixeldungeon.scenes.CellSelector.Listener() {
				@Override
				public void onSelect(Integer cell) {
					if (cell != null) sendAllyActionIntent(a.kind, cell);
				}

				@Override
				public String prompt() {
					return "Choose a target to assassinate";
				}
			});
			return;
		}
		sendAllyActionIntent(a.kind, -1);
	}

	private static void sendAllyActionIntent(String kind, int cell) {
		if (!active || role != Role.GUEST) return;
		guestIntentSent = true;
		netSend("{\"type\":\"intent\",\"order\":\""
				+ encodeOrder(new Order(INDICATOR_REF, kind, cell, null)) + "\"}");
	}

	//host, render thread: run one consumed indicator-ability order for
	//player 2, in the ITEM order's shape (he is parked with itemInFlight,
	//the metronome counts it as in flight; zero-time abilities release him
	//with nothing charged, exactly as the hero's W10 activation of the same
	//ability charges nothing). Runs the REAL buff's doAction inside asAlly,
	//so its Dungeon.hero reads (the Champion's belongings and subclass) are
	//his sheet. Preparation is player 2-specific (runAllyPreparation).
	private static void runAllyIndicatorAction(PlayerAlly ally, Order o) {
		CoopAllyHero sheet = ally.sheet();
		com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action a = liveAllyAction();
		if (!ally.isAlive() || a == null || !o.action.equals(indicatorKind(a))) {
			GLog.w(playerName(true) + "'s ability isn't ready.");
			releaseAllyNow(ally);
			wakeDeltaThread();
			return;
		}
		sheet.resetActionFlags();
		if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation) {
			runAllyPreparation(ally, (com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation) a, o.tCell);
			wakeDeltaThread();
			return;
		}
		try {
			asAlly(ally, () -> {
				itemActionDepth++;
				try {
					a.doAction();
				} finally {
					itemActionDepth--;
				}
			});
		} catch (RuntimeException e) {
			GLog.w(playerName(true) + "'s ability failed.");
			sheet.resetActionFlags();
		}
		if (ally.itemInFlight() && !sheet.actionCharged() && !sheet.actionAsync()) {
			releaseAllyNow(ally);
		}
		wakeDeltaThread();
	}

	//Preparation.attack's listener for player 2: vanilla's checks and
	//blink with his BODY as the mover and HIS field of view, then his
	//attack order (vanilla: curAction = Attack + next(); the sheet never
	//acts, so the order goes to the body, which attacks on release, the
	//attack charging its own attack time as vanilla's does). The blink
	//itself is free, as in vanilla. Render thread, actor thread parked on
	//him (itemInFlight), so the reads and the move race nothing.
	private static void runAllyPreparation(PlayerAlly ally,
			com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation prep, int cell) {
		CoopAllyHero sheet = ally.sheet();
		sheet.syncFromBody();
		Level level = Dungeon.level;
		Char enemy = (cell >= 0 && level != null && cell < level.length()) ? Actor.findChar(cell) : null;
		boolean[] fov = ally.fieldOfView;
		if (enemy == null || ally.isCharmedBy(enemy)
				|| enemy instanceof com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.NPC
				|| enemy.alignment != Char.Alignment.ENEMY
				|| fov == null || cell >= fov.length || !fov[cell]
				|| enemy == ally || enemy == realHero()) {
			GLog.w(attributed(true, com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(
					com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation.class, "no_target")));
			releaseAllyNow(ally);
			return;
		}
		if (!sheet.canAttack(enemy)) {
			int lvlIdx = Math.max(0, Math.min(prep.attackLevel() - 1,
					com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation.AttackLevel.values().length - 1));
			int blink = com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation.AttackLevel.values()[lvlIdx].blinkDistance();
			PathFinder.buildDistanceMap(ally.pos,
					com.watabou.utils.BArray.or(level.passable, level.avoid, null), blink);
			int dest = -1;
			for (int i : PathFinder.NEIGHBOURS8) {
				int c = cell + i;
				if (c < 0 || c >= level.length()) continue;
				if (Actor.findChar(c) != null) continue;
				if (!level.passable[c] && !(ally.flying && level.avoid[c])) continue;
				if (dest == -1 || PathFinder.distance[dest] > PathFinder.distance[c]) {
					dest = c;
				} else if (PathFinder.distance[dest] == PathFinder.distance[c]) {
					if (level.trueDistance(ally.pos, dest) > level.trueDistance(ally.pos, c)) {
						dest = c;
					}
				}
			}
			if (dest == -1 || PathFinder.distance[dest] == Integer.MAX_VALUE || ally.rooted) {
				GLog.w(attributed(true, com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(
						com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation.class, "out_of_reach")));
				releaseAllyNow(ally);
				return;
			}
			ally.pos = dest;
			level.occupyCell(ally);
			if (ally.sprite != null) {
				ally.sprite.place(ally.pos);
				ally.sprite.turnTo(ally.pos, cell);
			}
			com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(ally.pos).burst(
					com.shatteredpixel.shatteredpixeldungeon.effects.Speck.factory(
							com.shatteredpixel.shatteredpixeldungeon.effects.Speck.WOOL), 6);
			Sample.INSTANCE.play(com.shatteredpixel.shatteredpixeldungeon.Assets.Sounds.PUFF);
			level.updateFieldOfView(ally, ally.fieldOfView);
			sheet.syncFromBody();
		}
		//his attack order, consumed as the action's continuation (released
		//below, the body's next act executes it: vanilla's next())
		ally.handleCell(enemy.pos);
		releaseAllyNow(ally);
	}

	//host, render thread: run one consumed ITEM order for player 2
	private static void runAllyItemAction(PlayerAlly ally, Order o) {
		if (!active || role != Role.HOST || ally == null) return;
		if (!ally.itemInFlight()) return; //taken back (X) before it ran
		//run 3: an indicator ability rides the ITEM order's shape
		if (INDICATOR_REF.equals(o.itemRef)) {
			runAllyIndicatorAction(ally, o);
			return;
		}
		CoopAllyHero sheet = ally.sheet();
		Item item = resolveItemRef(sheet, o.itemRef);
		if (!ally.isAlive() || item == null) {
			//coop38 (W3b): the item is gone (used up or lost since he queued
			//it, possible once a phase-1 resolution runs first): the standard
			//fizzle warning, and he is released with nothing charged, so his
			//next act finds an empty slot and parks (never a stuck slot)
			if (item == null && ally.isAlive()) {
				noteFedFizzle(false);
			} else {
				GLog.w(playerName(true) + "'s item action couldn't start.");
			}
			releaseAllyNow(ally);
			return;
		}
		//host-authoritative: re-check the session refusals for him
		String refusal = sessionItemRefusal(item, o.action, true, sheet);
		if (refusal != null) {
			GLog.w(playerName(true) + ": " + refusal);
			releaseAllyNow(ally);
			return;
		}
		sheet.resetActionFlags();
		presetActive = true;
		presetActionItem = item;
		presetChoice = actionNeedsChoice(item, o.action) ? o.tCell : -1;
		//coop38 (W3): aimed at an enemy: wherever that enemy is NOW
		presetCell = presetChoice >= 0 ? -1 : resolveTrackedCell(ally, o.tChar, o.tCell);
		presetItem = o.tItem == null ? null : resolveItemRef(sheet, o.tItem);
		final boolean[] ran = {false};
		try {
			asAlly(ally, () -> {
				if (!item.actions(sheet).contains(o.action)) return;
				ran[0] = true;
				itemActionDepth++;
				try {
					item.execute(sheet, o.action);
				} finally {
					itemActionDepth--;
				}
			});
		} catch (RuntimeException e) {
			//an item path that can't run for player 2: never wedge the
			//session on it
			GLog.w(playerName(true) + "'s item action failed.");
			sheet.resetActionFlags();
		} finally {
			presetActive = false;
			presetCell = -1;
			presetItem = null;
			presetChoice = -1;
			presetActionItem = null;
		}
		if (!ran[0]) {
			GLog.w(playerName(true) + "'s item action couldn't start.");
		}
		//zero-time / refused: nothing charged and nothing animating. The
		//ally is released with no time spent (the hero's W10 zero-time
		//activation leaves him parked at his input point the same way)
		if (ally.itemInFlight() && pendingAllyWnd == null
				&& !sheet.actionCharged() && !sheet.actionAsync()) {
			releaseAllyNow(ally);
		}
		wakeDeltaThread();
	}

	//the sheet's next() (and the body's operate completion while an
	//item action is in flight): the action is over
	public static void allyItemActionReleased(PlayerAlly ally) {
		if (ally == null) return;
		if (allySwapDepth > 0) {
			deferredRelease = ally;
			return;
		}
		releaseAllyNow(ally);
	}

	private static void releaseAllyNow(PlayerAlly ally) {
		//run 3: the action is over, so a relayed window can't be answered
		dropPendingAllyWindow();
		//an asynchronous action's landing (zap, throw, chains) may have
		//healed or moved the sheet after asAlly returned: copy it over
		ally.sheet().syncToBody();
		if (ally.itemInFlight()) ally.endItemAction();
		ally.next();
		wakeDeltaThread();
	}

	private static void abandonUnchargedAllyItem(PlayerAlly ally) {
		if (ally.itemInFlight() && !ally.sheet().actionCharged() && !ally.sheet().actionAsync()) {
			releaseAllyNow(ally);
		}
	}

	//coop35 (W4): player 2's ankh, the mirror of Hero.die's ankh block
	//for the ankh holder = player 2 (his own sheet's belongings; blessed
	//preferred, as vanilla). Blessed: HP = HT/4, cured, invulnerable,
	//ankh consumed, same spot (vanilla Hero.die). Unblessed: vanilla's
	//resurrect (InterlevelScene.resurrect + Hero.resurrect) applied to
	//player 2 on THIS floor: full HP, LostInventory, 3 turns of
	//invisibility, a LostBackpack left where he fell, and a respawn
	//cell at least ~30 tiles away chosen by vanilla's own loop. Not
	//mirrored (hero-global, see the report): the floor memory wipe, the
	//sealed-floor regeneration, and the keep-items window. Runs in every
	//mode (ally-only). Returns true when player 2 was saved.
	public static boolean allyAnkhSaves(PlayerAlly ally, Object cause) {
		if (ally == null || ally.isDowned()) return false;
		CoopAllyHero sheet = ally.sheet();
		com.shatteredpixel.shatteredpixeldungeon.items.Ankh ankh = null;
		for (com.shatteredpixel.shatteredpixeldungeon.items.Ankh i
				: sheet.belongings.getAllItems(com.shatteredpixel.shatteredpixeldungeon.items.Ankh.class)) {
			if (ankh == null || i.isBlessed()) ankh = i;
		}
		if (ankh == null) return false;
		final com.shatteredpixel.shatteredpixeldungeon.items.Ankh used = ankh;
		ally.clearOrders();
		withAllyQuickslot(sheet, () -> used.detach(sheet.belongings.backpack));
		com.shatteredpixel.shatteredpixeldungeon.Statistics.ankhsUsed++;
		com.shatteredpixel.shatteredpixeldungeon.journal.Catalog.countUse(com.shatteredpixel.shatteredpixeldungeon.items.Ankh.class);
		if (used.isBlessed()) {
			ally.HP = Math.max(1, ally.HT / 4);
			com.shatteredpixel.shatteredpixeldungeon.items.potions.PotionOfHealing.cure(ally);
			Buff.prolong(ally, com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Invulnerability.class,
					com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Invulnerability.DURATION);
			if (ally.sprite != null) {
				com.shatteredpixel.shatteredpixeldungeon.effects.SpellSprite.show(ally,
						com.shatteredpixel.shatteredpixeldungeon.effects.SpellSprite.ANKH);
			}
			GameScene.flash(0x80FFFF40);
			Sample.INSTANCE.play(com.shatteredpixel.shatteredpixeldungeon.Assets.Sounds.TELEPORT);
			GLog.w(attributed(true, com.shatteredpixel.shatteredpixeldungeon.messages.Messages.get(Hero.class, "revive")));
		} else {
			Level level = Dungeon.level;
			int invPos = ally.pos;
			int dest = -1;
			int tries = 0;
			if (level != null) {
				do {
					dest = level.randomRespawnCell(ally);
					tries++;
				} while (tries < 1000 && dest != -1 && (level.traps.get(dest) != null
						|| (level.plants.get(dest) != null && tries < 500)
						|| level.trueDistance(invPos, dest) <= 30 - (tries / 10)));
			}
			ally.HP = ally.HT;
			//coop36 (W4): LostInventory now flips player 2's SHEET belongings
			//(LostInventory.owner -> heroOf), so his non-kept gear is disabled
			//exactly as the hero's is (Belongings.weapon()/armor()/ring()/...
			//answer null for it, and its iterator skips it)
			Buff.affect(ally, com.shatteredpixel.shatteredpixeldungeon.actors.buffs.LostInventory.class);
			Buff.affect(ally, com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Invisibility.class, 3f);
			allyResurrectItems(ally);
			if (level != null) {
				Heap lost = level.drop(new com.shatteredpixel.shatteredpixeldungeon.items.LostBackpack(), invPos);
				if (lost != null && lost.sprite != null) lost.sprite.drop(invPos);
			}
			if (dest != -1) {
				com.shatteredpixel.shatteredpixeldungeon.items.scrolls.ScrollOfTeleportation.appear(ally, dest);
				if (level != null) level.occupyCell(ally);
			}
			GameScene.flash(0x80FFFF40);
			Sample.INSTANCE.play(com.shatteredpixel.shatteredpixeldungeon.Assets.Sounds.TELEPORT);
			GLog.w(playerName(true) + " was resurrected by an ankh, without their pack.");
		}
		return true;
	}

	//coop36 (W4): Hero.resurrect's item half, for player 2 after his
	//unblessed ankh (LostInventory already applied). Vanilla's live() wipes
	//every buff that doesn't persist through a revive, which is what stops
	//the lost items' chargers (wand chargers, artifact and ring buffs, the
	//class armor and duelist chargers, the seal's shield), then re-activates
	//only the items kept through lost inventory (the Belongings iterator
	//now skips the rest). Player 2's body never died, so its item buffs
	//were still running: his rings, artifacts and wand charging kept
	//working, and the LostBackpack later "restored" items that were never
	//disabled. Only the item-sourced buffs are wiped here (his body also
	//carries co-op state buffs that live() was never written for); then
	//vanilla's activation loop runs with his sheet as the hero
	private static void allyResurrectItems(final PlayerAlly ally) {
		final CoopAllyHero sheet = ally.sheet();
		for (Buff b : ally.buffs().toArray(new Buff[0])) {
			if (b.revivePersists) continue;
			if (b instanceof com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand.Charger
					|| b instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.Artifact.ArtifactBuff
					|| b instanceof com.shatteredpixel.shatteredpixeldungeon.items.rings.Ring.RingBuff
					|| b instanceof com.shatteredpixel.shatteredpixeldungeon.items.armor.ClassArmor.Charger
					|| b instanceof com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger
					|| b instanceof com.shatteredpixel.shatteredpixeldungeon.items.BrokenSeal.WarriorShield) {
				b.detach();
			}
		}
		asAlly(ally, () -> {
			com.shatteredpixel.shatteredpixeldungeon.items.bags.MagicalHolster holster =
					sheet.belongings.getItem(com.shatteredpixel.shatteredpixeldungeon.items.bags.MagicalHolster.class);
			for (Item i : sheet.belongings) {
				if (i instanceof com.shatteredpixel.shatteredpixeldungeon.items.EquipableItem && i.isEquipped(sheet)) {
					((com.shatteredpixel.shatteredpixeldungeon.items.EquipableItem) i).activate(sheet);
				} else if (i instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.CloakOfShadows
						&& i.keptThroughLostInventory() && sheet.hasTalent(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent.LIGHT_CLOAK)) {
					((com.shatteredpixel.shatteredpixeldungeon.items.artifacts.CloakOfShadows) i).activate(sheet);
				} else if (i instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.HolyTome
						&& i.keptThroughLostInventory() && sheet.hasTalent(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent.LIGHT_READING)) {
					((com.shatteredpixel.shatteredpixeldungeon.items.artifacts.HolyTome) i).activate(sheet);
				} else if (i instanceof com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand && i.keptThroughLostInventory()) {
					if (holster != null && holster.contains(i)) {
						((com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand) i).charge(sheet,
								com.shatteredpixel.shatteredpixeldungeon.items.bags.MagicalHolster.HOLSTER_SCALE_FACTOR);
					} else {
						((com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand) i).charge(sheet);
					}
				} else if (i instanceof com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MagesStaff && i.keptThroughLostInventory()) {
					((com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MagesStaff) i).applyWandChargeBuff(sheet);
				}
			}
			sheet.updateHT(false);
		});
		ally.HT = sheet.HT;
		ally.HP = Math.min(ally.HP, ally.HT);
		Item.updateQuickslot();
	}

	//coop35 (W5): whether a kill belongs to player 2: his body or sheet
	//dealt it, or it happened inside his action (an item he used, his
	//attack, anything resolving while his item action is in flight:
	//the actor thread is parked on him then, so nothing else acts)
	//coop36 (W5 F1): Mob.destroy's kill-bookkeeping gate (XP, enemiesSlain,
	//badges, bestiary, ascension). Vanilla: Dungeon.hero.isAlive(). In a
	//host session: either player alive (a downed player has HP 0, and the
	//partner fighting on to revive him must still earn his kills). Offline
	//and on the guest: exactly vanilla's test
	public static boolean killBookkeepingOpen() {
		if (Dungeon.hero != null && Dungeon.hero.isAlive()) return true;
		if (!active || role != Role.HOST) return false;
		Hero real = realHero();
		if (real != null && real.isAlive()) return true;
		PlayerAlly ally = PlayerAlly.findAlly();
		return ally != null && ally.isAlive();
	}

	public static boolean allyGetsKillCredit(Object cause) {
		if (!active || role != Role.HOST) return false;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null || !ally.isAlive()) return false;
		if (cause == ally || cause == ally.sheet()) return true;
		if (allyActing()) return true;
		return ally.itemInFlight();
	}

	//***
	// Building actions: every input is routed by the host
	//***

	//input from the local player, for their own character (the hero
	//on the host, player 2's character on the guest). On the host
	//it goes through the host routing below; on the guest it
	//crosses the network as an intent and the host routes it on
	//receipt.
	public static void submitLocalInput(String kind, int cell) {
		if (!active) return;
		//coop34 (W5): a downed player's map input is inert (camera and
		//menus still work: they never come through here)
		if (localDowned()) {
			localWarning("You are down. Your partner can revive you.");
			return;
		}
		if (role == Role.HOST) {
			hostRouteInput(true, new Order(kind, cell));
		} else if (role == Role.GUEST) {
			guestIntentSent = true;
			netSend("{\"type\":\"intent\",\"order\":\""
					+ encodeOrder(new Order(kind, cell)) + "\"}");
		}
	}

	//coop31: whether the local tap selector must accept input in
	//every hero state. Vanilla (and every build through coop30)
	//accepts a tap only while Hero.ready is true, i.e. while the
	//hero is parked at his own input point. In a session that is
	//the wrong test on the host: a session tap never acts
	//directly, it goes through hostRouteInput, which handles both
	//an idle hero (slot) and a hero mid-action (direct replace).
	//And there are reachable states where player 1 has nothing
	//queued or in flight (so the metronome waits on HIS input)
	//while Hero.ready is false, because the actor thread parked
	//on player 2's character before the hero reached his input
	//point again: after a fed WAIT (rest() calls busy()), after a
	//render-thread cancel or an interrupt nulls curAction while
	//the ally is scheduled earlier, after paralysis, and in
	//coop30, after every INPUT_YIELD. In each, a ready-gated
	//selector rejects every host tap and the session is wedged
	//for good: the coop30 "can't queue anything for player 1"
	//freeze. The guest already bypasses the ready gate (its
	//allyControlled() is always true), so this makes the host
	//symmetric with it. Read by CellSelector.select and
	//GameScene's selector enabling.
	public static boolean inputOpenInAnyHeroState() {
		return active;
	}

	//coop36 (W1): the item UI (quickslots, the inventory button and pane,
	//the bag keys) follows the same rule as the tap selector. In a session
	//every item action from that UI goes through routeItemAction, which
	//only queues an order (never executes), so Hero.ready says nothing
	//about whether it may be used. Vanilla's ready gate there was the
	//throw soft-lock: after a throw released player 1, the actor thread
	//parked on player 2 before player 1's next input point, Hero.ready
	//stayed false (Item.cast's busy()), and his quickslots and inventory
	//refused every click until a map tap (open in any state) moved him.
	public static boolean itemUiOpen() {
		return active;
	}

	//host only: route one input for one character, the single path
	//both players' inputs take. If the character has an action in
	//flight, the input replaces that action directly, the phase 2
	//local way: Hero.handle / PlayerAlly.handleCell overwrite the
	//current action exactly as a mid-action click does in local
	//play, and a wait cancels the hero's action via Hero.interrupt
	//(the ally just queues its wait instead). The character's slot
	//is cleared too: the replacement supersedes it. If the
	//character is idle, the input replaces its slot, to be taken
	//at its next input point.
	//
	//Runs on the input and net reader threads. The in-flight read
	//(Hero.curAction / the ally's order fields) is a benign race:
	//it only decides whether this input redirects now or lands at
	//the character's next input point a moment later. No liveness
	//decision reads it: parking and holding are decided in-sim at
	//the input points themselves. Either way the party is woken
	//afterwards, because if a character is parked this input may
	//be the one it was waiting for.
	private static void hostRouteInput(boolean heroSide, Order o) {
		if (!active || role != Role.HOST) return;
		Char ch = heroSide ? Dungeon.hero : PlayerAlly.findAlly();
		//coop34 (W5): a downed character takes no orders (the guest
		//blocks its own input too; this covers an intent already in flight)
		if (isDownedBody(ch)) return;
		boolean inFlight = ch != null && ch.isAlive() && (heroSide
				? ((Hero) ch).curAction != null
				: ((PlayerAlly) ch).hasOrders());
		//coop33 run 4 (F2): during the hero's attack swing curAction is
		//still the Attack, and onAttackComplete nulls it when the swing
		//resolves, so a direct replacement now would be wiped and the
		//input lost. Slot it instead: the hero's input point takes it
		//once the swing has resolved (Hero.act parks until then). (The
		//ally needs no such case: its attack order is consumed at
		//launch, so hasOrders() is already false during its swing.)
		if (heroSide && inFlight && ((Hero) ch).coopSwingInFlight()) {
			inFlight = false;
		}
		//coop33 (W10). Hero-side inputs come from the local UI, so
		//this runs on the render thread, serialized with a fitted
		//activation's closure. A new hero input while the hero is
		//still parked from a consumed activation (Hero.ready: no
		//time charged, nothing started) means that activation is
		//over: its target prompt was abandoned, or it was zero-time.
		//Close any prompt it left open and clear the flag, so this
		//input is routed (and wakes the hero) normally; a closure
		//that hasn't run yet is dropped by heroParked's check.
		if (heroSide && heroAbilityInFlight && ch != null && ((Hero) ch).ready) {
			heroAbilityInFlight = false;
			heroPresetCell = -1; //coop36 (W1)
			GameScene.cancelCellSelector();
		}
		//an activation can't redirect a running action the way a
		//tap does: stop the action (as the wait button does) and
		//slot the activation for the hero's next input point
		if (inFlight && heroSide && "ABILITY".equals(o.kind)) {
			((Hero) ch).interrupt();
			inFlight = false;
		}
		//coop35: player 2's item action, the same shape: stop the order
		//in flight (as the X button does, at its step boundary) and slot
		//the action for the ally's next input point
		if (!heroSide && "ITEM".equals(o.kind) && ch instanceof PlayerAlly) {
			if (inFlight) {
				((PlayerAlly) ch).clearOrders();
				inFlight = false;
			}
		}
		//coop35: a new input from player 2 while his consumed item action
		//never charged anything (a refused or abandoned action) means it
		//is over, as for the hero's W10 activation above
		if (!heroSide && ch instanceof PlayerAlly) {
			abandonUnchargedAllyItem((PlayerAlly) ch);
		}
		if (inFlight) {
			if ("WAIT".equals(o.kind)) {
				if (heroSide) {
					((Hero) ch).interrupt();
				} else {
					((PlayerAlly) ch).queueWait();
				}
			} else if (heroSide) {
				((Hero) ch).handle(o.cell);
			} else {
				((PlayerAlly) ch).handleCell(o.cell);
			}
			//coop33 (W5a): the replacement starts executing now
			priceInFlight(heroSide, ch, o);
			synchronized (queueLock) {
				if (heroSide) {
					slotHero = null;
				} else {
					slotAlly = null;
				}
				recomputeSlotTicksLocked();
			}
		} else {
			synchronized (queueLock) {
				if (heroSide) {
					slotHero = o;
				} else {
					slotAlly = o;
				}
				recomputeSlotTicksLocked();
			}
		}
		wakeParty();
	}

	//the clear (X) button: takes back the local player's slotted
	//order and stops their in-flight action at its next step
	//boundary (coop33 W5b, see clearSide; enabled per localCanClear).
	//An attack swing already animating still resolves.
	public static void clearLocalQueue() {
		if (!active) return;
		if (role == Role.HOST) {
			clearSide(true);
		} else if (role == Role.GUEST) {
			guestIntentSent = false;
			//the readout reflects the clear at once; the host's next
			//delta confirms it
			guestAllyTicks = 0;
			netSend("{\"type\":\"qclear\"}");
		}
	}

	//coop33 (W5b): host only. Clears one player's queue: the slotted
	//order, and the in-flight action, stopped the vanilla way at its
	//next step boundary (Hero.interrupt nulls curAction, which act()
	//reads at the boundary; the ally's request is honored at the top
	//of its next act). An attack swing already animating resolves,
	//exactly as a vanilla cancel can't stop a swing mid-animation.
	//The partner's slot and action are never touched. Wakes the party
	//so a parked character re-evaluates the gate at once, and pushes
	//a delta so the guest's readout follows.
	private static void clearSide(boolean heroSide) {
		synchronized (queueLock) {
			if (heroSide) {
				slotHero = null;
			} else {
				slotAlly = null;
			}
			flightPrice[heroSide ? 0 : 1] = -1;
			recomputeSlotTicksLocked();
		}
		if (heroSide) {
			Hero hero = Dungeon.hero;
			if (hero != null && hero.isAlive() && hero.curAction != null) {
				hero.interrupt();
			}
			//a consumed activation (W10) that is still only a prompt
			//(hero parked, nothing charged) is cancelled too; render
			//thread, like the W10 routing that does the same
			if (heroAbilityInFlight && hero != null && hero.ready) {
				heroAbilityInFlight = false;
				pendingHeroAbility = null;
				GameScene.cancelCellSelector();
			}
		} else {
			PlayerAlly ally = PlayerAlly.findAlly();
			if (ally != null && ally.isAlive()) {
				ally.requestClear();
				//coop35: an item action that never charged (a prompt that
				//went nowhere) is taken back too
				abandonUnchargedAllyItem(ally);
			}
		}
		wakeParty();
		wakeDeltaThread();
	}

	//***
	// The input points: feeding, holding, parking (host only)
	//***

	//what a character's input point decided: take the slotted
	//order (FED), or park (PARK). Parking covers every other
	//case: no order yet, or an order the both-must-queue gate
	//isn't ready to start (see heroInputPoint).
	public static final int INPUT_FED = 0;
	public static final int INPUT_PARK = 2;
	//(coop30's INPUT_YIELD was removed in coop31: it could only
	//fire when the partner's feed was gate-blocked, so it never
	//released anything, and its busy() left Hero.ready false,
	//which closed every host input path: the permanent coop30
	//freeze. See CLAUDE-FREEZE-REPORT.md.)

	//takes a character's slot: the slotted order, and the slot is
	//empty afterwards. The readout's slot totals are recomputed
	//here too, so they describe the slot's contents at every
	//moment, not just after input-side mutations.
	private static Order takeSlot(boolean heroSide) {
		Order o;
		synchronized (queueLock) {
			o = heroSide ? slotHero : slotAlly;
			if (heroSide) {
				slotHero = null;
			} else {
				slotAlly = null;
			}
			recomputeSlotTicksLocked();
		}
		if (o != null) {
			//an order was just consumed: push the guest a prompt
			//delta so its readout follows the feed
			wakeDeltaThread();
		}
		return o;
	}

	//the commitment test: is the partner still authorizing the
	//world to run? A player is committed exactly while they have
	//work the engine has not finished metering out: an order
	//slotted, or an action in flight (the engine's own state:
	//Hero.curAction, the ally's order fields). A partner that is
	//dead or gone is always committed: there is nothing to wait
	//for on its behalf.
	//
	//The test is consulted in-sim at every decision point: at a
	//character's input point (may I start my queued action?) and
	//at every step boundary of an action already in flight (may
	//I take my next step?). That placement is what makes the
	//rule time-based: the engine divides every action into
	//steps and prices each step itself, so the commitment lasts
	//exactly as long as the real work does, for every action
	//type, with no estimate involved. A walk priced at 7 that
	//actually takes 5 ends its player's commitment at 5: the
	//priced length is a readout estimate, never an
	//authorization, and the unused ticks are the player's to
	//spend on a new decision, not the system's to wait out
	//(Micah's ruling, coop27). A failed test parks the
	//character, which sleeps the actor thread: that sleep IS
	//the pause, and the partner's next input wakes it
	//(wakeParty) to re-evaluate.
	public static boolean partnerCommitted(boolean heroSide) {
		synchronized (queueLock) {
			if (heroSide ? slotAlly != null : slotHero != null) return true;
		}
		if (heroSide) {
			PlayerAlly ally = PlayerAlly.findAlly();
			//coop33 (W5): isCommitted adds the ally's animated attack
			//swing (attackInFlight) to its order fields
			return ally == null || !ally.isAlive() || ally.isCommitted();
		} else {
			Hero hero = Dungeon.hero;
			//coop33 (W10): a consumed activation still running
			//(heroAbilityInFlight) counts as in flight
			//coop33 run 4 (F2): and an attack swing still resolving
			//(curAction can be nulled mid-swing by X / an interrupt,
			//but the swing's time is real until onAttackComplete: the
			//mirror of the ally's attackInFlight in isCommitted)
			//coop36 (W1): and a released activation whose charged time the
			//world is still metering out (heroAbilityMetering)
			return hero == null || !hero.isAlive() || hero.curAction != null
					|| heroAbilityInFlight || heroAbilityMetering || hero.coopSwingInFlight();
		}
	}

	//called on the actor thread from Hero.act()'s input point.
	//With a slotted order AND the partner committed: set the
	//order up exactly as a tap would (a cell order via
	//Hero.handle, which the caller then steps in the same act()
	//call; a wait order spends its time here via Hero.rest,
	//exactly like the wait button) and answer FED. Otherwise
	//PARK: with no order there is nothing to start, and with the
	//partner uncommitted the order stays in its slot until they
	//queue (their input wakes us and we re-evaluate). The slot
	//is only consumed once the gate passes, so a parked
	//character never loses its queued action. O(1): a slot
	//peek/take and at most one vanilla input call, no I/O, no
	//sleeps.
	public static int heroInputPoint(Hero hero) {
		if (!active || hero == null) return INPUT_PARK;
		//coop33 (W10) backstop: reaching the input point again means
		//any earlier activation is over (Hero.next normally cleared
		//the flag already), so it can never outlive one park
		heroAbilityInFlight = false;
		//coop36 (W1): a composed target outlives no park either
		heroPresetCell = -1;
		pendingHeroAbility = null;
		synchronized (queueLock) {
			if (slotHero == null) {
				//nothing queued for player 1: park. If player 2
				//has an order slotted it waits too: it can only
				//start while player 1 is committed (the metronome
				//rule), and player 1's own next input is what
				//commits him and wakes us. Host taps are accepted
				//in every hero state during a session (coop31:
				//CellSelector.select and GameScene's selector
				//enabling consult inputOpenInAnyHeroState), so
				//that input can always arrive, even when the
				//thread parks on the ally with Hero.ready false.
				return INPUT_PARK;
			}
		}
		//coop34 (W3): a floor change the hero can activate right now
		//(he stands inside the tapped transition) is fed without the
		//partner's commitment: activating stairs spends no time (vanilla
		//actTransition switches the scene and charges nothing), so the
		//metronome has nothing to meter, and the party moves together
		//either way. Before coop34 this order sat in the slot until
		//player 2 queued anything, so player 2's tap was what visibly
		//took the party downstairs: "only P2 can use stairs".
		boolean floorChangeBypass = false;
		if (!partnerCommitted(true)) {
			Order peek;
			synchronized (queueLock) {
				peek = slotHero;
			}
			if (peek == null || !"CELL".equals(peek.kind) || !transitionReadyAt(hero, peek.cell)) {
				return INPUT_PARK;
			}
			floorChangeBypass = true;
		}
		Order o = takeSlot(true);
		if (o == null) return INPUT_PARK;
		if (floorChangeBypass) {
			hero.handle(o.cell);
			if (!(hero.curAction instanceof HeroAction.LvlTransition)) {
				//the tap resolved to something else (vanilla makes a tap
				//on a transition cell a plain Move when enemies are in
				//view and it isn't the hero's own cell): that does cost
				//time, so it waits for the partner like any order
				hero.curAction = null;
				synchronized (queueLock) {
					if (slotHero == null) slotHero = o;
					recomputeSlotTicksLocked();
				}
				return INPUT_PARK;
			}
			priceInFlight(true, hero, o);
			return INPUT_FED;
		}
		if ("WAIT".equals(o.kind)) {
			//coop33 run 4 (F5): priced through the one shared path, as
			//allyInputPoint does for player 2's wait; priced before
			//rest() so the start clock precedes the wait's own spend
			priceInFlight(true, hero, o);
			hero.rest(false);
			return INPUT_FED;
		}
		if ("ABILITY".equals(o.kind)) {
			//coop33 (W10): consumed like a tap, but the activation
			//itself is UI code: park here (the caller's ready()),
			//and Hero.act's heroParked() posts it to the render
			//thread, where it runs against the parked hero exactly
			//as a vanilla click does
			heroAbilityInFlight = true;
			pendingHeroAbility = o.ability;
			//coop36 (W1): priced as it starts, like every other order
			//(readout only: a throw at its castDelay, see orderPrice)
			priceInFlight(true, hero, o);
			return INPUT_PARK;
		}
		hero.handle(o.cell);
		//coop33 (W5a): priced once, as it starts executing
		priceInFlight(true, hero, o);
		if (hero.curAction == null) {
			//the order started no action (a target that
			//vanished, an unreachable cell): consumed anyway,
			//like a fizzled tap in vanilla
			noteFedFizzle(true);
		}
		return INPUT_FED;
	}

	//called on the actor thread from PlayerAlly.act()'s input
	//point: the heroInputPoint pattern for player 2's character,
	//feeding the order into the ally's order fields exactly as a
	//tap would (handleCell/queueWait); the caller then executes
	//one step of it.
	public static int allyInputPoint(PlayerAlly ally) {
		if (!active || ally == null) return INPUT_PARK;
		synchronized (queueLock) {
			if (slotAlly == null) {
				//nothing queued for player 2: park (the mirror of
				//heroInputPoint's no-slot case)
				return INPUT_PARK;
			}
		}
		if (!partnerCommitted(false)) {
			//coop34 (W3): the mirror of heroInputPoint's zero-time floor
			//change: player 2 standing inside the tapped transition
			//activates it without waiting for player 1
			Order peek;
			synchronized (queueLock) {
				peek = slotAlly;
			}
			if (peek == null || !"CELL".equals(peek.kind) || !transitionReadyAt(ally, peek.cell)) {
				return INPUT_PARK;
			}
			Order o = takeSlot(false);
			if (o == null) return INPUT_PARK;
			if (ally.handleCell(o.cell) && ally.interactKind() == PlayerAlly.INTERACT_TRANSITION) {
				priceInFlight(false, ally, o);
				return INPUT_FED;
			}
			//resolved to a time-costing order (a plain move): it waits
			//for player 1 like any other order
			ally.clearOrders();
			synchronized (queueLock) {
				if (slotAlly == null) slotAlly = o;
				recomputeSlotTicksLocked();
			}
			return INPUT_PARK;
		}
		Order o = takeSlot(false);
		if (o == null) return INPUT_PARK;
		if ("WAIT".equals(o.kind)) {
			ally.queueWait();
			priceInFlight(false, ally, o);
			return INPUT_FED;
		}
		if ("ITEM".equals(o.kind)) {
			//coop35: consumed like a tap (gate passed), executed like
			//the hero's W10 activation: the ally parks here with its
			//item action in flight (isCommitted stays true), and the
			//action runs on the render thread against the parked ally,
			//with player 2's sheet as the user. Its own time charge
			//(the sheet's spend/spendAndNext) lands on the ally's clock
			//and its release (next) ends the park: vanilla's shape.
			ally.beginItemAction();
			priceInFlight(false, ally, o);
			final Order item = o;
			postToRender(() -> runAllyItemAction(ally, item));
			return INPUT_PARK;
		}
		//a fizzled order parks, like the hero's fizzled tap
		if (ally.handleCell(o.cell)) {
			//coop33 (W5a): priced once, as it starts executing
			priceInFlight(false, ally, o);
			return INPUT_FED;
		}
		noteFedFizzle(false);
		return INPUT_PARK;
	}

	//coop31: a fed order that ended on its first step without
	//moving (vanilla: an unreachable target, a path the engine
	//rejects, a blocked first step). The order is consumed exactly
	//as a fizzled tap is in local play, so that player now has
	//nothing queued and, by the metronome rule, the world waits
	//for them. Before coop31 that wait was silent, and a fizzle
	//looked exactly like a freeze. Say it, on both screens (GLog
	//output is forwarded to the guest), naming whose input the
	//world is now waiting on. Actor thread only.
	public static void noteFedFizzle(boolean heroSide) {
		if (!active) return;
		GLog.w((heroSide ? "Player 1" : "Player 2")
				+ "'s order couldn't start. Waiting for "
				+ (heroSide ? "Player 1" : "Player 2") + " to queue again.");
	}

	//***
	// coop34 (W2): the players may path onto and over visible traps
	//***

	//Vanilla marks visible traps (and wells, and chasms) AVOID and NOT
	//passable. The hero may step onto such a cell only from right beside
	//it (Hero.getCloser's adjacent branch) and never paths through one;
	//a mob never enters one at all (Mob.cellIsPathable). So a room
	//floored with visible traps could not be crossed by either player:
	//the hero's tap on the chest fizzled for want of a trap-free path
	//and player 2 could not even step onto the first trap. The owner's
	//rule (coop34): "I should be able to step on a trap if I want to."
	//In a session, for the two player characters ONLY: an AVOID cell
	//that is not a pit (chasm stays unwalkable by design) and not solid
	//may be entered, and pathing falls back to a route over such cells
	//when no route without them exists (a trap-free route is still
	//preferred). Stepping on a trap triggers it the normal way
	//(Level.occupyCell -> pressCell). Mobs keep vanilla avoidance.
	public static boolean playerTrapPathing(Char ch) {
		return active && (ch instanceof Hero || ch instanceof PlayerAlly);
	}

	public static boolean playerMayEnter(Char ch, int cell) {
		Level level = Dungeon.level;
		if (level == null || cell < 0 || cell >= level.length() || !playerTrapPathing(ch)) return false;
		return level.avoid[cell] && !level.pit[cell] && !level.solid[cell];
	}

	//a cell a player's route may cross. A well is AVOID too, but
	//stepping into one USES it (Level.pressCell -> WellWater.affectCell),
	//so a route never passes THROUGH a well: it may only end on one
	//(the player tapped the well itself). Traps are crossed freely.
	public static boolean playerMayPathOver(Char ch, int cell, int target) {
		if (!playerMayEnter(ch, cell)) return false;
		return cell == target || Dungeon.level.map[cell] != Terrain.WELL;
	}

	//base passability plus the AVOID cells a player's route to target
	//may cross (a fresh array; base is untouched)
	public static boolean[] withPlayerAvoidCells(Char ch, boolean[] base, int target) {
		boolean[] out = base.clone();
		for (int i = 0; i < out.length; i++) {
			if (!out[i] && playerMayPathOver(ch, i, target)) out[i] = true;
		}
		return out;
	}

	//***
	// coop34 (W5): downed / revive (owner feature, session option)
	//***

	//the HP a revived player gets back: exactly 1, flat (owner decision,
	//Nov 28 2026). One named constant for the owner to retune.
	public static final int COOP_REVIVE_HP = 1;

	//the host's choice on the co-op setup window (WndCoop), made BEFORE
	//hosting; remembered for the app's life, default off. Copied into
	//downedEnabled when a room is created.
	public static volatile boolean downedOptionChosen = false;

	//the session's setting, fixed for the session's life: the host's
	//choice at room creation, sent to the guest in the "start" message.
	//Off (and offline): behavior is exactly coop33.
	private static volatile boolean downedEnabled = false;

	public static boolean downedActive() {
		return active && downedEnabled;
	}

	//the hero is a downed body right now (any role; false offline unless
	//a downed save was loaded, which Hero.act then stands up)
	public static boolean heroDowned() {
		Hero hero = Dungeon.hero;
		return hero != null && hero.coopDowned();
	}

	//whether the run is still alive for the engine's "is the hero alive"
	//checks that decide whether the game goes on (actor loop, actor
	//thread start, save): alive, or downed
	public static boolean heroRunLives() {
		Hero hero = Dungeon.hero;
		return hero != null && (hero.isAlive() || hero.coopDowned());
	}

	//a player character currently lying downed (sprite pose, guards)
	public static boolean isDownedBody(Char ch) {
		if (ch instanceof Hero) return ((Hero) ch).coopDowned();
		if (ch instanceof PlayerAlly) return ((PlayerAlly) ch).isDowned();
		return false;
	}

	//player 2's downed body is on this cell (the hero's revive target)
	public static boolean downedAllyAt(int cell) {
		if (!active || cell < 0) return false;
		PlayerAlly ally = PlayerAlly.findAlly();
		return ally != null && ally.isDowned() && ally.pos == cell;
	}

	//the hero's downed body is on this cell (player 2's revive target)
	public static boolean downedHeroAt(int cell) {
		if (!active || cell < 0) return false;
		Hero hero = Dungeon.hero;
		return hero != null && hero.coopDowned() && hero.pos == cell;
	}

	//whether the local player's own character is downed (input is inert
	//for them, camera and menus excepted)
	private static boolean localDowned() {
		if (role == Role.GUEST) {
			PlayerAlly ally = PlayerAlly.findAlly();
			return ally != null && ally.isDowned();
		}
		return heroDowned();
	}

	//Hero.die, host actor thread: down the hero instead of killing him
	//when the option is on and player 2 is alive (a revive is possible).
	//Returns true when downed (the caller skips the whole death: no ankh,
	//no game over, no rankings entry; Dungeon.fail is guarded too).
	public static boolean tryDownHero(Hero hero, Object cause) {
		if (!downedActive() || role != Role.HOST || hero == null || hero.coopDowned()) return false;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null || !ally.isAlive() || ally.isDowned()) return false;
		hero.HP = 0;
		hero.coopSetDowned(true);
		hero.interrupt();
		heroAbilityInFlight = false;
		heroAbilityMetering = false; //coop36 (W1)
		pendingHeroAbility = null;
		synchronized (queueLock) {
			slotHero = null;
			flightPrice[0] = -1;
			recomputeSlotTicksLocked();
		}
		//per-player spill: the hero's own inventory (the backpack he carries)
		spillOwnItems(hero);
		if (hero.sprite != null) hero.sprite.coopShowDowned();
		GLog.n(playerName(false) + " is down! " + playerName(true)
				+ " can revive them: tap the body.");
		wakeDeltaThread();
		return true;
	}

	//PlayerAlly.die, host actor thread: the mirror for player 2, when
	//the option is on and the hero is alive
	public static boolean tryDownAlly(PlayerAlly ally, Object cause) {
		if (!downedActive() || role != Role.HOST || ally == null || ally.isDowned()) return false;
		Hero hero = Dungeon.hero;
		if (hero == null || !hero.isAlive() || hero.coopDowned()) return false;
		ally.enterDowned();
		synchronized (queueLock) {
			slotAlly = null;
			flightPrice[1] = -1;
			recomputeSlotTicksLocked();
		}
		//per-player spill (owner rule, Nov 28 2026): a downed player drops
		//THEIR OWN items only: player 2 spills his own sheet's backpack
		//(coop35 W1; see spillOwnItems)
		spillOwnItems(ally);
		if (ally.sprite != null) ally.sprite.coopShowDowned();
		GLog.n(playerName(true) + " is down! " + playerName(false)
				+ " can revive them: tap the body.");
		wakeDeltaThread();
		return true;
	}

	//PlayerAlly.die (a real death), host actor thread: if the hero lies
	//downed, no revive is possible any more, so his deferred death runs
	//now: the vanilla Hero.die (ankh, game over, run deletion) and the
	//rankings entry Dungeon.fail would have made when he went down
	public static void onAllyDied(Object cause) {
		if (!active || role != Role.HOST) return;
		Hero hero = Dungeon.hero;
		if (hero == null || !hero.coopDowned()) return;
		hero.coopSetDowned(false);
		GLog.n(playerName(true) + " fell too. No one is left to revive "
				+ playerName(false) + ".");
		hero.die(cause);
		if (!hero.isAlive()) {
			Dungeon.fail(cause);
		}
	}

	//the revive itself, host actor thread (from the hero's operate
	//completion or player 2's interaction): back on their feet at exactly
	//COOP_REVIVE_HP. Only ever with the option on and a living, standing
	//reviver: with the option off (or offline) nothing can resurrect a
	//player through here (a downed flag that can't be honored goes to
	//downedFlagUnhonorable instead, which is a real death)
	public static void revive(Char body, Char reviver) {
		if (body == null || reviver == null || !downedActive()) return;
		if (!reviver.isAlive() || isDownedBody(reviver) || !isDownedBody(body)) return;
		if (body instanceof Hero) {
			((Hero) body).coopSetDowned(false);
		} else if (body instanceof PlayerAlly) {
			((PlayerAlly) body).setDowned(false);
		} else {
			return;
		}
		body.HP = Math.min(body.HT, COOP_REVIVE_HP);
		//buffs that switch themselves off on a target that isn't alive
		//(Hunger and Regeneration diactivate() at HP 0) would never act
		//again: wake every diactivated buff (a passive buff just
		//diactivates itself once more on its next act, harmlessly)
		for (Buff b : body.buffs()) {
			if (b.cooldown() > 1_000_000f) b.timeToNow();
		}
		if (body.sprite != null) body.sprite.idle();
		GLog.p(playerName(body instanceof PlayerAlly) + " was revived by "
				+ playerName(reviver instanceof PlayerAlly) + "!");
		wakeDeltaThread();
	}

	//a downed flag found where it can't be honored (Hero.act /
	//PlayerAlly.act with the option off or offline: a downed save loaded
	//outside a downed-enabled session, or the session ending while a
	//player lies downed). No revive is possible, so the deferred death
	//runs, exactly as coop33 would have run it: the hero's vanilla die
	//(ankh, game over) plus the rankings entry; player 2's real death.
	//Never a resurrection (owner rule C1). Actor thread.
	public static void downedFlagUnhonorable(Char body) {
		if (body instanceof Hero) {
			Hero hero = (Hero) body;
			if (!hero.coopDowned()) return;
			hero.coopSetDowned(false);
			//the original cause is not saved; the rankings line falls back
			//to "killed by something" (Rankings.Record.desc)
			hero.die(CoopSession.class);
			if (!hero.isAlive()) {
				Dungeon.fail(CoopSession.class);
			}
		} else if (body instanceof PlayerAlly) {
			PlayerAlly ally = (PlayerAlly) body;
			if (!ally.isDowned()) return;
			ally.setDowned(false);
			ally.die(CoopSession.class);
		}
	}

	//the downing's item spill, keyed to the downed character's OWN
	//inventory (owner rule, Nov 28 2026): the hero spills the backpack he
	//carries; player 2 spills the backpack of his own sheet (coop35 W1).
	//The vanilla death-drop shape (Hero.reallyDie:
	//free passable cells around the body, shuffled) extended to drop
	//EVERYTHING top-level (bags with what they hold): one item per cell,
	//wrapping round when there are more items than cells. Equipped items
	//stay equipped. Host actor thread.
	private static void spillOwnItems(Char body) {
		//coop35 (W1): player 2 spills HIS OWN backpack (his sheet's);
		//equipped items stay equipped for both players (coop34 D4)
		Hero hero;
		if (body instanceof Hero) {
			hero = (Hero) body;
		} else if (body instanceof PlayerAlly) {
			hero = ((PlayerAlly) body).sheet();
			hero.pos = body.pos;
		} else {
			return;
		}
		final Hero owner = hero;
		if (body instanceof PlayerAlly) {
			withAllyQuickslot((CoopAllyHero) owner, () -> spillBackpack(owner, body.pos));
		} else {
			spillBackpack(owner, body.pos);
		}
	}

	private static void spillBackpack(Hero hero, int pos) {
		Level level = Dungeon.level;
		if (level == null || pos < 0) return;
		ArrayList<Item> items = new ArrayList<>(hero.belongings.backpack.items);
		if (items.isEmpty()) return;
		ArrayList<Integer> cells = new ArrayList<>();
		for (int ofs : PathFinder.NEIGHBOURS8) {
			int c = pos + ofs;
			if (c >= 0 && c < level.length() && level.passable[c] && !level.pit[c]
					&& level.heaps.get(c) == null) {
				cells.add(c);
			}
		}
		Collections.shuffle(cells);
		if (cells.isEmpty()) cells.add(pos);
		int i = 0;
		for (Item item : items) {
			//detachAll answers this only when it found the item; an item
			//that the backpack has meanwhile tucked into a bag already
			//spilled (Bag.grabItems after an earlier detach) is not dropped
			//a second time
			if (!hero.belongings.backpack.contains(item)) continue;
			Item detached = item.detachAll(hero.belongings.backpack);
			if (detached == null) continue;
			int cell = cells.get(i++ % cells.size());
			Heap heap = level.drop(detached, cell);
			if (heap != null && heap.sprite != null) heap.sprite.drop(pos);
		}
	}

	//re-applies the downed pose to freshly built sprites (each scene
	//build: a floor change, a snapshot on the guest); render thread
	private static void refreshDownedPoses() {
		Hero hero = Dungeon.hero;
		if (hero != null && hero.coopDowned() && hero.sprite != null) {
			hero.sprite.coopShowDowned();
		}
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally != null && ally.isDowned() && ally.sprite != null) {
			ally.sprite.coopShowDowned();
		}
	}

	//***
	// coop34 (W3): floor changes, instigated by either player
	//***

	//whether ch stands inside the transition that covers cell, on an
	//unlocked level: the state in which vanilla's actTransition
	//activates the stairs at once (zero time). Host actor thread.
	public static boolean transitionReadyAt(Char ch, int cell) {
		Level level = Dungeon.level;
		if (!active || ch == null || level == null || cell < 0 || cell >= level.length()) return false;
		if (level.locked) return false;
		LevelTransition t = level.getTransition(cell);
		return t != null && t.inside(ch.pos);
	}

	//PlayerAlly.act's step gate: player 2 may activate a floor change
	//without player 1's commitment (zero time, see heroInputPoint),
	//either an in-flight transition order that has arrived, or a
	//slotted one it can activate where it stands
	public static boolean allyFloorChangeReady(PlayerAlly ally) {
		if (!active || ally == null) return false;
		if (ally.hasOrders()) {
			return ally.interactKind() == PlayerAlly.INTERACT_TRANSITION
					&& transitionReadyAt(ally, ally.inFlightTargetCell());
		}
		Order peek;
		synchronized (queueLock) {
			peek = slotAlly;
		}
		return peek != null && "CELL".equals(peek.kind) && transitionReadyAt(ally, peek.cell);
	}

	//player 2 activates the floor change it is standing in, for the whole
	//party: the vanilla activation (Level.activateTransition) with the
	//hero as the traveller, exactly what the hero's own actTransition
	//calls, so the party-together rule is vanilla's: the hero arrives at
	//the new floor's entry and Mob.holdAllies/restoreAllies carries
	//player 2's character (a DirectableAlly, carried from anywhere on the
	//floor) to his side. Player 1's in-flight action and both slots end
	//here: the party is leaving. Host actor thread, from PlayerAlly.act.
	//Returns true when the scene switch was started.
	public static boolean allyActivateTransition(PlayerAlly ally, int cell) {
		Hero hero = Dungeon.hero;
		Level level = Dungeon.level;
		if (!isHost() || hero == null || level == null || !transitionReadyAt(ally, cell)) return false;
		if (ally.rooted) {
			//vanilla's rooted hero at the stairs: shake, nothing happens
			com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene.shake(1, 1f);
			return false;
		}
		LevelTransition t = level.getTransition(cell);
		hero.interrupt();
		synchronized (queueLock) {
			slotHero = null;
			slotAlly = null;
			flightPrice[0] = flightPrice[1] = -1;
			recomputeSlotTicksLocked();
		}
		boolean switching = level.activateTransition(hero, t);
		if (switching) {
			GLog.i(playerName(true) + " took the party "
					+ (InterlevelScene.mode == InterlevelScene.Mode.ASCEND ? "up" : "down")
					+ " the stairs.");
		}
		return switching;
	}

	//releases whichever character is parked, if any: next() is a
	//no-op for an actor that isn't the parked one, and for the
	//parked one it is the only exit from the park (the render
	//thread's update loop then wakes the actor thread, as with
	//ordinary input). Called whenever an input is routed: if a
	//character is parked, the input may be what it was waiting
	//for. A wake that lands mid-act is not lost, because the
	//render loop's wake is gated on the parked actor's current
	//being cleared, which next() arranges whenever it lands.
	private static void wakeParty() {
		//coop38 (W3b): if this wake resumes the world from a full pause,
		//queue the targeted item orders to act first. Armed BEFORE the
		//release below, while the actor thread is still parked
		armPhase();
		//coop33 (W10): never release the hero mid-activation (see
		//heroAbilityInFlight); the activation releases him itself
		if (Dungeon.hero != null && !heroAbilityInFlight) {
			Dungeon.hero.next();
		}
		PlayerAlly ally = PlayerAlly.findAlly();
		//coop35: never release player 2 mid item action (the action
		//releases him itself, see allyItemActionReleased)
		if (ally != null && !ally.itemInFlight()) {
			ally.next();
		}
	}

	//***
	// coop38 (W3b): phase priority for targeted item orders (owner's house
	// rule, Nov 28, 2026)
	//***

	//Whenever time resumes from a full pause (the world parked on a player
	//character, and this input leaves BOTH players committed), the players'
	//queued TARGETED item orders (the actionNeedsCell family: throw, zap,
	//shoot, targeted spells, chains, armband, targeting armor abilities)
	//resolve before anything else: phase 1, both players, in engine time
	//order between them. Then phase 2: everything else (moves, waits,
	//interacts, melee, every enemy/NPC action) in the engine's normal order.
	//
	//Mechanism: armPhase (in wakeParty, before the parked character is
	//released) lists the eligible characters, sorted by their time counters
	//with the engine's own tie-breaks. Actor.process asks phasePick before
	//its normal min-time pick, so each listed character takes its next turn
	//ahead of the others, through its NORMAL act and input point: the order
	//is consumed there (heroInputPoint ABILITY -> heroParked closure;
	//allyInputPoint ITEM -> runAllyItemAction), runs inside that character's
	//own step, is charged to that character's own clock from its own time
	//counter (Actor.now is that character's time while it acts, as in any
	//turn of its own), and W3's tracking re-resolves the target there. No
	//time cost moves and the gate is untouched: the metronome still meters
	//every charge, and the input points still check partnerCommitted.
	//
	//Not eligible (phase 2, unchanged): a character with an action in flight
	//(its targeted order stays behind its own action), non-targeted item
	//orders, fitted abilities and indicator actions, a downed character.
	//Enemies never queue, so they get no phase. An interrupt raised by a
	//phase-1 resolution zeroes slots by the vanilla rules; a listed order
	//whose slot changed is dropped at pick time (validated, never stale).
	//Host only; the list stays empty offline (armPhase returns at !active).
	private static final ArrayList<Char> phaseChars = new ArrayList<>();
	private static final ArrayList<Order> phaseOrders = new ArrayList<>();

	private static void clearPhaseLocked() {
		phaseChars.clear();
		phaseOrders.clear();
	}

	//a slotted order that may resolve in phase 1 for its character
	private static boolean phaseEligible(boolean heroSide, Char ch, Order o) {
		if (o == null || ch == null || !ch.isAlive() || isDownedBody(ch)) return false;
		if (heroSide) {
			Hero hero = (Hero) ch;
			//player 1's routed item action with a composed target cell
			//(submitHeroItemAction: tCell >= 0 only for actionNeedsCell; his
			//fitted abilities carry no item and stay phase 2)
			if (!"ABILITY".equals(o.kind) || o.priceItem == null || o.tCell < 0) return false;
			//nothing of his own still in flight (a walk, a swing, an activation)
			return hero.curAction == null && !heroAbilityInFlight && !hero.coopSwingInFlight();
		}
		PlayerAlly ally = (PlayerAlly) ch;
		if (!"ITEM".equals(o.kind) || INDICATOR_REF.equals(o.itemRef)
				|| o.tCell < 0 || o.tItem != null) return false;
		if (ally.hasOrders() || ally.itemInFlight() || ally.attackInFlight()) return false;
		//the guest's cell-composed intents are exactly the targeted family;
		//the only other tCell user is the mask/crown choice index
		Item it = resolveItemRef(ally.sheet(), o.itemRef);
		return it != null && !actionNeedsChoice(it, o.action);
	}

	//engine time order between the two players: the earlier time counter;
	//coop38 (W14): an exact tie between them is the same coin as
	//Actor.process's, for the same slot (only ever called with the hero and
	//player 2, from armPhase while the world is parked on one of them, so a
	//tie between them means both are due at Actor.now and the scheduler
	//has already flipped for that slot: the parked player keeps first place)
	private static boolean actsFirst(Char a, Char b) {
		if (a.cooldown() != b.cooldown()) return a.cooldown() < b.cooldown();
		return tieWinner(a, b, Actor.now()) == a;
	}

	//***
	// coop38 (W14): random tie-break between the two players (owner ruling,
	// Nov 28, 2026)
	//***

	//Actor.process's pick breaks time ties by actPriority, and the hero
	//(HERO_PRIO 0) always outranks player 2 (DirectableAlly's MOB_PRIO + 1),
	//so on an exact tie player 1 always went first and player 2 was always
	//the latest to hit (enemies aggro'd him). Now, when the scan winner is
	//one of the two players and the other is due at exactly the same time,
	//Actor.process flips this coin between them. Nothing else changes: an
	//actor due earlier, or one outranking both at that time, still wins;
	//ties between a player and any other actor are untouched. Neither
	//actPriority changes.

	//the other player character when `winner` is one of the two, on a
	//session host; null otherwise (offline, guest, any other actor). Actor
	//thread, inside Actor.process's lock
	public static Actor tiePartner(Actor winner) {
		if (!active || role != Role.HOST || winner == null) return null;
		Hero hero = Dungeon.hero;
		if (hero == null) return null;
		if (winner == hero) {
			return PlayerAlly.findAlly();
		}
		if (winner instanceof PlayerAlly) {
			return hero;
		}
		return null;
	}

	//host-only 50/50. A private java.util.Random, deliberately NOT
	//com.watabou.utils.Random: Actor.process runs on the registered gameplay
	//thread, where that class draws from the seeded gameplay stream, and a
	//draw there would shift every later gameplay roll. The guest never runs
	//the scheduler, so the result needs no sync (its effect arrives in the
	//host's deltas like any other turn)
	private static final java.util.Random TIE_COIN = new java.util.Random();

	//the last flip: the tied time and the player it chose. Actor.process
	//re-scans after every park/wake, and a fresh flip on each re-scan would
	//move the park from one player to the other while the world waits for
	//input (vanilla's re-scan always lands on the same actor). So a tie is
	//flipped once per slot: the same pair tied at the same time reuses the
	//choice. Actor times only grow, so a stale entry never matches a later
	//slot on this floor; it is cleared on every queue reset (session start
	//and end). After a floor change (times re-based) a stale entry can match
	//one tie at most once, reusing an earlier fair flip: still 50/50
	private static float tieTime = Float.NaN;
	private static Actor tieChoice = null;

	//a or b, 50/50, sticky for this tied time (NaN never matches)
	public static Actor tieWinner(Actor a, Actor b, float time) {
		synchronized (TIE_COIN) {
			if (tieTime == time && (tieChoice == a || tieChoice == b)) {
				return tieChoice;
			}
			tieTime = time;
			tieChoice = TIE_COIN.nextBoolean() ? a : b;
			return tieChoice;
		}
	}

	private static void clearTie() {
		synchronized (TIE_COIN) {
			tieTime = Float.NaN;
			tieChoice = null;
		}
	}

	//wakeParty, before the release: arm phase 1 if this wake is a resume
	//from a full pause. Render / net reader thread; the actor thread is
	//asleep on the parked character, so its fields are stable
	private static void armPhase() {
		if (!active || role != Role.HOST) return;
		Hero hero = Dungeon.hero;
		PlayerAlly ally = PlayerAlly.findAlly();
		if (hero == null || ally == null) return;
		//a full pause: the world is parked on one of the two players...
		Actor parked = Actor.coopParkedActor();
		if (parked != hero && parked != ally) return;
		//...for the metronome, not mid-activation or mid-swing (those parks
		//are released by the action itself, never by input)
		if (heroAbilityInFlight || ally.itemInFlight()
				|| hero.coopSwingInFlight() || ally.attackInFlight()) return;
		//...and this input leaves both players committed: time resumes
		if (!partnerCommitted(true) || !partnerCommitted(false)) return;
		Order ho, ao;
		synchronized (queueLock) {
			ho = slotHero;
			ao = slotAlly;
		}
		boolean hOk = phaseEligible(true, hero, ho);
		boolean aOk = phaseEligible(false, ally, ao);
		synchronized (queueLock) {
			clearPhaseLocked();
			//re-read: an order replaced since the peek is not armed
			if (hOk && slotHero != ho) hOk = false;
			if (aOk && slotAlly != ao) aOk = false;
			if (hOk && aOk) {
				boolean heroFirst = actsFirst(hero, ally);
				phaseChars.add(heroFirst ? hero : ally);
				phaseOrders.add(heroFirst ? ho : ao);
				phaseChars.add(heroFirst ? ally : hero);
				phaseOrders.add(heroFirst ? ao : ho);
			} else if (hOk) {
				phaseChars.add(hero);
				phaseOrders.add(ho);
			} else if (aOk) {
				phaseChars.add(ally);
				phaseOrders.add(ao);
			}
		}
	}

	//Actor.process, actor thread, before its normal pick (outside the Actor
	//lock): the next phase-1 character, or null for the normal pick. Each
	//entry is used at most once, and only if its character still holds the
	//same targeted order in its slot with nothing of its own in flight
	//(an interrupt from an earlier phase-1 resolution, an X, or a new
	//order drops it here). Cheap when empty: one lock, one size check
	public static Actor phasePick() {
		if (!active || role != Role.HOST) return null;
		synchronized (queueLock) {
			while (!phaseChars.isEmpty()) {
				Char ch = phaseChars.remove(0);
				Order o = phaseOrders.remove(0);
				boolean heroSide = ch instanceof Hero;
				if ((heroSide ? slotHero : slotAlly) != o || !ch.isAlive() || isDownedBody(ch)) continue;
				if (heroSide) {
					Hero h = (Hero) ch;
					if (h.curAction != null || heroAbilityInFlight || h.coopSwingInFlight()) continue;
				} else {
					PlayerAlly a = (PlayerAlly) ch;
					if (a.hasOrders() || a.itemInFlight() || a.attackInFlight()) continue;
				}
				return ch;
			}
		}
		return null;
	}

	//***
	// Interrupts
	//***

	//called from the simulation's interrupt funnels (see Hero.damage,
	//Hero.checkVisibleMobs, Char.hit, PlayerAlly.interruptMove and
	//PlayerAlly.act's new-enemy branch) when an interrupt cancels
	//either character's action: damage, an attack attempt, a newly
	//seen enemy. Zeroes both characters' slots. The interrupted
	//character's own action is already cancelled by the game's
	//mechanics; the other character finishes its current action,
	//then finds an empty slot at its input point and holds or
	//parks by the party-idle rule. Host-side only in effect: the
	//guest's actors never act, so its funnels never fire, and the
	//readout change reaches it in the next delta's queue status.
	//Runs on the actor thread: keep it brief and synchronized.
	public static void noteInterrupt() {
		noteInterrupt(false);
	}

	//coop36 (W3): actionCut = the funnel's own interrupt just cancelled
	//the interrupted character's in-flight action (the hero's curAction,
	//player 2's move order). The queue box flashes green on both screens
	//when this interrupt cleared a slot or cut an action: an interrupt
	//that paused or cleared nothing (damage while both players were idle)
	//does not flash, and neither does a plain pause (a partner simply
	//running out of orders never comes through here).
	public static void noteInterrupt(boolean actionCut) {
		if (!active) return;
		boolean cleared;
		synchronized (queueLock) {
			cleared = slotHero != null || slotAlly != null;
			slotHero = null;
			slotAlly = null;
			hostHeroSlotTicks = 0;
			hostAllySlotTicks = 0;
		}
		if (cleared) {
			GLog.w("Interrupted: both queues cleared.");
		}
		if ((cleared || actionCut) && role == Role.HOST) {
			interruptSeq++;
			startQueueFlash();
			wakeDeltaThread();
		}
	}

	//***
	// coop36 (W3): the queue-interrupt flash
	//***

	//host: bumped per flashing interrupt, carried to the guest in the
	//delta ("qi"); the guest flashes when the value changes
	private static volatile int interruptSeq = 0;
	//host: the last value a delta carried
	private static int shadowInterruptSeq = 0;
	//guest: the last value applied (-1: none yet, so the first delta
	//after joining only records it and never flashes a stale interrupt)
	private static int guestInterruptSeq = -1;
	//local screen: when the current flash started (ms), 0 = none
	private static volatile long queueFlashStart = 0;
	//phase into green and back out over this long, total
	private static final float QUEUE_FLASH_SECONDS = 0.7f;

	private static void startQueueFlash() {
		queueFlashStart = System.currentTimeMillis();
	}

	//GameScene's queue box: 0 = no tint, up to 1 at the flash's peak.
	//A triangle: rises over the first half, falls over the second
	public static float queueFlashStrength() {
		long start = queueFlashStart;
		if (start == 0 || !active) return 0;
		float t = (System.currentTimeMillis() - start) / 1000f;
		if (t < 0 || t >= QUEUE_FLASH_SECONDS) {
			queueFlashStart = 0;
			return 0;
		}
		float half = QUEUE_FLASH_SECONDS / 2f;
		return 1f - Math.abs(t - half) / half;
	}

	//***
	// Tick accounting, for the queue readout (host only)
	//***

	//the in-flight action remainder for one character, computed
	//from the current simulation state: an estimate (see the flat
	//one-tick branch inline). The slotted order's cost is priced
	//separately (slotTicks) and added by totalTicks.
	//coop33 (W5a): the in-flight countdown. Each order is priced ONCE,
	//when it starts executing (feed at the input point, or a direct
	//replacement of an action in flight), by orderPrice: the one code
	//path that prices both characters, from the same cost basis the
	//engine charges (1/speed per step, attackDelay per swing, the
	//vanilla interaction charges). The readout is then price minus the
	//time the character has actually spent since (its own engine
	//clock: Actor.now() + cooldown()), clamped at 0. DISPLAY ONLY:
	//nothing here feeds partnerCommitted, which reads only the slots
	//and the engine's in-flight facts.
	//index 0 = hero, 1 = player 2's character; -1 = not priced
	private static final float[] flightPrice = {-1, -1};
	private static final float[] flightStart = {0, 0};

	private static float charClock(Char ch) {
		return Actor.now() + ch.cooldown();
	}

	private static void priceInFlight(boolean heroSide, Char ch, Order o) {
		if (role != Role.HOST || ch == null || o == null) return;
		float price = orderPrice(ch, ch.pos, o);
		synchronized (queueLock) {
			flightPrice[heroSide ? 0 : 1] = price;
			flightStart[heroSide ? 0 : 1] = charClock(ch);
		}
	}

	//the single pricing path for both characters, used for in-flight
	//orders (priced from the character's position) and for slotted
	//ones (priced from where its committed chain ends)
	private static float orderPrice(Char ch, int from, Order o) {
		//(coop33 W10: an activation is shown as a flat one-tick
		//estimate; its real cost is vanilla's, charged when it runs)
		if ("ABILITY".equals(o.kind) || "ITEM".equals(o.kind)) return itemOrderPrice(ch, o);
		if ("WAIT".equals(o.kind)) return Actor.TICK;
		return cellCost(ch, from, o.cell);
	}

	//coop36 (W1): a throw is priced at the thrower's own castDelay for
	//its composed target (the charge Item.cast makes); every other item
	//action / activation keeps the flat one-tick estimate. Readout only.
	//Off-thread safe: any race reading the pack falls back to the flat
	//estimate
	private static float itemOrderPrice(Char ch, Order o) {
		try {
			if (!Item.AC_THROW.equals(o.action) || o.tCell < 0) return Actor.TICK;
			Hero user;
			Item it;
			if ("ABILITY".equals(o.kind)) {
				user = realHero();
				it = o.priceItem;
			} else {
				if (!(ch instanceof PlayerAlly)) return Actor.TICK;
				user = ((PlayerAlly) ch).sheet();
				it = resolveItemRef(user, o.itemRef);
			}
			if (user == null || it == null) return Actor.TICK;
			float d = it.castDelay(user, o.tCell);
			return d > 0 ? d : Actor.TICK;
		} catch (RuntimeException e) {
			return Actor.TICK;
		}
	}

	private static float simTicks(boolean heroSide) {
		if (Dungeon.level == null) return 0;
		Char ch = heroSide ? Dungeon.hero : PlayerAlly.findAlly();
		int i = heroSide ? 0 : 1;
		if (ch == null || !ch.isAlive()) {
			synchronized (queueLock) { flightPrice[i] = -1; }
			return 0;
		}
		//coop36 (W1): a consumed item action / activation is in flight too
		//(readout only; the gate reads partnerCommitted)
		boolean committed = heroSide ? (((Hero) ch).curAction != null || heroAbilityInFlight)
				: ((PlayerAlly) ch).isCommitted();
		float price, start;
		synchronized (queueLock) {
			if (!committed) {
				flightPrice[i] = -1;
				return 0;
			}
			price = flightPrice[i];
			start = flightStart[i];
		}
		if (price >= 0) {
			return Math.max(0f, price - (charClock(ch) - start));
		}
		//an action the queue didn't start (none in a normal session):
		//fall back to the positional estimate
		return estimateSimTicks(heroSide);
	}

	private static float estimateSimTicks(boolean heroSide) {
		if (Dungeon.level == null) return 0;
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
		return total;
	}

	//host only: recompute both slot tick totals. Caller must hold
	//queueLock. The totals chain from wherever each character's
	//committed actions end, so a slot's cost is priced against
	//the position the character will actually start it from.
	private static void recomputeSlotTicksLocked() {
		if (role != Role.HOST) return;
		hostHeroSlotTicks = slotTicks(true);
		hostAllySlotTicks = slotTicks(false);
	}

	private static float slotTicks(boolean heroSide) {
		Order slot;
		synchronized (queueLock) {
			slot = heroSide ? slotHero : slotAlly;
		}
		if (slot == null || Dungeon.level == null) return 0;
		Char ch = heroSide ? Dungeon.hero : PlayerAlly.findAlly();
		if (ch == null || !ch.isAlive()) return 0;
		int from = chainEndCell(heroSide, ch);
		return orderPrice(ch, from, slot);
	}

	//where a character's already-committed chain ends BEFORE its slot:
	//its in-flight destination, else where it stands. Mirrors simTicks'
	//chaining, without the costs.
	//coop36 (W2): this used to continue to the slotted order's own
	//destination, and its only caller prices that same slot, so a slotted
	//order was priced from its own target: a walk read 0 (cell to itself)
	//and an attack read just its swing (1 tick, which only looked right
	//when the attacker already stood beside the enemy: the owner's repro).
	//With one slot per character there is nothing after the slot to
	//chain, so the slot is never part of its own starting point.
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
			PlayerAlly ally = (PlayerAlly) ch;
			int target = ally.inFlightTargetCell();
			if (target >= 0) from = target;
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
		int[] dist = bfsDistances(ch, fromCell, cell, false);
		int steps = stepsTo(dist, cell);
		//coop34 (W2): the players' pathing falls back to a route over
		//visible traps when there is no trap-free one; price the same way
		if (steps < 0 && playerTrapPathing(ch)) {
			dist = bfsDistances(ch, fromCell, cell, true);
			steps = stepsTo(dist, cell);
		}
		Char target = blockingCharAt(ch, cell);
		if (target != null && target != ch && target.alignment == Char.Alignment.ENEMY) {
			return walkCost(ch, fromCell, cell, steps) + attackTime(ch);
		}
		//coop33 (W5a): the vanilla interaction charges on top of the
		//walk, identical for both characters (W2 mirrors them):
		//chests open from beside (one step fewer) for
		//Key.TIME_TO_UNLOCK, locked doors likewise, a plain item costs
		//its pickup delay on arrival
		//coop34 (W5): a revive is the chest shape (from beside, plus the
		//chest's charge)
		if (cell != fromCell && (downedAllyAt(cell) || downedHeroAt(cell))) {
			int s = dist[cell] > 0 ? dist[cell] - 1 : steps;
			return walkCost(ch, fromCell, cell, s) + com.shatteredpixel.shatteredpixeldungeon.items.keys.Key.TIME_TO_UNLOCK;
		}
		Heap heap = Dungeon.level.heaps.get(cell);
		int map = Dungeon.level.map[cell];
		if (cell != fromCell && heap != null && heap.type != Heap.Type.HEAP && heap.type != Heap.Type.FOR_SALE) {
			int s = dist[cell] > 0 ? dist[cell] - 1 : steps;
			return walkCost(ch, fromCell, cell, s) + com.shatteredpixel.shatteredpixeldungeon.items.keys.Key.TIME_TO_UNLOCK;
		}
		if (cell != fromCell && (map == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.LOCKED_DOOR
				|| map == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.CRYSTAL_DOOR
				|| map == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.LOCKED_EXIT)) {
			return walkCost(ch, fromCell, cell, steps) + com.shatteredpixel.shatteredpixeldungeon.items.keys.Key.TIME_TO_UNLOCK;
		}
		if (heap != null && heap.type == Heap.Type.HEAP && !heap.isEmpty()) {
			return walkCost(ch, fromCell, cell, steps) + heap.peek().pickupDelay();
		}
		return walkCost(ch, fromCell, cell, steps);
	}

	//the walk part of a cell price. When the private search can't
	//reach the cell (for the hero: the route crosses floor it
	//hasn't explored, which its search grid excludes even when
	//the cell itself is in plain sight), the old price was 0 and
	//the readout showed a bare attack tick for a long walk.
	//Fall back to the straight-line distance: the readout is an
	//estimate there, but an honest one.
	private static float walkCost(Char ch, int fromCell, int cell, int steps) {
		if (steps >= 0) return steps * stepTime(ch);
		int width = Dungeon.level.width();
		int dx = Math.abs(cell % width - fromCell % width);
		int dy = Math.abs(cell / width - fromCell / width);
		return Math.max(dx, dy) * stepTime(ch);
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
	private static int[] bfsDistances(Char ch, int from, int targetCell, boolean overAvoid) {
		Level level = Dungeon.level;
		int len = level.length();
		int width = level.width();
		boolean[] passable = new boolean[len];
		for (int i = 0; i < len; i++) {
			passable[i] = (level.passable[i] || (overAvoid && playerMayPathOver(ch, i, targetCell)))
					&& (!(ch instanceof Hero) || level.visited[i] || level.mapped[i]);
		}
		for (Char other : Actor.chars()) {
			//coop33 (W3): the two players path through each other
			if (other != ch && !playersPassThrough(ch, other)) {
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
	//a tick each are "1.33".
	private static String fmt2(float v) {
		return String.format(Locale.US, "%.2f", v);
	}

	//***
	// Floor snapshots and delta streaming (host)
	//***

	//the whole current floor as one base64 string: everything the
	//guest needs to rebuild the floor as a display. Mirrors the
	//set Dungeon.saveGame assembles (seed/depth/branch/gold, the
	//hero via Hero.storeInBundle, the level via
	//Level.storeInBundle), serialized with Bundle.write — the
	//same format the save files use, read back with Bundle.read.
	//The run-scoped statics ride along too: the guest's
	//GameScene reads the journal (key display) and renders
	//scrolls/potions/rings with this run's identification
	//assignments, exactly as Dungeon.loadGame restores them.
	private static String snapshotFloor() {
		//coop35: Dungeon.hero is player 2's sheet during his item action
		if (allySwapActive()) return null;
		final int epochAtStart = swapEpoch;
		try {
			Bundle bundle = new Bundle();
			bundle.put("seed", Dungeon.seed);
			bundle.put("depth", Dungeon.depth);
			bundle.put("branch", Dungeon.branch);
			bundle.put("gold", Dungeon.gold);
			bundle.put("energy", Dungeon.energy);
			bundle.put("challenges", Dungeon.challenges);
			bundle.put("hero", Dungeon.hero);
			bundle.put("level", Dungeon.level);
			Statistics.storeInBundle(bundle);
			Notes.storeInBundle(bundle);
			Scroll.save(bundle);
			Potion.save(bundle);
			Ring.save(bundle);
			Actor.storeNextID(bundle);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			Bundle.write(bundle, out);
			if (allySwapActive() || swapEpoch != epochAtStart) return null;
			return Base64.getEncoder().encodeToString(out.toByteArray());
		} catch (Exception e) {
			//a snapshot is built off the actor thread and can race
			//the simulation's mutation; a failed one is skipped and
			//the caller retries (snapshots are idempotent)
			return null;
		}
	}

	private static void sendFloorSnapshot() {
		if (role != Role.HOST || Dungeon.hero == null || Dungeon.level == null) return;
		String data = snapshotFloor();
		if (data == null) return;
		//coop38 (W10): the interrupt counter rides the snapshot, so the
		//guest's baseline is known and its FIRST interrupt flashes too (the
		//"qi" delta is only sent on a change: a baseline learned from it
		//swallowed the first flash after every join)
		netSend("{\"type\":\"floor\",\"qi\":\"" + interruptSeq + "\",\"data\":\"" + data + "\"}");
		//the snapshot carries the full state, so the delta shadow
		//restarts from here
		resetShadowToCurrent();
	}

	//what the host last sent of one entity, for diffing
	private static class EntShadow {
		String cls;
		int pos, hp, ht;
		//mob AI state as an index (see stateIndex), -1 for non-mobs
		int state = -1;
		//the sprite's emote (see CharSprite.coopEmoCode), 0 none
		int emo = 0;
	}

	//a character's current emote code, read off the host's sprite
	private static int emoCode(Char ch) {
		CharSprite sprite = ch.sprite;
		return sprite == null ? 0 : sprite.coopEmoCode();
	}

	//a mob's AI state as a wire index, by identity against the
	//mob's own state instances: class names won't do, as special
	//mobs override the state classes. -1 when it matches none.
	private static int stateIndex(Mob mob) {
		if (mob.state == mob.SLEEPING) return 0;
		if (mob.state == mob.WANDERING) return 1;
		if (mob.state == mob.HUNTING) return 2;
		if (mob.state == mob.FLEEING) return 3;
		if (mob.state == mob.PASSIVE) return 4;
		return -1;
	}

	private static final Object deltaLock = new Object();
	private static final HashMap<Integer, EntShadow> shadowEnts = new HashMap<>();
	private static final HashMap<Integer, String> shadowHeaps = new HashMap<>();
	private static final HashMap<Integer, String> shadowBuffs = new HashMap<>();
	private static int[] shadowMap = null;
	private static String shadowHeroSig = null;
	//coop35 (W1): player 2's sheet signature last sent (allySheetSignature)
	private static String shadowAllySheet = null;
	//coop35 run 3: player 2's indicator action descriptor last sent
	//(allyActionDescriptor; "" = none)
	private static String shadowAllyAct = null;
	private static String shadowQHero = null;
	private static String shadowQAlly = null;
	private static int shadowDepth = -1;
	private static int shadowBranch = -1;
	//coop32: the rest of the floor's visible furniture. Plants by
	//cell (class name), traps by cell (class|visible|active), blobs
	//by class name (their non-zero cells), and whether player 2's
	//character has work in flight (the guest's busy spinner)
	private static final HashMap<Integer, String> shadowPlants = new HashMap<>();
	private static final HashMap<Integer, String> shadowTraps = new HashMap<>();
	private static final HashMap<String, String> shadowBlobs = new HashMap<>();
	private static int shadowAllyBusy = -1;
	//coop34 (W5): the downed flags as last sent, "hero,ally" (0/1)
	private static String shadowDown = null;
	//coop33 (W9): explored memory (Level.visited / mapped) as last
	//sent. Both only ever go false -> true within a floor, so the
	//delta carries newly explored cells only. Null = resend all.
	private static boolean[] shadowVisited = null;
	private static boolean[] shadowMapped = null;
	//coop33 (W9): the key summary heroStateSignature last computed,
	//reused by buildHeroState in the same pass
	private static String lastKeySummary = "";
	//coop33 (W9): set when player 2's sight added cells to the host's
	//explored memory; the host's fog is redrawn on the render thread
	private static volatile boolean hostFogDirty = false;

	private static volatile boolean deltaRunning = false;
	private static Thread deltaThread = null;
	private static final Object deltaWake = new Object();

	private static void startDeltaThread() {
		if (deltaThread != null) return;
		deltaRunning = true;
		deltaThread = new Thread(CoopSession::deltaLoop, "CoopDelta");
		deltaThread.setDaemon(true);
		deltaThread.start();
	}

	private static void stopDeltaThread() {
		deltaRunning = false;
		synchronized (deltaWake) {
			deltaWake.notifyAll();
		}
		deltaThread = null;
	}

	//asks the delta thread for an immediate pass (an order was
	//just consumed at an input point)
	private static void wakeDeltaThread() {
		synchronized (deltaWake) {
			deltaWake.notifyAll();
		}
	}

	private static void deltaLoop() {
		while (deltaRunning) {
			synchronized (deltaWake) {
				try {
					deltaWake.wait(150);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
			}
			if (!deltaRunning) return;
			try {
				deltaPass();
			} catch (Exception ignored) {
				//off-thread reads race the simulation; a failed pass
				//is skipped and the next one self-heals
			}
		}
	}

	//hero + every mob (player 2's character is one of the mobs),
	//defensively copied: the sim mutates level.mobs on the actor
	//thread while this runs elsewhere
	private static ArrayList<Char> currentChars() {
		ArrayList<Char> chars = new ArrayList<>();
		if (Dungeon.hero != null) chars.add(Dungeon.hero);
		if (Dungeon.level != null) {
			try {
				chars.addAll(Dungeon.level.mobs);
			} catch (Exception ignored) {
				//concurrent mutation mid-copy: work with what we
				//have; the next pass self-heals
			}
		}
		return chars;
	}

	//coop32: includes the host's seen flag. A heap only renders
	//once seen (ItemSprite reads Heap.seen), and the guest's own
	//view can't mark a heap seen through the engine (Level only
	//marks heaps seen for the hero's field of view), so a heap
	//player 1 discovers after the floor snapshot has to carry
	//that discovery across.
	private static String heapSignature(Heap h) {
		Item top = h.peek();
		return h.type.name() + "|" + (top == null ? "" : top.getClass().getName())
				+ "|" + (top == null ? 0 : top.quantity()) + "|" + (h.seen ? 1 : 0);
	}

	private static String trapSignature(Trap t) {
		return t.getClass().getName() + "|" + (t.visible ? 1 : 0) + "|" + (t.active ? 1 : 0);
	}

	//a blob's non-zero cells as "cell,amount,cell,amount,...", ""
	//when empty. Reads one cur reference (evolve swaps the arrays
	//on the actor thread; a torn read self-heals next pass).
	private static String blobSignature(Blob b) {
		int[] cur = b.cur;
		if (cur == null || b.volume <= 0) return "";
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < cur.length; i++) {
			if (cur[i] > 0) {
				if (sb.length() > 0) sb.append(',');
				sb.append(i).append(',').append(cur[i]);
			}
		}
		return sb.toString();
	}

	//coop34 (W5): "hero,ally" downed flags, 0/1
	private static String downSignature() {
		PlayerAlly ally = PlayerAlly.findAlly();
		return (heroDowned() ? "1" : "0") + "," + (ally != null && ally.isDowned() ? "1" : "0");
	}

	//whether player 2's character has an action in flight, the
	//ally's mirror of the host hero's !ready (BusyIndicator)
	private static int allyBusyFlag() {
		PlayerAlly ally = PlayerAlly.findAlly();
		return ally != null && ally.isAlive() && ally.hasOrders() ? 1 : 0;
	}

	//copies of the level's plant/trap/blob collections, taken off
	//the actor thread: a concurrent mutation mid-copy yields what
	//was copied, and the next pass self-heals
	private static HashMap<Integer, String> currentPlants() {
		HashMap<Integer, String> out = new HashMap<>();
		try {
			for (int pos : Dungeon.level.plants.keyArray()) {
				Plant p = Dungeon.level.plants.get(pos);
				if (p != null) out.put(pos, p.getClass().getName());
			}
		} catch (Exception ignored) {
		}
		return out;
	}

	private static HashMap<Integer, String> currentTraps() {
		HashMap<Integer, String> out = new HashMap<>();
		try {
			for (int pos : Dungeon.level.traps.keyArray()) {
				Trap t = Dungeon.level.traps.get(pos);
				if (t != null) out.put(pos, trapSignature(t));
			}
		} catch (Exception ignored) {
		}
		return out;
	}

	private static HashMap<String, String> currentBlobs() {
		HashMap<String, String> out = new HashMap<>();
		try {
			for (Blob b : new ArrayList<>(Dungeon.level.blobs.values())) {
				if (b != null) out.put(b.getClass().getName(), blobSignature(b));
			}
		} catch (Exception ignored) {
		}
		return out;
	}

	//a character's buff class names, sorted and joined: the buff
	//signature the delta stream diffs on
	private static String buffNamesJoined(Char ch) {
		ArrayList<String> names = new ArrayList<>();
		for (Buff b : ch.buffs()) {
			//coop33 (W11): full class names, so the guest can
			//instantiate a buff it doesn't have yet (HUD icons)
			names.add(b.getClass().getName());
		}
		Collections.sort(names);
		return String.join(",", names);
	}

	//the hero HUD state as one signature string; when it changes,
	//the delta carries the full state (see buildHeroState)
	private static String heroStateSignature() {
		Hero hero = Dungeon.hero;
		if (hero == null) return null;
		StringBuilder sb = new StringBuilder();
		sb.append(hero.HP).append('|').append(hero.HT).append('|')
				.append(hero.exp).append('|').append(hero.lvl).append('|')
				.append(Dungeon.gold);
		for (Item item : hero.belongings.backpack.items) {
			sb.append('|').append(item.getClass().getName())
					.append(',').append(item.quantity())
					.append(',').append(item.level());
		}
		//coop33 (W9/W11): the depth's key counts, the equipped slots
		//and the quickslot bindings ride in the same signature
		String keys = keySummary();
		if (keys == null) return null; //raced the journal; next pass
		lastKeySummary = keys;
		sb.append("|K").append(keys).append("|E").append(equippedSummary())
				.append("|Q").append(quickslotSummary());
		return sb.toString();
	}

	//coop33 (W9): this depth's key records as flat "class",qty pairs
	//(the HUD key counter only shows keys for the current depth on
	//branch 0, see KeyDisplay.updateKeys). Read off the actor thread:
	//a concurrent journal change returns null and the pass retries.
	private static String keySummary() {
		try {
			StringBuilder sb = new StringBuilder();
			String sep = "";
			for (Notes.KeyRecord rec : Notes.getRecords(Notes.KeyRecord.class)) {
				if (rec.depth() != Dungeon.depth) continue;
				sb.append(sep).append('"').append(rec.type().getName()).append("\",")
						.append(rec.quantity());
				sep = ",";
			}
			return sb.toString();
		} catch (Exception e) {
			return null;
		}
	}

	//coop33 (W11): the equipped slots as flat "class",level pairs in a
	//fixed order (weapon, armor, artifact, misc, ring, secondWep), ""
	//for an empty slot
	private static Item[] equippedItems(Hero hero) {
		return new Item[]{hero.belongings.weapon, hero.belongings.armor,
				hero.belongings.artifact, hero.belongings.misc,
				hero.belongings.ring, hero.belongings.secondWep};
	}

	private static String equippedSummary() {
		StringBuilder sb = new StringBuilder();
		String sep = "";
		for (Item item : equippedItems(Dungeon.hero)) {
			sb.append(sep).append('"').append(item == null ? "" : item.getClass().getName())
					.append("\",").append(item == null ? 0 : item.level());
			sep = ",";
		}
		return sb.toString();
	}

	//coop33 (W11): each quickslot as an index into the backpack's
	//top-level items, -2-k for equipped slot k (equippedItems order),
	//-1 for empty or a placeholder
	private static String quickslotSummary() {
		Hero hero = Dungeon.hero;
		Item[] eq = equippedItems(hero);
		ArrayList<Item> pack = new ArrayList<>(hero.belongings.backpack.items);
		StringBuilder sb = new StringBuilder();
		for (int s = 0; s < QuickSlot.SIZE; s++) {
			Item item = Dungeon.quickslot.getItem(s);
			int code = -1;
			if (item != null && !Dungeon.quickslot.isPlaceholder(s)) {
				int idx = pack.indexOf(item);
				if (idx >= 0) {
					code = idx;
				} else {
					for (int k = 0; k < eq.length; k++) {
						if (eq[k] == item) code = -2 - k;
					}
				}
			}
			if (s > 0) sb.append(',');
			sb.append(code);
		}
		return sb.toString();
	}

	//[hp, ht, exp, lvl, gold, [backpack classes], [quantities],
	//[levels]] — the guest rebuilds display items from the class
	//names; charges and other per-instance state are not carried
	private static String buildHeroState() {
		Hero hero = Dungeon.hero;
		StringBuilder sb = new StringBuilder();
		sb.append('[').append(hero.HP).append(',').append(hero.HT).append(',')
				.append(hero.exp).append(',').append(hero.lvl).append(',')
				.append(Dungeon.gold).append(",[");
		String sep = "";
		for (Item item : hero.belongings.backpack.items) {
			sb.append(sep).append('"').append(item.getClass().getName()).append('"');
			sep = ",";
		}
		sb.append("],[");
		sep = "";
		for (Item item : hero.belongings.backpack.items) {
			sb.append(sep).append(item.quantity());
			sep = ",";
		}
		sb.append("],[");
		sep = "";
		for (Item item : hero.belongings.backpack.items) {
			sb.append(sep).append(item.level());
			sep = ",";
		}
		//coop33: appended fields, read by the guest only when present
		//(an older guest ignores them): [8] keys, [9] equipped,
		//[10] quickslots — see keySummary / equippedSummary /
		//quickslotSummary
		sb.append("],[").append(lastKeySummary)
				.append("],[").append(equippedSummary())
				.append("],[").append(quickslotSummary());
		sb.append("]]");
		return sb.toString();
	}

	//rebuilds the delta shadow from the live state, so the next
	//pass only reports what changes from here
	private static void resetShadowToCurrent() {
		synchronized (deltaLock) {
			shadowEnts.clear();
			shadowHeaps.clear();
			shadowBuffs.clear();
			shadowPlants.clear();
			shadowTraps.clear();
			shadowBlobs.clear();
			shadowAllyBusy = -1;
			shadowDown = null;
			shadowVisited = null;
			shadowMapped = null;
			shadowMap = null;
			shadowHeroSig = null;
			shadowAllySheet = null;
			shadowAllyAct = null;
			shadowQHero = null;
			shadowQAlly = null;
			shadowDepth = -1;
			shadowBranch = -1;
			if (Dungeon.level == null || Dungeon.hero == null) return;
			shadowDepth = Dungeon.depth;
			shadowBranch = Dungeon.branch;
			shadowMap = Dungeon.level.map.clone();
			for (Char ch : currentChars()) {
				EntShadow s = new EntShadow();
				s.cls = ch.getClass().getName();
				s.pos = ch.pos;
				s.hp = ch.HP;
				s.ht = ch.HT;
				//the snapshot carries the AI state (the guest's
				//restored mobs have it), but not the sprite's
				//emote: leave emo at 0 so a live emote is sent
				s.state = ch instanceof Mob ? stateIndex((Mob) ch) : -1;
				shadowEnts.put(ch.id(), s);
				shadowBuffs.put(ch.id(), buffNamesJoined(ch));
			}
			for (int pos : Dungeon.level.heaps.keyArray()) {
				Heap h = Dungeon.level.heaps.get(pos);
				if (h != null) shadowHeaps.put(pos, heapSignature(h));
			}
			//the snapshot's level bundle holds plants, traps and
			//blobs exactly as they are now
			shadowPlants.putAll(currentPlants());
			shadowTraps.putAll(currentTraps());
			shadowBlobs.putAll(currentBlobs());
			shadowHeroSig = heroStateSignature();
			//coop35 (W1): the snapshot's ally bundle carries his sheet
			try {
				shadowAllySheet = allySheetSignature();
			} catch (Exception e) {
				shadowAllySheet = null;
			}
			//coop34 (W5): the snapshot's hero and ally bundles carry it
			shadowDown = downSignature();
			//coop33 (W9): the level bundle carries visited/mapped
			shadowVisited = Dungeon.level.visited.clone();
			shadowMapped = Dungeon.level.mapped.clone();
		}
	}

	//one delta pass: diff the live state against the shadow of
	//what was last sent, and send ONE message with only the
	//changed entries (nothing at all when nothing changed). All
	//reads are off the actor thread, the same pattern the queue
	//readout already uses; the shadow is the only state kept, and
	//it is guarded by deltaLock.
	private static void deltaPass() {
		if (!active || role != Role.HOST || !started) return;
		if (Dungeon.level == null || Dungeon.hero == null) return;
		//coop35: never read the world while Dungeon.hero is player 2's
		//sheet (an item action of his is running); see swapEpoch
		if (allySwapActive()) return;
		final int epochAtStart = swapEpoch;

		//a floor transition (or a map-size change, or too many
		//terrain changes for one message) means the guest's whole
		//display is stale: send a fresh snapshot instead of deltas
		//against the old floor
		boolean needSnapshot;
		String cells = null;
		synchronized (deltaLock) {
			needSnapshot = shadowMap == null
					|| shadowDepth != Dungeon.depth
					|| shadowBranch != Dungeon.branch
					|| shadowMap.length != Dungeon.level.map.length;
			if (!needSnapshot) {
				int diffs = 0;
				for (int i = 0; i < shadowMap.length; i++) {
					if (shadowMap[i] != Dungeon.level.map[i]) diffs++;
				}
				if (diffs > 512) {
					needSnapshot = true;
				} else if (diffs > 0) {
					StringBuilder sb = new StringBuilder();
					for (int i = 0; i < shadowMap.length; i++) {
						if (shadowMap[i] != Dungeon.level.map[i]) {
							if (sb.length() > 0) sb.append(',');
							sb.append(i).append(',').append(Dungeon.level.map[i]);
							shadowMap[i] = Dungeon.level.map[i];
						}
					}
					cells = sb.toString();
				}
			}
		}
		if (needSnapshot) {
			sendFloorSnapshot();
			return;
		}

		StringBuilder spawn = new StringBuilder();
		StringBuilder move = new StringBuilder();
		StringBuilder hp = new StringBuilder();
		StringBuilder state = new StringBuilder();
		StringBuilder die = new StringBuilder();
		StringBuilder heap = new StringBuilder();
		StringBuilder heapDel = new StringBuilder();
		StringBuilder buffs = new StringBuilder();
		StringBuilder emo = new StringBuilder();
		StringBuilder plants = new StringBuilder();
		StringBuilder traps = new StringBuilder();
		StringBuilder blobs = new StringBuilder();
		//coop33 (W9): newly visited / mapped cells
		StringBuilder visNew = new StringBuilder();
		StringBuilder mapNew = new StringBuilder();
		String busy = null;
		String down = null;
		String heroState = null;
		String allySheet = null;
		String allyAct = null;
		String qHero = fmt2(totalTicks(true));
		String qAlly = fmt2(totalTicks(false));
		boolean qChanged;
		synchronized (deltaLock) {
			HashMap<Integer, EntShadow> seen = new HashMap<>();
			for (Char ch : currentChars()) {
				int id = ch.id();
				EntShadow cur = new EntShadow();
				cur.cls = ch.getClass().getName();
				cur.pos = ch.pos;
				cur.hp = ch.HP;
				cur.ht = ch.HT;
				cur.state = ch instanceof Mob ? stateIndex((Mob) ch) : -1;
				cur.emo = emoCode(ch);
				seen.put(id, cur);
				EntShadow old = shadowEnts.get(id);
				if (cur.emo != (old == null ? 0 : old.emo)) {
					appendSep(emo);
					emo.append('[').append(id).append(',').append(cur.emo).append(']');
				}
				if (old == null) {
					appendSep(spawn);
					spawn.append('[').append(id).append(",\"").append(cur.cls)
							.append("\",").append(cur.pos).append(',')
							.append(cur.hp).append(',').append(cur.ht)
							.append(',').append(cur.state).append(']');
				} else {
					if (old.pos != cur.pos) {
						appendSep(move);
						move.append('[').append(id).append(',').append(cur.pos).append(']');
					}
					if (old.hp != cur.hp || old.ht != cur.ht) {
						appendSep(hp);
						hp.append('[').append(id).append(',').append(cur.hp)
								.append(',').append(cur.ht).append(']');
					}
					if (old.state != cur.state && cur.state >= 0) {
						appendSep(state);
						state.append('[').append(id).append(',').append(cur.state).append(']');
					}
				}
				String buffSig = buffNamesJoined(ch);
				if (!buffSig.equals(shadowBuffs.get(id))) {
					shadowBuffs.put(id, buffSig);
					appendSep(buffs);
					buffs.append('[').append(id).append(",[");
					String sep = "";
					if (!buffSig.isEmpty()) {
						for (String name : buffSig.split(",")) {
							buffs.append(sep).append('"').append(name).append('"');
							sep = ",";
						}
					}
					buffs.append("]]");
				}
			}
			for (Integer id : shadowEnts.keySet()) {
				if (!seen.containsKey(id)) {
					appendSep(die);
					die.append(id);
					shadowBuffs.remove(id);
				}
			}
			shadowEnts.clear();
			shadowEnts.putAll(seen);

			HashMap<Integer, String> seenHeaps = new HashMap<>();
			for (int pos : Dungeon.level.heaps.keyArray()) {
				Heap h = Dungeon.level.heaps.get(pos);
				if (h == null) continue;
				String sig = heapSignature(h);
				seenHeaps.put(pos, sig);
				if (!sig.equals(shadowHeaps.get(pos))) {
					Item top = h.peek();
					appendSep(heap);
					heap.append('[').append(pos).append(",\"").append(h.type.name())
							.append("\",\"")
							.append(top == null ? "" : top.getClass().getName())
							.append("\",").append(top == null ? 0 : top.quantity())
							.append(',').append(h.seen ? 1 : 0)
							.append(']');
				}
			}
			for (Integer pos : shadowHeaps.keySet()) {
				if (!seenHeaps.containsKey(pos)) {
					appendSep(heapDel);
					heapDel.append(pos);
				}
			}
			shadowHeaps.clear();
			shadowHeaps.putAll(seenHeaps);

			//plants: [cell,"class"] for a new/changed plant,
			//[cell,""] for one that is gone
			HashMap<Integer, String> curPlants = currentPlants();
			for (Integer pos : curPlants.keySet()) {
				if (!curPlants.get(pos).equals(shadowPlants.get(pos))) {
					appendSep(plants);
					plants.append('[').append(pos).append(",\"")
							.append(curPlants.get(pos)).append("\"]");
				}
			}
			for (Integer pos : shadowPlants.keySet()) {
				if (!curPlants.containsKey(pos)) {
					appendSep(plants);
					plants.append('[').append(pos).append(",\"\"]");
				}
			}
			shadowPlants.clear();
			shadowPlants.putAll(curPlants);

			//traps: [cell,"class",visible,active], or [cell,""]
			HashMap<Integer, String> curTraps = currentTraps();
			for (Integer pos : curTraps.keySet()) {
				String sig = curTraps.get(pos);
				if (!sig.equals(shadowTraps.get(pos))) {
					String[] parts = sig.split("\\|");
					appendSep(traps);
					traps.append('[').append(pos).append(",\"").append(parts[0])
							.append("\",").append(parts[1]).append(',').append(parts[2]).append(']');
				}
			}
			for (Integer pos : shadowTraps.keySet()) {
				if (!curTraps.containsKey(pos)) {
					appendSep(traps);
					traps.append('[').append(pos).append(",\"\"]");
				}
			}
			shadowTraps.clear();
			shadowTraps.putAll(curTraps);

			//blobs: ["class",[cell,amount,...]], an empty list when
			//the blob is gone or spent
			HashMap<String, String> curBlobs = currentBlobs();
			for (String cls : curBlobs.keySet()) {
				String sig = curBlobs.get(cls);
				String old = shadowBlobs.get(cls);
				if (!sig.equals(old == null ? "" : old)) {
					appendSep(blobs);
					blobs.append("[\"").append(cls).append("\",[").append(sig).append("]]");
				}
			}
			for (String cls : shadowBlobs.keySet()) {
				if (!curBlobs.containsKey(cls) && !shadowBlobs.get(cls).isEmpty()) {
					appendSep(blobs);
					blobs.append("[\"").append(cls).append("\",[]]");
				}
			}
			shadowBlobs.clear();
			shadowBlobs.putAll(curBlobs);

			int allyBusy = allyBusyFlag();
			if (allyBusy != shadowAllyBusy) {
				shadowAllyBusy = allyBusy;
				busy = Integer.toString(allyBusy);
			}

			//coop34 (W5): downed flags
			String downSig = downSignature();
			if (!downSig.equals(shadowDown)) {
				shadowDown = downSig;
				down = downSig;
			}

			//coop33 (W9): explored memory is shared. The host's
			//Dungeon.observe only explores from the hero, so first
			//fold in what player 2's character currently sees (its
			//fieldOfView, refreshed at the top of PlayerAlly.act),
			//then send every cell newly visited/mapped since the
			//last pass. Both arrays only go false -> true; the
			//cross-thread boolean writes are benign (same pattern as
			//the other off-thread reads here).
			Level lvl = Dungeon.level;
			int len = lvl.length();
			PlayerAlly visAlly = null;
			try {
				visAlly = PlayerAlly.findAlly();
			} catch (Exception ignored) {
				//concurrent mob-set mutation: next pass
			}
			boolean[] allyFov = visAlly == null ? null : visAlly.fieldOfView;
			if (allyFov != null && allyFov.length == len && visAlly.isAlive()) {
				boolean merged = false;
				for (int i = 0; i < len; i++) {
					if (allyFov[i] && !lvl.visited[i]) {
						lvl.visited[i] = true;
						merged = true;
					}
				}
				if (merged) hostFogDirty = true;
			}
			if (shadowVisited == null || shadowVisited.length != len) shadowVisited = new boolean[len];
			if (shadowMapped == null || shadowMapped.length != len) shadowMapped = new boolean[len];
			for (int i = 0; i < len; i++) {
				if (lvl.visited[i] && !shadowVisited[i]) {
					shadowVisited[i] = true;
					appendSep(visNew);
					visNew.append(i);
				}
				if (lvl.mapped[i] && !shadowMapped[i]) {
					shadowMapped[i] = true;
					appendSep(mapNew);
					mapNew.append(i);
				}
			}

			String sig = heroStateSignature();
			if (sig != null && !sig.equals(shadowHeroSig)) {
				shadowHeroSig = sig;
				heroState = buildHeroState();
			}
			//coop35 (W1): player 2's own inventory/level, as his whole
			//sheet, whenever its signature changes
			String asig = allySheetSignature();
			if (!asig.equals(shadowAllySheet)) {
				allySheet = buildAllySheet();
				if (allySheet != null) shadowAllySheet = asig;
			}
			//coop35 run 3: player 2's ActionIndicator action, on change
			String aact = allyActionDescriptor();
			if (!aact.equals(shadowAllyAct)) {
				shadowAllyAct = aact;
				allyAct = aact;
			}
			qChanged = !qHero.equals(shadowQHero) || !qAlly.equals(shadowQAlly);
			if (qChanged) {
				shadowQHero = qHero;
				shadowQAlly = qAlly;
			}
		}
		//coop36 (W3): the interrupt flash counter, on change
		final int qi = interruptSeq;
		final boolean qiChanged = qi != shadowInterruptSeq;
		if (qiChanged) shadowInterruptSeq = qi;

		ArrayList<String> logs = new ArrayList<>();
		synchronized (logQueue) {
			while (!logQueue.isEmpty() && logs.size() < 50) {
				logs.add(logQueue.poll());
			}
		}

		ArrayList<String> sounds = new ArrayList<>();
		synchronized (soundQueue) {
			while (!soundQueue.isEmpty() && sounds.size() < 12) {
				sounds.add(soundQueue.poll());
			}
		}

		ArrayList<int[]> attacks = new ArrayList<>();
		synchronized (atkQueue) {
			while (!atkQueue.isEmpty() && attacks.size() < 20) {
				attacks.add(atkQueue.poll());
			}
		}

		ArrayList<int[]> spriteStates = new ArrayList<>();
		synchronized (stateQueue) {
			while (!stateQueue.isEmpty() && spriteStates.size() < 48) {
				spriteStates.add(stateQueue.poll());
			}
		}

		ArrayList<String> texts = new ArrayList<>();
		synchronized (textQueue) {
			while (!textQueue.isEmpty() && texts.size() < 24) {
				texts.add(textQueue.poll());
			}
		}

		//coop37 (W2): attributed pickup fly-tos
		ArrayList<String> picks = new ArrayList<>();
		synchronized (pickQueue) {
			while (!pickQueue.isEmpty() && picks.size() < 12) {
				picks.add(pickQueue.poll());
			}
		}

		//coop38 (W12): trap one-shot visuals
		ArrayList<String> tfx = new ArrayList<>();
		synchronized (trapFxQueue) {
			while (!trapFxQueue.isEmpty() && tfx.size() < 24) {
				tfx.add(trapFxQueue.poll());
			}
		}

		//coop33 (W9): redraw the host's fog for cells player 2 explored
		if (hostFogDirty) {
			hostFogDirty = false;
			Game.runOnRenderThread(new Callback() {
				@Override
				public void call() {
					if (ShatteredPixelDungeon.scene() instanceof GameScene) {
						GameScene.updateFog();
					}
				}
			});
		}

		if (spawn.length() == 0 && move.length() == 0 && hp.length() == 0
				&& state.length() == 0
				&& die.length() == 0 && heap.length() == 0 && heapDel.length() == 0
				&& cells == null && heroState == null && allySheet == null && allyAct == null && buffs.length() == 0
				&& logs.isEmpty() && sounds.isEmpty() && attacks.isEmpty() && !qChanged && !qiChanged
				&& emo.length() == 0 && plants.length() == 0 && traps.length() == 0
				&& blobs.length() == 0 && busy == null && down == null
				&& visNew.length() == 0 && mapNew.length() == 0
				&& spriteStates.isEmpty() && texts.isEmpty() && picks.isEmpty() && tfx.isEmpty()) {
			return;
		}
		StringBuilder msg = new StringBuilder("{\"type\":\"delta\"");
		if (spawn.length() > 0) msg.append(",\"spawn\":[").append(spawn).append(']');
		if (move.length() > 0) msg.append(",\"move\":[").append(move).append(']');
		if (hp.length() > 0) msg.append(",\"hp\":[").append(hp).append(']');
		if (state.length() > 0) msg.append(",\"state\":[").append(state).append(']');
		if (die.length() > 0) msg.append(",\"die\":[").append(die).append(']');
		if (heap.length() > 0) msg.append(",\"heap\":[").append(heap).append(']');
		if (heapDel.length() > 0) msg.append(",\"heapDel\":[").append(heapDel).append(']');
		if (cells != null) msg.append(",\"cells\":[").append(cells).append(']');
		if (heroState != null) msg.append(",\"heroState\":").append(heroState);
		if (allySheet != null) msg.append(",\"allySheet\":\"").append(allySheet).append('"');
		if (allyAct != null) msg.append(",\"allyAct\":\"").append(allyAct).append('"');
		if (buffs.length() > 0) msg.append(",\"buffs\":[").append(buffs).append(']');
		if (emo.length() > 0) msg.append(",\"emo\":[").append(emo).append(']');
		if (plants.length() > 0) msg.append(",\"plants\":[").append(plants).append(']');
		if (traps.length() > 0) msg.append(",\"traps\":[").append(traps).append(']');
		if (blobs.length() > 0) msg.append(",\"blobs\":[").append(blobs).append(']');
		if (busy != null) msg.append(",\"busy\":[").append(busy).append(']');
		if (down != null) msg.append(",\"down\":[").append(down).append(']');
		if (visNew.length() > 0 || mapNew.length() > 0) {
			msg.append(",\"vis\":[[").append(visNew).append("],[").append(mapNew).append("]]");
		}
		if (!spriteStates.isEmpty()) {
			msg.append(",\"sst\":[");
			String sep = "";
			for (int[] st : spriteStates) {
				msg.append(sep).append('[').append(st[0]).append(',')
						.append(st[1]).append(',').append(st[2]).append(']');
				sep = ",";
			}
			msg.append(']');
		}
		if (!texts.isEmpty()) {
			msg.append(",\"txt\":[");
			String sep = "";
			for (String t : texts) {
				msg.append(sep).append(t);
				sep = ",";
			}
			msg.append(']');
		}
		if (!tfx.isEmpty()) {
			msg.append(",\"tfx\":[");
			String sep = "";
			for (String t : tfx) {
				msg.append(sep).append(t);
				sep = ",";
			}
			msg.append(']');
		}
		if (!picks.isEmpty()) {
			msg.append(",\"pick\":[");
			String sep = "";
			for (String p : picks) {
				msg.append(sep).append(p);
				sep = ",";
			}
			msg.append(']');
		}
		if (!logs.isEmpty()) {
			msg.append(",\"log\":[");
			String sep = "";
			for (String logLine : logs) {
				msg.append(sep).append('"').append(escJson(logLine)).append('"');
				sep = ",";
			}
			msg.append(']');
		}
		if (qChanged) {
			msg.append(",\"q\":[\"").append(qHero).append("\",\"").append(qAlly).append("\"]");
		}
		if (qiChanged) {
			msg.append(",\"qi\":[").append(qi).append(']');
		}
		if (!sounds.isEmpty()) {
			msg.append(",\"sound\":[");
			String sep = "";
			for (String sound : sounds) {
				msg.append(sep).append('"').append(escJson(sound)).append('"');
				sep = ",";
			}
			msg.append(']');
		}
		if (!attacks.isEmpty()) {
			msg.append(",\"atk\":[");
			String sep = "";
			for (int[] atk : attacks) {
				msg.append(sep).append('[').append(atk[0]).append(',')
						.append(atk[1]).append(',').append(atk[2]).append(']');
				sep = ",";
			}
			msg.append(']');
		}
		msg.append('}');
		//coop35: the pass overlapped a player 2 item action (Dungeon.hero
		//may have been his sheet for some reads): discard it and resync
		//the guest from a fresh snapshot next pass
		if (allySwapActive() || swapEpoch != epochAtStart) {
			synchronized (deltaLock) {
				shadowMap = null;
			}
			//coop37 (W2): player 2's pickups are queued INSIDE his swap
			//(asAlly), exactly when this discard fires; a floor snapshot
			//carries no effects, so keep them for the next pass
			if (!picks.isEmpty()) {
				synchronized (pickQueue) {
					for (int i = picks.size() - 1; i >= 0; i--) pickQueue.addFirst(picks.get(i));
				}
			}
			//coop38 (W12): same for trap visuals (a trap his step pressed)
			if (!tfx.isEmpty()) {
				synchronized (trapFxQueue) {
					for (int i = tfx.size() - 1; i >= 0; i--) trapFxQueue.addFirst(tfx.get(i));
				}
			}
			return;
		}
		netSend(msg.toString());
	}

	private static void appendSep(StringBuilder sb) {
		if (sb.length() > 0) sb.append(',');
	}

	//***
	// Log forwarding (host)
	//***

	//GLog keeps no pollable history: it dispatches each line
	//through GLog.update (with its ** / ++ / -- / @@ prefix already
	//baked in). The host listens while a guest run is live and
	//queues the lines here; the delta thread drains the queue into
	//delta messages. The listener itself does no I/O: GLog writes
	//happen on the actor and render threads.
	private static final ArrayDeque<String> logQueue = new ArrayDeque<>();

	private static final Signal.Listener<String> logListener = new Signal.Listener<String>() {
		@Override
		public boolean onSignal(String text) {
			//coop34 (W4): lines marked host-local (feedback about player
			//1's own input, see localLog) stay on the host's screen
			if (text != null && !text.equals(GLog.NEW_LINE) && localLogDepth.get() == 0) {
				synchronized (logQueue) {
					logQueue.add(text);
					while (logQueue.size() > 200) logQueue.poll();
				}
			}
			//coop34 (W4): never consume the line. Signal.dispatch stops at
			//the first listener answering true; this listener used to
			//answer true, which would starve the host's own GameLog of
			//every line had it ever been ordered first
			return false;
		}
	};

	//coop34 (W4): the forwarding listener is attached once per guest run
	//(maybeStartGuestRun), but GameLog's constructor calls
	//GLog.update.replace(this), which REMOVES every other listener. So
	//on the host every GameScene rebuild after the first one (each floor
	//change, and the seamless scene reset a window resize triggers)
	//silently detached it, and from then on no log line reached the
	//guest: the "attributed lines reach only P1's screen" report. Called
	//by GameScene.create right after it builds its GameLog. Signal.add
	//ignores a listener that is already registered, so this can never
	//register it twice (no doubled lines).
	public static void onGameLogCreated() {
		if (active && role == Role.HOST && started) {
			attachLogListener();
		}
	}

	//coop34 (W4): depth counter (per thread: GLog dispatches on the
	//thread that writes the line) for lines that are feedback about the
	//local player's own input and stay on that player's screen. Only the
	//host has a forwarding listener; on the guest every line is local.
	private static final ThreadLocal<Integer> localLogDepth = new ThreadLocal<Integer>() {
		@Override
		protected Integer initialValue() {
			return 0;
		}
	};

	//writes a warning line that is NOT forwarded to the partner (input
	//feedback for the local player only)
	public static void localWarning(String text) {
		localLogDepth.set(localLogDepth.get() + 1);
		try {
			GLog.w(text);
		} finally {
			localLogDepth.set(localLogDepth.get() - 1);
		}
	}

	private static void attachLogListener() {
		GLog.update.add(logListener);
	}

	//***
	// Sound forwarding (host)
	//***

	//the guest runs no simulation, so none of the game's sounds
	//ever play on its side. The host observes every sound it
	//plays (Sample's play hook) while a guest run is live and the
	//delta thread piggybacks the sound ids to the guest, which
	//plays them locally. Throttled per id so a burst of identical
	//effects (a swarm's footsteps) doesn't flood the stream; the
	//queue is bounded and drops rather than grows.
	private static final ArrayDeque<String> soundQueue = new ArrayDeque<>();
	private static final HashMap<String, Long> lastSoundAt = new HashMap<>();

	private static void onSamplePlay(Object id) {
		if (!active || role != Role.HOST || !started) return;
		if (!(ShatteredPixelDungeon.scene() instanceof GameScene)) return;
		String name = String.valueOf(id);
		long now = System.currentTimeMillis();
		synchronized (soundQueue) {
			Long last = lastSoundAt.get(name);
			if (last != null && now - last < 150) return;
			lastSoundAt.put(name, now);
			if (soundQueue.size() < 32) {
				soundQueue.add(name);
			}
		}
	}

	//***
	// Attack animation forwarding (host)
	//***

	//an attack is a moment, not a state: the state stream can't
	//carry it (a swing that misses changes no position or HP), so
	//the host captures the animation where the engine plays it,
	//at CharSprite.attack/zap, and forwards it as an event. The
	//guest replays the same call on the attacker's puppet
	//sprite. Entries are {attacker actor id, target cell, kind}
	//with kind 0 = attack, 1 = zap.
	private static final ArrayDeque<int[]> atkQueue = new ArrayDeque<>();

	public static void noteSpriteAttack(Char attacker, int cell, boolean zap) {
		if (!active || role != Role.HOST || !started) return;
		if (attacker == null) return;
		synchronized (atkQueue) {
			if (atkQueue.size() < 32) {
				atkQueue.add(new int[]{attacker.id(), cell, zap ? 1 : 0});
			}
		}
	}

	//the operate animation (picking up, unlocking, interacting):
	//same event class as an attack, kind 2 in the same queue
	public static void noteSpriteOperate(Char ch, int cell) {
		if (!active || role != Role.HOST || !started) return;
		if (ch == null) return;
		synchronized (atkQueue) {
			if (atkQueue.size() < 32) {
				atkQueue.add(new int[]{ch.id(), cell, 2});
			}
		}
	}

	//coop32: buff-driven sprite visuals (CharSprite.add/remove of a
	//State: burning, frozen, paralysed, invisible, ...). The guest's
	//buffs are data only, so the switch itself is forwarded. Entries
	//are {actor id, State ordinal, 1 add / 0 remove}. Bounded, drops
	//rather than grows; a floor snapshot re-derives every state from
	//the restored buffs anyway.
	private static final ArrayDeque<int[]> stateQueue = new ArrayDeque<>();

	public static void noteSpriteState(Char ch, CharSprite.State st, boolean add) {
		if (!active || role != Role.HOST || !started) return;
		if (ch == null || st == null) return;
		synchronized (stateQueue) {
			if (stateQueue.size() < 96) {
				stateQueue.add(new int[]{ch.id(), st.ordinal(), add ? 1 : 0});
			}
		}
	}

	//coop32: floating sprite text (damage numbers, "dodged", status
	//words), already formatted. Entries are prebuilt JSON arrays
	//[id,color,"text",icon].
	private static final ArrayDeque<String> textQueue = new ArrayDeque<>();

	public static void noteSpriteStatus(Char ch, int color, String text, int icon) {
		if (!active || role != Role.HOST || !started) return;
		if (ch == null || text == null) return;
		String entry = "[" + ch.id() + "," + color + ",\"" + escJson(text) + "\"," + icon + "]";
		synchronized (textQueue) {
			if (textQueue.size() < 48) {
				textQueue.add(entry);
			}
		}
	}

	//***
	// coop37 (W2): pickup fly-to attribution
	//***

	//host -> guest pickup effects: prebuilt JSON arrays
	//[p2 (1 = player 2 picked), journal (1 = keys/pages, to the journal
	//button), cell, item image, glow color (-1 none), glow period ms]
	private static final ArrayDeque<String> pickQueue = new ArrayDeque<>();

	//GameScene.pickUp / pickUpJournal in a session. Before coop37 every
	//pickup flew into the LOCAL bag (Toolbar.pickup knows no picker), so
	//on the host player 2's pickups flew into player 1's bag. The picker
	//is the Hero whose doPickUp ran: player 2's sheet (CoopAllyHero) for
	//his pickups (PlayerAlly.tryPickUp runs doPickUp(sheet) inside
	//asAlly), player 1 otherwise; a caller without a picker falls back to
	//allyActing(). The local player's own pickup keeps vanilla's fly-to-
	//bag; the partner's flies to the partner's sprite, and is skipped
	//when that sprite isn't shown on this screen.
	//The guest never runs this: its actor thread parks in puppetMode, so
	//no doPickUp ever runs there and it showed NO pickup effect at all;
	//its effects replay from the host's "pick" delta (applyPickups).
	//Runs on the actor thread (as vanilla's pickup effect does).
	public static void pickupFx(Item item, int pos, Hero picker, boolean journal) {
		if (!active || item == null || role != Role.HOST) return;
		boolean p2 = picker != null ? picker instanceof CoopAllyHero : allyActing();
		int image = item.image();
		com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSprite.Glowing glow = item.glowing();
		if (started) {
			String entry = "[" + (p2 ? 1 : 0) + "," + (journal ? 1 : 0) + "," + pos + "," + image + ","
					+ (glow == null ? -1 : glow.color) + "," + (glow == null ? 0 : Math.round(glow.period * 1000f)) + "]";
			synchronized (pickQueue) {
				if (pickQueue.size() < 24) pickQueue.add(entry);
			}
		}
		if (!p2) {
			GameScene.coopPickUpFx(item, image, glow, pos, null, journal);
			return;
		}
		PlayerAlly ally = PlayerAlly.findAlly();
		if (ally == null || ally.sprite == null || ally.sprite.parent == null || !ally.sprite.visible) return;
		GameScene.coopPickUpFx(item, image, glow, pos, ally.sprite, journal);
	}

	//guest, render thread (delta): the host's pickups, attributed. The
	//guest is player 2: his own pickups fly to his bag / journal button
	//(vanilla's look), player 1's to player 1's sprite when it is shown
	//***
	// coop38 (W12): trap one-shot visuals on the guest
	//***

	//A trap's activate() makes its one-shot visuals inline (CellEmitter
	//bursts, splashes, a screen flash or shake), on the HOST's screen only:
	//they are in no stream. Gases and fire cross as blobs, summoned mobs as
	//spawns, damage as hp, sounds as sounds; these did not. The host now
	//queues one event per triggered trap (Trap.trigger -> trapFx: kind +
	//cell), and the guest replays that trap's vanilla visual at the cell,
	//gated on its own sight (player 2's), as vanilla gates on heroFOV.
	//Display only: nothing on the guest simulates.
	//Audit (the traps with a one-shot visual of their own, by kind index):
	private static final String[] TRAP_FX = {
			"AlarmTrap", "GuardianTrap",                          //0,1 scream
			"BurningTrap", "BlazingTrap",                         //2,3 flame bursts
			"ChillingTrap", "FrostTrap",                          //4,5 ice splash
			"CursingTrap", "WeakeningTrap",                       //6,7 shadow
			"DisarmingTrap", "TeleportationTrap", "GatewayTrap",  //8-10 light
			"WarpingTrap", "DistortionTrap",                      //11,12 light
			"FlashingTrap",                                       //13 screen flash
			"FlockTrap",                                          //14 wool
			"OozeTrap",                                           //15 ooze splash
			"GeyserTrap",                                         //16 geyser
			"GrimTrap",                                           //17 shadow
			"PitfallTrap",                                        //18 pit particles
			"RockfallTrap", "GnollRockfallTrap",                  //19,20 rocks + shake
			"ExplosiveTrap"                                       //21 blast + smoke
	};
	//Not here, already visible on the guest through a stream: the gas
	//traps (Toxic, Confusion, Corrosion, Paralytic via blobs), Shocking and
	//Storm (Electricity blob), Summoning (spawns), Gripping (bleeding/hp).
	//Not replayed (needs the host's target, which the trap code picks
	//inside activate): DisintegrationTrap's death ray and GrimTrap's bolt
	//to its victim (the victim's damage still shows), and the dart traps'
	//dart sprite (Worn/Poison/Tengu dart traps).
	private static final ArrayDeque<String> trapFxQueue = new ArrayDeque<>();

	//host, actor thread: Trap.trigger, right after activate()
	public static void trapFx(Object trap, int pos) {
		if (!active || role != Role.HOST || !started || trap == null) return;
		String n = trap.getClass().getSimpleName();
		int kind = -1;
		for (int i = 0; i < TRAP_FX.length; i++) {
			if (TRAP_FX[i].equals(n)) {
				kind = i;
				break;
			}
		}
		if (kind < 0) return;
		synchronized (trapFxQueue) {
			if (trapFxQueue.size() < 24) trapFxQueue.add("[" + kind + "," + pos + "]");
		}
		wakeDeltaThread();
	}

	//guest, render thread
	private static void applyTrapFx(String body) {
		if (!(ShatteredPixelDungeon.scene() instanceof GameScene) || Dungeon.level == null) return;
		for (String entry : splitTopLevel(body)) {
			ArrayList<String> f = splitTopLevel(stripBrackets(entry));
			if (f.size() < 2) continue;
			int kind = leafInt(f.get(0), -1);
			int cell = leafInt(f.get(1), -1);
			if (kind < 0 || kind >= TRAP_FX.length || cell < 0 || cell >= Dungeon.level.length()) continue;
			try {
				replayTrapFx(kind, cell);
			} catch (RuntimeException e) {
				//cosmetic only: never let a visual break the delta
			}
		}
	}

	//the non-solid cells within r (Chebyshev) of cell, the trap's area as
	//its activate() draws it (a 3x3 or radius-2 burst)
	private static ArrayList<Integer> trapArea(int cell, int r) {
		ArrayList<Integer> out = new ArrayList<>();
		Level level = Dungeon.level;
		int w = level.width();
		int cx = cell % w, cy = cell / w;
		for (int dy = -r; dy <= r; dy++) {
			for (int dx = -r; dx <= r; dx++) {
				int x = cx + dx, y = cy + dy;
				if (x < 0 || y < 0 || x >= w || y >= level.height()) continue;
				int c = x + y * w;
				if (!level.solid[c]) out.add(c);
			}
		}
		return out;
	}

	private static boolean guestSees(int cell) {
		boolean[] fov = Dungeon.level.heroFOV;
		return fov != null && cell >= 0 && cell < fov.length && fov[cell];
	}

	private static void replayTrapFx(int kind, int cell) {
		if (!guestSees(cell)) return;
		switch (kind) {
			case 0: case 1:
				com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.center(cell).start(
						com.shatteredpixel.shatteredpixeldungeon.effects.Speck.factory(
								com.shatteredpixel.shatteredpixeldungeon.effects.Speck.SCREAM), 0.3f, 3);
				break;
			case 2: case 3:
				for (int c : trapArea(cell, kind == 3 ? 2 : 1)) {
					if (guestSees(c)) com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(c).burst(
							com.shatteredpixel.shatteredpixeldungeon.effects.particles.FlameParticle.FACTORY, 5);
				}
				break;
			case 4: case 5:
				com.shatteredpixel.shatteredpixeldungeon.effects.Splash.at(cell, 0xFFB2D6FF, 5);
				break;
			case 6: case 7:
				com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(cell).burst(
						com.shatteredpixel.shatteredpixeldungeon.effects.particles.ShadowParticle.UP, 5);
				break;
			case 8: case 9: case 10: case 11: case 12:
				com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(cell).burst(
						com.shatteredpixel.shatteredpixeldungeon.effects.Speck.factory(
								com.shatteredpixel.shatteredpixeldungeon.effects.Speck.LIGHT), 4);
				break;
			case 13:
				GameScene.flash(0x80FFFFFF);
				break;
			case 14:
				for (int c : trapArea(cell, 1)) {
					if (guestSees(c)) com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(c).burst(
							com.shatteredpixel.shatteredpixeldungeon.effects.Speck.factory(
									com.shatteredpixel.shatteredpixeldungeon.effects.Speck.WOOL), 4);
				}
				break;
			case 15:
				for (int c : trapArea(cell, 1)) {
					if (guestSees(c)) com.shatteredpixel.shatteredpixeldungeon.effects.Splash.at(c, 0x000000, 5);
				}
				break;
			case 16:
				com.shatteredpixel.shatteredpixeldungeon.effects.Splash.at(
						com.shatteredpixel.shatteredpixeldungeon.tiles.DungeonTilemap.tileCenterToWorld(cell),
						-com.watabou.utils.PointF.PI / 2, com.watabou.utils.PointF.PI / 2, 0x5bc1e3, 100, 0.01f);
				break;
			case 17:
				com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(cell).burst(
						com.shatteredpixel.shatteredpixeldungeon.effects.particles.ShadowParticle.UP, 10);
				break;
			case 18:
				for (int c : trapArea(cell, 1)) {
					if (guestSees(c)) com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.floor(c).burst(
							com.shatteredpixel.shatteredpixeldungeon.effects.particles.PitfallParticle.FACTORY4, 8);
				}
				break;
			case 19: case 20: {
				int w = Dungeon.level.width();
				for (int c : trapArea(cell, 1)) {
					if (guestSees(c) && c - w >= 0) com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(c - w).start(
							com.shatteredpixel.shatteredpixeldungeon.effects.Speck.factory(
									com.shatteredpixel.shatteredpixeldungeon.effects.Speck.ROCK), 0.07f, 10);
				}
				com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene.shake(3, 0.7f);
				break;
			}
			case 21:
				com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.center(cell).burst(
						com.shatteredpixel.shatteredpixeldungeon.effects.particles.BlastParticle.FACTORY, 30);
				for (int c : trapArea(cell, 1)) {
					if (guestSees(c)) com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(c).burst(
							com.shatteredpixel.shatteredpixeldungeon.effects.particles.SmokeParticle.FACTORY, 4);
				}
				break;
			default:
				break;
		}
	}

	private static void applyPickups(String body) {
		for (String entry : splitTopLevel(body)) {
			ArrayList<String> f = splitTopLevel(stripBrackets(entry));
			if (f.size() < 6) continue;
			boolean p2 = leafInt(f.get(0), 0) == 1;
			boolean journal = leafInt(f.get(1), 0) == 1;
			int pos = leafInt(f.get(2), -1);
			int image = leafInt(f.get(3), -1);
			int color = leafInt(f.get(4), -1);
			int periodMs = leafInt(f.get(5), 0);
			if (Dungeon.level == null || pos < 0 || pos >= Dungeon.level.length() || image < 0) continue;
			com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSprite.Glowing glow = color < 0 ? null
					: new com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSprite.Glowing(color, periodMs > 0 ? periodMs / 1000f : 1f);
			if (p2) {
				GameScene.coopPickUpFx(null, image, glow, pos, null, journal);
			} else {
				Hero p1 = Dungeon.hero;
				if (p1 == null || p1.sprite == null || p1.sprite.parent == null || !p1.sprite.visible) continue;
				GameScene.coopPickUpFx(null, image, glow, pos, p1.sprite, journal);
			}
		}
	}

	//coop32: whether player 2's character has work in flight, from
	//the host's deltas. Drives the guest's BusyIndicator (the guest's
	//Dungeon.hero is a puppet whose ready flag never moves).
	private static volatile boolean guestAllyBusy = false;

	public static boolean guestBusy() {
		return guestAllyBusy;
	}

	private static void detachLogListener() {
		GLog.update.remove(logListener);
	}

	private static void resetSyncState() {
		//coop38 (W5): per-session class-pick state, both roles
		allyClassReceived = false;
		guestPickedClass = null;
		guestClassWnd = null;
		synchronized (deltaLock) {
			shadowEnts.clear();
			shadowHeaps.clear();
			shadowBuffs.clear();
			shadowPlants.clear();
			shadowTraps.clear();
			shadowBlobs.clear();
			shadowAllyBusy = -1;
			shadowDown = null;
			shadowVisited = null;
			shadowMapped = null;
			shadowMap = null;
			shadowHeroSig = null;
			shadowAllySheet = null;
			shadowQHero = null;
			shadowQAlly = null;
			shadowDepth = -1;
			shadowBranch = -1;
		}
		synchronized (puppetChars) {
			puppetChars.clear();
			puppetBuffs.clear();
		}
		synchronized (logQueue) {
			logQueue.clear();
		}
		synchronized (stateQueue) {
			stateQueue.clear();
		}
		synchronized (textQueue) {
			textQueue.clear();
		}
		synchronized (trapFxQueue) { //coop38 (W12)
			trapFxQueue.clear();
		}
		synchronized (pickQueue) { //coop37 (W2)
			pickQueue.clear();
		}
		guestAllyBusy = false;
		guestHeroTicks = 0;
		guestAllyTicks = 0;
		guestInterruptSeq = -1; //coop36 (W3)
		queueFlashStart = 0;
		guestIntentSent = false;
		guestFloorRequested = false;
	}

	//***
	// Puppet display (guest)
	//***

	//the guest's display characters by host actor id: the hero,
	//player 2's character, and every mob. Snapshot-restored mobs
	//carry the host's ids in their bundles, so they key the same
	//way; delta-spawned mobs are registered here under the id from
	//the spawn entry (they are never added to the guest's Actor
	//system — puppetMode gates it off, and Actor ids are private
	//with no setter). Accessed on the render thread (floor/delta
	//application); the map synchronizes its own access.
	private static final HashMap<Integer, Char> puppetChars = new HashMap<>();
	//buff names per character id, stored from deltas; not rendered
	//in v1 (the data path exists, the icons don't)
	private static final HashMap<Integer, ArrayList<String>> puppetBuffs = new HashMap<>();

	//the queue readout numbers from the host's deltas, and whether
	//an intent is outstanding (drives the guest's clear button)
	private static volatile float guestHeroTicks = 0;
	private static volatile float guestAllyTicks = 0;
	private static volatile boolean guestIntentSent = false;
	private static boolean guestFloorRequested = false;
	//whether the camera has been attached to this scene's ally
	//sprite on the guest (see PlayerAlly.bindControl)
	private static boolean guestControlBound = false;

	private static Char findPuppet(int id) {
		if (id < 0) return null;
		synchronized (puppetChars) {
			return puppetChars.get(id);
		}
	}

	//guest only, render thread: rebuild the whole display from a
	//host floor snapshot. The restore mirrors Dungeon.loadGame /
	//loadLevel: Actor.clear, the actor id counter from the bundle,
	//the hero and level straight out of their bundles (Bundle.get
	//runs restoreFromBundle), PathFinder sized as switchLevel
	//sizes it, Actor.init to register the restored actors (they
	//never act: puppetMode gates Actor.process). The scene is
	//always rebuilt fresh via switchScene — scene recreation on a
	//floor change is what InterlevelScene does anyway, and it
	//makes a mid-game resync land cleanly too.
	private static void applyFloor(String data) {
		if (role != Role.GUEST) return;
		Bundle bundle;
		try {
			bundle = Bundle.read(new ByteArrayInputStream(
					Base64.getDecoder().decode(data)));
		} catch (Exception e) {
			return;
		}
		if (bundle == null) return;
		Actor.clear();
		Actor.restoreNextID(bundle);
		//mirror Dungeon.loadGame's run-state setup: without it
		//the journal's record list stays null and GameScene's
		//key display crashes on entry, and unidentified
		//scrolls/potions/rings render with the wrong labels
		Dungeon.quickslot.reset();
		QuickSlotButton.reset();
		Toolbar.swappedQuickslots = false;
		Dungeon.seed = bundle.getLong("seed");
		Dungeon.depth = bundle.getInt("depth");
		Dungeon.branch = bundle.getInt("branch");
		Dungeon.gold = bundle.getInt("gold");
		Dungeon.energy = bundle.getInt("energy");
		Dungeon.challenges = bundle.getInt("challenges");
		Scroll.restore(bundle);
		Potion.restore(bundle);
		Ring.restore(bundle);
		Notes.restoreFromBundle(bundle);
		Statistics.restoreFromBundle(bundle);
		//also null until Dungeon.init/loadGame on a normal run,
		//and GameScene.create reads droppedItems on entry. The
		//guest wants both empty: the host's level bundle already
		//holds the floor's final state
		Dungeon.droppedItems = new SparseArray<>();
		Dungeon.chapters = new HashSet<>();
		Dungeon.hero = (Hero) bundle.get("hero");
		Dungeon.level = (Level) bundle.get("level");
		if (Dungeon.hero == null || Dungeon.level == null) return;
		PathFinder.setMapSize(Dungeon.level.width(), Dungeon.level.height());
		Actor.init();
		puppetMode = true;
		guestFloorRequested = false;
		guestIntentSent = false;
		guestControlBound = false;
		synchronized (puppetChars) {
			puppetChars.clear();
			puppetBuffs.clear();
			puppetChars.put(Dungeon.hero.id(), Dungeon.hero);
			for (Mob m : Dungeon.level.mobs) {
				puppetChars.put(m.id(), m);
			}
		}
		//fog and camera are set up by the GameScene hook, which
		//controls player 2's character on the guest
		//GameScene.create switches on InterlevelScene.mode, which
		//only the interlevel transition ever sets; entering
		//directly (as a snapshot load does) must leave it at NONE
		//for a plain entry with no fall/rise effects
		InterlevelScene.mode = InterlevelScene.Mode.NONE;
		//coop35 (W1): the snapshot's ally bundle restored player 2's own
		//sheet; the guest's inventory UI and quickslots are his
		guestSheetOverride = null;
		PlayerAlly snapAlly = PlayerAlly.findAlly();
		if (snapAlly != null) Dungeon.quickslot = snapAlly.sheet().quickslot;
		Game.switchScene(GameScene.class);
	}

	//guest only, render thread: apply one host delta to the puppet
	//display. Everything here is cosmetic by construction: the
	//host runs the only simulation, so a missed or stale entry is
	//overwritten by the next pass or the next floor snapshot.
	private static void applyDelta(String line) {
		if (role != Role.GUEST || !puppetMode) return;
		//coop33 (W11): a floor snapshot applied earlier in this frame's
		//batch has requested the new GameScene, but the OLD one is still
		//current until Game.step switches it. Applying now would add
		//sprites/heaps/blobs to the dying scene (lost on the switch) and
		//run fog against it; replay the delta next frame instead (order
		//is preserved: every later delta in the batch re-queues too)
		if (Game.switchingScene()) {
			postToRender(() -> applyDelta(line));
			return;
		}
		if (Dungeon.level == null || Dungeon.hero == null) {
			//a delta with no floor under it: ask for a snapshot
			if (!guestFloorRequested) {
				guestFloorRequested = true;
				netSend("{\"type\":\"needFloor\"}");
			}
			return;
		}
		PlayerAlly ally = PlayerAlly.findAlly();
		//if the scene hook ran before the ally's sprite existed,
		//attach the camera here, the first time it can be seen
		if (!guestControlBound && ally != null) {
			if (PlayerAlly.bindControl()) {
				guestControlBound = true;
			}
		}
		boolean allyMoved = false;
		boolean cellsChanged = false;
		String body;

		//terrain first: everything else in this batch (moves,
		//spawns, the fog refresh at the end) reads the map, and a
		//terrain change can redraw player 2's sight lines (a door
		//opening), so the rest of the batch should see it applied
		body = arrayBody(line, "cells");
		if (body != null) {
			ArrayList<String> f = splitTopLevel(body);
			for (int i = 0; i + 1 < f.size(); i += 2) {
				int cell = leafInt(f.get(i), -1);
				int terrain = leafInt(f.get(i + 1), -1);
				if (cell < 0 || cell >= Dungeon.level.map.length || terrain < 0) continue;
				int oldTerrain = Dungeon.level.map[cell];
				Dungeon.level.map[cell] = terrain;
				if (oldTerrain != terrain) {
					cellsChanged = true;
					//coop34 (W1): the host's Level.set refreshes the
					//cell's derived flags; this raw write never did, so
					//an opened door kept blocking player 2's sight
					//(losBlocking) and passability/secret/avoid stayed
					//at the old terrain until the next floor snapshot
					Dungeon.level.updateCellFlags(cell);
					//coop34 (W1): replay the host's transition visual
					replayTerrainTransition(cell, oldTerrain, terrain);
				}
				GameScene.updateMap(cell);
			}
		}

		body = arrayBody(line, "spawn");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 5) continue;
				int id = leafInt(f.get(0), -1);
				if (id < 0 || findPuppet(id) != null) continue;
				//mobs instantiate by class name via reflection, the
				//same pattern bundle restore uses
				Class<?> cls = Reflection.forName(leafStr(f.get(1)));
				if (cls == null || !Mob.class.isAssignableFrom(cls)) continue;
				Mob mob = (Mob) Reflection.newInstance(cls);
				if (mob == null) continue;
				mob.pos = leafInt(f.get(2), 0);
				mob.HP = leafInt(f.get(3), 1);
				mob.HT = leafInt(f.get(4), mob.HP);
				if (f.size() >= 6) {
					applyPuppetState(mob, leafInt(f.get(5), -1));
				}
				Dungeon.level.mobs.add(mob);
				synchronized (puppetChars) {
					puppetChars.put(id, mob);
				}
				if (ShatteredPixelDungeon.scene() instanceof GameScene) {
					GameScene.addSprite(mob);
				}
			}
		}

		body = arrayBody(line, "move");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 2) continue;
				Char ch = findPuppet(leafInt(f.get(0), -1));
				int to = leafInt(f.get(1), -1);
				if (ch == null || to < 0 || to == ch.pos) continue;
				int from = ch.pos;
				ch.pos = to;
				//the manual version of Char.moveSprite's tween
				if (ch.sprite != null) {
					if (ch.sprite.isVisible() && ch.sprite.parent != null
							&& (Dungeon.level.heroFOV[from] || Dungeon.level.heroFOV[to])) {
						ch.sprite.move(from, to);
					} else {
						ch.sprite.turnTo(from, to);
						ch.sprite.place(to);
					}
				}
				if (ch == ally) allyMoved = true;
			}
		}

		body = arrayBody(line, "hp");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 3) continue;
				Char ch = findPuppet(leafInt(f.get(0), -1));
				if (ch == null) continue;
				ch.HP = leafInt(f.get(1), ch.HP);
				ch.HT = leafInt(f.get(2), ch.HT);
			}
		}

		body = arrayBody(line, "state");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 2) continue;
				Char ch = findPuppet(leafInt(f.get(0), -1));
				if (!(ch instanceof Mob)) continue;
				//coop32: the AI state only drives the sleep emote
				//(MobSprite.update). The "!" / "?" emotes are NOT
				//derived from it any more: the host's own sprite
				//clears them in Mob.act, which a puppet never runs,
				//so the old showAlert-on-wake here could never be
				//undone. They are mirrored from the "emo" section.
				applyPuppetState((Mob) ch, leafInt(f.get(1), -1));
			}
		}

		//coop32: the host sprite's emote, exactly (1 "!", 2 "?",
		//3 investigate, 0 none — see CharSprite.coopEmoCode)
		body = arrayBody(line, "emo");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 2) continue;
				Char ch = findPuppet(leafInt(f.get(0), -1));
				if (ch == null || ch.sprite == null) continue;
				ch.sprite.coopApplyEmo(leafInt(f.get(1), 0));
			}
		}

		body = arrayBody(line, "die");
		if (body != null) {
			for (String el : splitTopLevel(body)) {
				int id = leafInt(el, -1);
				Char ch = findPuppet(id);
				if (ch == null) continue;
				if (ch == Dungeon.hero) {
					//the run is ending on the host; the guest's
					//session end flow takes it from here
					ch.HP = 0;
					continue;
				}
				if (ch instanceof Mob) {
					Dungeon.level.mobs.remove((Mob) ch);
				}
				synchronized (puppetChars) {
					puppetChars.remove(id);
					puppetBuffs.remove(id);
				}
				//the engine's own death visual; it erases the
				//sprite when the animation ends
				if (ch.sprite != null) {
					ch.sprite.die();
				}
			}
		}

		body = arrayBody(line, "heap");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 4) continue;
				int pos = leafInt(f.get(0), -1);
				if (pos < 0) continue;
				Heap heap = Dungeon.level.heaps.get(pos);
				boolean isNew = heap == null;
				if (isNew) {
					heap = new Heap();
					heap.pos = pos;
					Dungeon.level.heaps.put(pos, heap);
				}
				//coop32: the type applies to existing heaps too. It
				//used to be set only on creation, so a type change
				//(a chest/tomb/skeleton opened into a plain heap, a
				//crystal chest emptied) never reached the guest
				try {
					heap.type = Heap.Type.valueOf(leafStr(f.get(1)));
				} catch (Exception e) {
					if (isNew) heap.type = Heap.Type.HEAP;
				}
				//the display shows the top item only: rebuild it
				//from the class name, like the mob spawns above
				heap.items.clear();
				String itemClass = leafStr(f.get(2));
				int qty = leafInt(f.get(3), 0);
				if (!itemClass.isEmpty() && qty > 0) {
					Class<?> cls = Reflection.forName(itemClass);
					if (cls != null && Item.class.isAssignableFrom(cls)) {
						Item item = (Item) Reflection.newInstance(cls);
						if (item != null) {
							item.quantity(qty);
							heap.items.add(item);
						}
					}
				}
				//a heap sprite only renders once the heap is
				//seen (Heap.seen, which Level.drop sets from the
				//viewer's field of view and fog updates maintain).
				//A delta-made heap starts unseen, so without this
				//an enemy's drop in player 2's plain sight stays
				//invisible until fog next refreshes.
				//coop32: plus the host's own seen flag (field 4): a
				//heap player 1 discovered after the snapshot is
				//seen on the guest too (explored memory is shared)
				if (Dungeon.level.heroFOV[pos]
						|| (f.size() >= 5 && leafInt(f.get(4), 0) == 1)) {
					heap.seen = true;
				}
				if (isNew) {
					GameScene.add(heap);
				} else if (heap.sprite != null) {
					heap.sprite.view(heap);
				}
			}
		}

		body = arrayBody(line, "heapDel");
		if (body != null) {
			for (String el : splitTopLevel(body)) {
				int pos = leafInt(el, -1);
				if (pos < 0) continue;
				Heap heap = Dungeon.level.heaps.get(pos);
				if (heap != null) {
					Dungeon.level.heaps.remove(pos);
					if (heap.sprite != null) {
						heap.sprite.killAndErase();
					}
				}
			}
		}

		//coop37 (W2): attributed pickup fly-tos (after heapDel: the heap
		//is gone as the icon leaves its cell, as on the host)
		body = arrayBody(line, "pick");
		if (body != null) applyPickups(body);

		//coop38 (W12): trap one-shot visuals
		body = arrayBody(line, "tfx");
		if (body != null) applyTrapFx(body);

		//coop35 (W1): player 2's own sheet (inventory, level, class)
		String allySheetData = jsonStr(line, "allySheet");
		if (allySheetData != null) applyAllySheet(allySheetData);
		String allyActData = jsonStr(line, "allyAct");
		if (allyActData != null) applyAllyAction(allyActData);

		body = arrayBody(line, "heroState");
		if (body != null) {
			ArrayList<String> f = splitTopLevel(body);
			if (f.size() >= 8) {
				Hero hero = Dungeon.hero;
				hero.HP = leafInt(f.get(0), hero.HP);
				hero.HT = leafInt(f.get(1), hero.HT);
				hero.exp = leafInt(f.get(2), hero.exp);
				hero.lvl = leafInt(f.get(3), hero.lvl);
				Dungeon.gold = leafInt(f.get(4), Dungeon.gold);
				//rebuild the backpack as display items; the puppet
				//hero's equipped and quickslot state is the
				//snapshot's and is not refreshed in v1
				ArrayList<String> classes = splitTopLevel(stripBrackets(f.get(5)));
				ArrayList<String> qtys = splitTopLevel(stripBrackets(f.get(6)));
				ArrayList<String> lvls = splitTopLevel(stripBrackets(f.get(7)));
				hero.belongings.backpack.items.clear();
				for (int i = 0; i < classes.size(); i++) {
					Class<?> cls = Reflection.forName(leafStr(classes.get(i)));
					if (cls == null || !Item.class.isAssignableFrom(cls)) continue;
					Item item = (Item) Reflection.newInstance(cls);
					if (item == null) continue;
					if (i < qtys.size()) item.quantity(Math.max(1, leafInt(qtys.get(i), 1)));
					if (i < lvls.size()) item.level(leafInt(lvls.get(i), 0));
					hero.belongings.backpack.items.add(item);
				}
				//coop33: the appended fields (absent from an older host)
				if (f.size() >= 9) applyPuppetKeys(splitTopLevel(stripBrackets(f.get(8))));
				if (f.size() >= 10) applyPuppetEquipped(hero, splitTopLevel(stripBrackets(f.get(9))));
				//quickslots always rebind (the backpack was rebuilt
				//above, so the old bindings point at dropped instances)
				applyPuppetQuickslots(hero, f.size() >= 11
						? splitTopLevel(stripBrackets(f.get(10))) : null);
			}
		}

		body = arrayBody(line, "buffs");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 2) continue;
				int id = leafInt(f.get(0), -1);
				if (id < 0) continue;
				ArrayList<String> names = new ArrayList<>();
				for (String n : splitTopLevel(stripBrackets(f.get(1)))) {
					names.add(leafStr(n));
				}
				//stored only in v1: no buff icons are rendered for
				//puppets yet
				synchronized (puppetChars) {
					puppetBuffs.put(id, names);
				}
				//coop33 (W11): the two player characters' lists are
				//applied too, for the guest HUD's buff icons
				Char bch = findPuppet(id);
				if (bch != null && (bch == Dungeon.hero || bch instanceof PlayerAlly)) {
					reconcilePuppetBuffs(bch, names);
				}
			}
		}

		body = arrayBody(line, "log");
		if (body != null) {
			for (String el : splitTopLevel(body)) {
				String text = leafStr(el);
				//the host's prefixes (** / ++ / -- / @@) are baked
				//into the line already, and GLog.i dispatches its
				//text as-is, so this reproduces the line exactly.
				//There is no log listener on the guest, so this
				//cannot loop.
				if (!text.isEmpty()) GLog.i(text);
			}
		}

		body = arrayBody(line, "q");
		if (body != null) {
			ArrayList<String> f = splitTopLevel(body);
			if (f.size() >= 2) {
				guestHeroTicks = leafFloat(f.get(0), guestHeroTicks);
				guestAllyTicks = leafFloat(f.get(1), guestAllyTicks);
			}
		}

		//coop36 (W3): the host's interrupt flash counter
		body = arrayBody(line, "qi");
		if (body != null) {
			ArrayList<String> f = splitTopLevel(body);
			if (!f.isEmpty()) {
				int qi = leafInt(f.get(0), guestInterruptSeq);
				if (guestInterruptSeq >= 0 && qi != guestInterruptSeq) {
					startQueueFlash();
				}
				guestInterruptSeq = qi;
			}
		}

		body = arrayBody(line, "sound");
		if (body != null) {
			for (String el : splitTopLevel(body)) {
				String name = leafStr(el);
				//the host's soundscape, replayed locally. The
				//guest has no play listener registered, so this
				//cannot loop back.
				if (!name.isEmpty()) {
					Sample.INSTANCE.play(name);
				}
			}
		}

		body = arrayBody(line, "atk");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 3) continue;
				Char ch = findPuppet(leafInt(f.get(0), -1));
				if (ch == null || ch.sprite == null) continue;
				int cell = leafInt(f.get(1), -1);
				if (cell < 0) continue;
				//coop32: replay through puppetReplay, NOT the
				//sprite's attack()/zap()/operate(): mob sprite
				//overrides and the base onComplete call back into
				//the simulation (Mob.onAttackComplete strikes the
				//restored enemy field, ShamanSprite's bolt runs
				//Shaman.onZapComplete, ...). puppetReplay plays
				//the body animation only and settles to idle.
				ch.sprite.puppetReplay(leafInt(f.get(2), 0), cell);
			}
		}

		//coop32: buff-driven sprite states, as switched on the host
		body = arrayBody(line, "sst");
		if (body != null) {
			CharSprite.State[] states = CharSprite.State.values();
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 3) continue;
				Char ch = findPuppet(leafInt(f.get(0), -1));
				int ord = leafInt(f.get(1), -1);
				if (ch == null || ch.sprite == null || ord < 0 || ord >= states.length) continue;
				if (leafInt(f.get(2), 0) == 1) {
					ch.sprite.add(states[ord]);
				} else {
					ch.sprite.remove(states[ord]);
				}
			}
		}

		//coop32: floating sprite text. showStatusWithIcon does its
		//own visibility test against the guest's view.
		body = arrayBody(line, "txt");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 4) continue;
				Char ch = findPuppet(leafInt(f.get(0), -1));
				if (ch == null || ch.sprite == null || ch.sprite.parent == null) continue;
				String text = leafStr(f.get(2));
				if (text.isEmpty()) continue;
				ch.sprite.showStatusWithIcon(leafInt(f.get(1), CharSprite.DEFAULT),
						text, leafInt(f.get(3), 0));
			}
		}

		//coop32: plants by cell. [cell,"class"] places or replaces,
		//[cell,""] removes (trampled, triggered, withered)
		body = arrayBody(line, "plants");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 2) continue;
				int pos = leafInt(f.get(0), -1);
				if (pos < 0 || pos >= Dungeon.level.length()) continue;
				String cls = leafStr(f.get(1));
				if (cls.isEmpty()) {
					Dungeon.level.uproot(pos);
					continue;
				}
				Class<?> c = Reflection.forName(cls);
				if (c == null || !Plant.class.isAssignableFrom(c)) continue;
				Plant plant = (Plant) Reflection.newInstance(c);
				if (plant == null) continue;
				plant.pos = pos;
				Dungeon.level.plants.put(pos, plant);
				GameScene.plantSeed(pos);
				GameScene.updateMap(pos);
			}
		}

		//coop32: traps by cell, [cell,"class",visible,active] or
		//[cell,""]. Discovery also changes the terrain (cells
		//section); the visible/active flags drive the trap tile.
		body = arrayBody(line, "traps");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 2) continue;
				int pos = leafInt(f.get(0), -1);
				if (pos < 0 || pos >= Dungeon.level.length()) continue;
				String cls = leafStr(f.get(1));
				if (cls.isEmpty()) {
					Dungeon.level.traps.remove(pos);
					GameScene.updateMap(pos);
					continue;
				}
				Trap trap = Dungeon.level.traps.get(pos);
				if (trap == null || !trap.getClass().getName().equals(cls)) {
					Class<?> c = Reflection.forName(cls);
					if (c == null || !Trap.class.isAssignableFrom(c)) continue;
					trap = (Trap) Reflection.newInstance(c);
					if (trap == null) continue;
					trap.set(pos);
					Dungeon.level.traps.put(pos, trap);
				}
				if (f.size() >= 4) {
					trap.visible = leafInt(f.get(2), 0) == 1;
					trap.active = leafInt(f.get(3), 1) == 1;
				}
				GameScene.updateMap(pos);
			}
		}

		//coop32: blobs (gases, fire, webs, ...) as their full cell
		//contents. The guest's blobs never evolve (puppetMode parks
		//the actor thread), so without this a gas froze at its
		//snapshot state and a new one never appeared.
		body = arrayBody(line, "blobs");
		if (body != null) {
			for (String entry : splitTopLevel(body)) {
				ArrayList<String> f = splitTopLevel(stripBrackets(entry));
				if (f.size() < 2) continue;
				applyPuppetBlob(leafStr(f.get(0)), splitTopLevel(stripBrackets(f.get(1))));
			}
		}

		//coop32: player 2's busy flag, for the guest's spinner
		body = arrayBody(line, "busy");
		if (body != null) {
			guestAllyBusy = leafInt(stripBrackets(body).trim(), 0) == 1;
		}
		//coop34 (W5): downed flags, "hero,ally". The pose follows the flag
		//(down: the knocked-down frame; up: idle, which the cleared flag
		//no longer diverts). HP arrives in the "hp"/"heroState" sections.
		body = arrayBody(line, "down");
		if (body != null) {
			ArrayList<String> f = splitTopLevel(body);
			if (f.size() >= 2) {
				boolean heroDown = leafInt(f.get(0), 0) == 1;
				boolean allyDown = leafInt(f.get(1), 0) == 1;
				Hero h = Dungeon.hero;
				if (h.coopDowned() != heroDown) {
					h.coopSetDowned(heroDown);
					if (h.sprite != null) {
						if (heroDown) h.sprite.coopShowDowned(); else h.sprite.idle();
					}
				}
				if (ally != null && ally.isDowned() != allyDown) {
					ally.setDowned(allyDown);
					if (ally.sprite != null) {
						if (allyDown) ally.sprite.coopShowDowned(); else ally.sprite.idle();
					}
				}
			}
		}

		//coop33 run 4 (F1): once the host reports player 2 has work
		//(in flight or queued), the delta facts drive the X button and
		//the outstanding-intent flag has done its job (localCanClear)
		if (guestAllyBusy || guestAllyTicks > 0) {
			guestIntentSent = false;
		}

		//coop33 (W9): explored memory from the host (cells newly
		//visited, then newly mapped). The union with the guest's own
		//exploration is automatic: these only ever set flags.
		body = arrayBody(line, "vis");
		if (body != null) {
			ArrayList<String> f = splitTopLevel(body);
			boolean explored = false;
			int len = Dungeon.level.length();
			for (int part = 0; part < 2 && part < f.size(); part++) {
				boolean[] arr = part == 0 ? Dungeon.level.visited : Dungeon.level.mapped;
				for (String el : splitTopLevel(stripBrackets(f.get(part)))) {
					int cell = leafInt(el, -1);
					if (cell < 0 || cell >= len || arr[cell]) continue;
					arr[cell] = true;
					explored = true;
				}
			}
			if (explored && ShatteredPixelDungeon.scene() instanceof GameScene) {
				GameScene.updateFog();
			}
		}

		//coop33 (W9): the guest's attack tag follows player 2's
		//surroundings (see AttackIndicator.checkEnemies); the hero's
		//turn hook that refreshes it on the host never runs here
		if (ShatteredPixelDungeon.scene() instanceof GameScene) {
			AttackIndicator.updateState();
		}

		//coop38 (W7): on EVERY applied batch, not only when player 2 moved
		//or terrain changed. His sight also changes with what the batch can
		//carry besides those: blobs that block vision (smoke, darkness),
		//his own buffs (Blindness ending, Light, Magical Sight, Shadows), a
		//revive, his view distance. Recomputing only on a move left his
		//screen dark until his next action. A batch is only sent when
		//something changed, and the shadowcast is the same per-step cost
		//vanilla pays on every hero step
		if (ShatteredPixelDungeon.scene() instanceof GameScene) {
			//fog follows player 2: recompute it from the ally,
			//which is what Dungeon.observe does with the guest's
			//viewer (observe also refreshes the scene's fog and
			//every mob sprite's visibility). It must also run
			//when only terrain changed: an enemy opening a door
			//redraws the ally's sight lines even though the ally
			//never moved, and without this the enemy stays
			//invisible until the ally's next step (the coop23
			//door blindness).
			Dungeon.observe();
		}
	}

	//coop34 (W1), guest only, render thread: the visual the host plays
	//for a terrain transition, derived from (old, new) terrain alone.
	//The host's transitions with a visual of their own (audit table in
	//CLAUDE-COOP34-REPORT.md, W1):
	//- secret door / secret trap found (Hero.search, magic mapping,
	//  water of awareness, ...): the tile fade (GameScene.discoverTile,
	//  which needs the OLD terrain: read here before the overwrite)
	//  plus the search sparkle (ScrollOfMagicMapping.discover)
	//- crystal door opened (Hero.onOperateComplete, PlayerAlly, the
	//  skeleton key): the DISCOVER sparkle
	//- high / furrowed grass trampled (HighGrass.trample: to grass, or to
	//  furrowed grass under the huntress): the leaf burst
	//Door open/close, unlocks and burns have no terrain visual on the
	//host (the tile just swaps); the unlocker's operate animation is a
	//sprite event and travels in the "atk" stream.
	private static void replayTerrainTransition(int cell, int oldTerrain, int newTerrain) {
		if (!(ShatteredPixelDungeon.scene() instanceof GameScene)) return;
		int[] flags = com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.flags;
		boolean inView = Dungeon.level.heroFOV != null && cell < Dungeon.level.heroFOV.length
				&& Dungeon.level.heroFOV[cell];
		if (oldTerrain >= 0 && oldTerrain < flags.length && newTerrain < flags.length
				&& (flags[oldTerrain] & com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.SECRET) != 0
				&& (flags[newTerrain] & com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.SECRET) == 0) {
			GameScene.discoverTile(cell, oldTerrain);
			if (inView) {
				com.shatteredpixel.shatteredpixeldungeon.items.scrolls.ScrollOfMagicMapping.discover(cell);
			}
			return;
		}
		if (!inView) return;
		if (oldTerrain == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.CRYSTAL_DOOR) {
			com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(cell).start(
					com.shatteredpixel.shatteredpixeldungeon.effects.Speck.factory(
							com.shatteredpixel.shatteredpixeldungeon.effects.Speck.DISCOVER), 0.025f, 20);
		} else if ((oldTerrain == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.HIGH_GRASS
				|| oldTerrain == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.FURROWED_GRASS)
				&& (newTerrain == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.GRASS
					|| newTerrain == com.shatteredpixel.shatteredpixeldungeon.levels.Terrain.FURROWED_GRASS)) {
			com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter.get(cell).burst(
					com.shatteredpixel.shatteredpixeldungeon.effects.particles.LeafParticle.LEVEL_SPECIFIC, 4);
		}
	}

	//sets a puppet mob's AI state from its wire index (the mirror
	//of stateIndex). The sprite reads the state every frame for
	//its sleeping indicator, so this alone refreshes the visual.
	//Returns true when the index named a state.
	private static boolean applyPuppetState(Mob mob, int idx) {
		switch (idx) {
			case 0: mob.state = mob.SLEEPING; return true;
			case 1: mob.state = mob.WANDERING; return true;
			case 2: mob.state = mob.HUNTING; return true;
			case 3: mob.state = mob.FLEEING; return true;
			case 4: mob.state = mob.PASSIVE; return true;
			default: return false;
		}
	}

	//coop33 (W9), guest only: this depth's key counts from the host
	//(flat "class",qty pairs), so the HUD key counter follows pickups
	//and unlocks mid-floor. Existing records are set in place:
	//Notes.remove would also count a "use" in the guest's own global
	//catalog. A record set to 0 counts as no key in KeyDisplay.
	private static void applyPuppetKeys(ArrayList<String> pairs) {
		HashMap<String, Integer> counts = new HashMap<>();
		for (int i = 0; i + 1 < pairs.size(); i += 2) {
			counts.put(leafStr(pairs.get(i)), leafInt(pairs.get(i + 1), 0));
		}
		try {
			for (Notes.KeyRecord rec : Notes.getRecords(Notes.KeyRecord.class)) {
				if (rec.depth() != Dungeon.depth) continue;
				Integer n = counts.remove(rec.type().getName());
				rec.quantity(n == null ? 0 : Math.max(0, n));
			}
			for (String cls : counts.keySet()) {
				int n = counts.get(cls);
				if (n <= 0) continue;
				Class<?> c = Reflection.forName(cls);
				if (c == null || !Key.class.isAssignableFrom(c)) continue;
				Key key = (Key) Reflection.newInstance(c);
				if (key == null) continue;
				key.depth = Dungeon.depth;
				key.quantity(n);
				Notes.add(key);
			}
		} catch (Exception ignored) {
		}
		GameScene.updateKeyDisplay();
	}

	//coop33 (W11), guest only: the puppet hero's equipped slots from
	//the host (equippedItems order). A slot whose class is unchanged
	//keeps its instance (level refreshed); a changed one is rebuilt
	//from the class name like the backpack items. Display-only: no
	//activate()/passive buffs, the host runs the effects.
	private static void applyPuppetEquipped(Hero hero, ArrayList<String> f) {
		if (f.size() < 12) return;
		Item[] cur = equippedItems(hero);
		Item[] next = new Item[cur.length];
		for (int k = 0; k < cur.length; k++) {
			String cls = leafStr(f.get(2 * k));
			int lvl = leafInt(f.get(2 * k + 1), 0);
			if (cls.isEmpty()) continue;
			Item old = cur[k];
			if (old != null && old.getClass().getName().equals(cls)) {
				if (old.level() != lvl) old.level(lvl);
				next[k] = old;
				continue;
			}
			Class<?> c = Reflection.forName(cls);
			if (c == null || !Item.class.isAssignableFrom(c)) continue;
			Item item = (Item) Reflection.newInstance(c);
			if (item == null) continue;
			item.level(lvl);
			next[k] = item;
		}
		boolean armorChanged = next[1] != cur[1];
		if (next[0] == null || next[0] instanceof KindOfWeapon) hero.belongings.weapon = (KindOfWeapon) next[0];
		if (next[1] == null || next[1] instanceof Armor) hero.belongings.armor = (Armor) next[1];
		if (next[2] == null || next[2] instanceof Artifact) hero.belongings.artifact = (Artifact) next[2];
		if (next[3] == null || next[3] instanceof KindofMisc) hero.belongings.misc = (KindofMisc) next[3];
		if (next[4] == null || next[4] instanceof Ring) hero.belongings.ring = (Ring) next[4];
		if (next[5] == null || next[5] instanceof KindOfWeapon) hero.belongings.secondWep = (KindOfWeapon) next[5];
		if (armorChanged && hero.sprite instanceof HeroSprite) {
			((HeroSprite) hero.sprite).updateArmor();
			GameScene.updateAvatar();
		}
	}

	//coop33 (W11), guest only: rebind the quickslots to the rebuilt
	//backpack/equipped instances (codes from quickslotSummary). With
	//no codes (an older host) each slot is rebound to a rebuilt item
	//of the same class, best effort.
	private static void applyPuppetQuickslots(Hero hero, ArrayList<String> codes) {
		//coop35 (W1): the guest's bar is player 2's own (guestAdoptSheet);
		//player 1's bindings are no longer shown there
		if (guestSheet() != null) return;
		Item[] eq = equippedItems(hero);
		ArrayList<Item> pack = hero.belongings.backpack.items;
		for (int s = 0; s < QuickSlot.SIZE; s++) {
			Item bound = null;
			if (codes != null) {
				int code = s < codes.size() ? leafInt(codes.get(s), -1) : -1;
				if (code >= 0 && code < pack.size()) {
					bound = pack.get(code);
				} else if (code <= -2 && -2 - code < eq.length) {
					bound = eq[-2 - code];
				}
			} else {
				Item old = Dungeon.quickslot.getItem(s);
				if (old != null) {
					for (Item item : pack) {
						if (item.getClass() == old.getClass()) {
							bound = item;
							break;
						}
					}
				}
			}
			if (bound != null) {
				Dungeon.quickslot.setSlot(s, bound);
			} else {
				Dungeon.quickslot.clearSlot(s);
			}
		}
		if (ShatteredPixelDungeon.scene() instanceof GameScene) {
			QuickSlotButton.refresh();
		}
	}

	//coop33 (W11), guest only: make a puppet's buff list match the
	//host's names (full class names), for the HUD icons. Buffs still
	//present keep their snapshot instance; gone ones are dropped
	//(Char.remove has no side effects); new ones are instantiated and
	//listed quietly (Char.coopPuppetAddBuff). Per-instance state
	//(durations, levels) is not carried: a new buff shows its default.
	private static void reconcilePuppetBuffs(Char ch, ArrayList<String> names) {
		ArrayList<String> want = new ArrayList<>(names);
		for (Buff b : ch.buffs()) {
			if (!want.remove(b.getClass().getName())) {
				ch.remove(b);
			}
		}
		for (String cls : want) {
			Class<?> c = Reflection.forName(cls);
			if (c == null || !Buff.class.isAssignableFrom(c)) continue;
			Buff b = (Buff) Reflection.newInstance(c);
			if (b != null) ch.coopPuppetAddBuff(b);
		}
		BuffIndicator.refreshHero();
	}

	//coop32, guest only: overwrite a blob's cells with the host's
	//(flat cell,amount pairs; empty = gone/spent). A blob the guest
	//doesn't have yet is created the way the engine seeds one and
	//its emitter added to the scene; the emitter reads cur/area
	//every frame, so rewriting them is the whole visual update.
	@SuppressWarnings("unchecked")
	private static void applyPuppetBlob(String clsName, ArrayList<String> pairs) {
		Class<?> c = Reflection.forName(clsName);
		if (c == null || !Blob.class.isAssignableFrom(c)) return;
		Level level = Dungeon.level;
		Blob blob = level.blobs.get(c);
		boolean isNew = blob == null;
		if (isNew) {
			if (pairs.size() < 2) return; //nothing to show
			blob = (Blob) Reflection.newInstance(c);
			if (blob == null) return;
			level.blobs.put((Class<? extends Blob>) c, blob);
		}
		if (blob.cur == null || blob.cur.length != level.length()) {
			//sizes cur/off (seed with 0 adds nothing)
			blob.seed(level, 0, 0);
		}
		int[] cur = blob.cur;
		Arrays.fill(cur, 0);
		int volume = 0;
		for (int i = 0; i + 1 < pairs.size(); i += 2) {
			int cell = leafInt(pairs.get(i), -1);
			int amount = leafInt(pairs.get(i + 1), 0);
			if (cell < 0 || cell >= cur.length || amount <= 0) continue;
			cur[cell] = amount;
			volume += amount;
		}
		blob.volume = volume;
		blob.area.setEmpty();
		if (volume > 0) blob.setupArea();
		if (isNew && ShatteredPixelDungeon.scene() instanceof GameScene) {
			GameScene.add(blob);
		}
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

	private static HeroClass parseHeroClass(String name) {
		if (name == null) return null;
		try {
			return HeroClass.valueOf(name);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	//***
	// Minimal JSON for our fixed message shapes. org.json is only an
	// implementation dependency of SPD-classes, so it is not on core's
	// compile classpath; these helpers build and read the handful of
	// shapes the relay protocol and the session use. Parsing is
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

	//orders travel as strings: "C:<cell>" for a tap on a cell, "W"
	//for a wait
	private static String encodeOrder(Order o) {
		if ("WAIT".equals(o.kind)) {
			return "W";
		}
		if ("ITEM".equals(o.kind)) {
			//coop35: I:<itemRef>|<action>|<tCell>|<tItem or ->. Refs are
			//[eb0-9.] only; actions are the items' AC_ constants (upper
			//case words), so neither can contain '|' or a JSON quote
			return "I:" + o.itemRef + "|" + o.action + "|" + o.tCell + "|"
					+ (o.tItem == null ? "-" : o.tItem);
		}
		return "C:" + o.cell;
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
		if (s.startsWith("I:")) {
			String[] f = s.substring(2).split("\\|", -1);
			if (f.length != 4 || f[0].isEmpty() || f[1].isEmpty()) return null;
			try {
				return new Order(f[0], f[1], Integer.parseInt(f[2]), "-".equals(f[3]) ? null : f[3]);
			} catch (NumberFormatException e) {
				return null;
			}
		}
		return null;
	}

	//***
	// JSON arrays (delta messages nest arrays inside the object, so
	// the flat helpers above can't read them)
	//***

	//returns the inside of the array stored under key in a message
	//line, or null. String- and nesting-aware.
	private static String arrayBody(String line, String key) {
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
				int p = next + 1;
				while (p < line.length() && line.charAt(p) == ' ') p++;
				if (p >= line.length() || line.charAt(p) != '[') return null;
				int depth = 0;
				boolean inStr = false;
				for (int q = p; q < line.length(); q++) {
					char c = line.charAt(q);
					if (inStr) {
						if (c == '\\') {
							q++;
						} else if (c == '"') {
							inStr = false;
						}
					} else if (c == '"') {
						inStr = true;
					} else if (c == '[') {
						depth++;
					} else if (c == ']') {
						depth--;
						if (depth == 0) {
							return line.substring(p + 1, q);
						}
					}
				}
				return null;
			}
			from = i + 1;
		}
	}

	//splits a JSON array body at top-level commas: commas inside
	//nested arrays or strings don't split
	private static ArrayList<String> splitTopLevel(String body) {
		ArrayList<String> parts = new ArrayList<>();
		if (body == null) return parts;
		int depth = 0;
		boolean inStr = false;
		int start = 0;
		for (int i = 0; i < body.length(); i++) {
			char c = body.charAt(i);
			if (inStr) {
				if (c == '\\') {
					i++;
				} else if (c == '"') {
					inStr = false;
				}
			} else if (c == '"') {
				inStr = true;
			} else if (c == '[' || c == '{') {
				depth++;
			} else if (c == ']' || c == '}') {
				depth--;
			} else if (c == ',' && depth == 0) {
				parts.add(body.substring(start, i).trim());
				start = i + 1;
			}
		}
		String last = body.substring(start).trim();
		if (!last.isEmpty()) parts.add(last);
		return parts;
	}

	//strips one level of surrounding [ ] from an array element
	private static String stripBrackets(String s) {
		s = s.trim();
		if (s.length() >= 2 && s.charAt(0) == '[' && s.charAt(s.length() - 1) == ']') {
			return s.substring(1, s.length() - 1);
		}
		return s;
	}

	//a leaf value: unquotes and unescapes a JSON string, or returns
	//the trimmed raw text for numbers
	private static String leafStr(String s) {
		if (s == null) return "";
		s = s.trim();
		if (s.length() >= 2 && s.charAt(0) == '"') {
			StringBuilder sb = new StringBuilder();
			for (int i = 1; i < s.length(); i++) {
				char c = s.charAt(i);
				if (c == '\\' && i + 1 < s.length()) {
					char e = s.charAt(++i);
					switch (e) {
						case 'n': sb.append('\n'); break;
						case 'r': sb.append('\r'); break;
						case 't': sb.append('\t'); break;
						case 'u':
							if (i + 4 < s.length()) {
								try {
									sb.append((char) Integer.parseInt(
											s.substring(i + 1, i + 5), 16));
									i += 4;
								} catch (NumberFormatException ex) {
									sb.append('u');
								}
							} else {
								sb.append('u');
							}
							break;
						default: sb.append(e); break;
					}
				} else if (c == '"') {
					break;
				} else {
					sb.append(c);
				}
			}
			return sb.toString();
		}
		return s;
	}

	private static int leafInt(String s, int fallback) {
		try {
			return Integer.parseInt(leafStr(s));
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static float leafFloat(String s, float fallback) {
		try {
			return Float.parseFloat(leafStr(s));
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	//escapes a string for inclusion in a JSON message we build
	//(log lines carry arbitrary game text)
	private static String escJson(String s) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '"': sb.append("\\\""); break;
				case '\\': sb.append("\\\\"); break;
				case '\n': sb.append("\\n"); break;
				case '\r': sb.append("\\r"); break;
				case '\t': sb.append("\\t"); break;
				default:
					if (c < 0x20) {
						sb.append(String.format(Locale.US, "\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
			}
		}
		return sb.toString();
	}
}
