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
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator;
import com.watabou.noosa.Game;
import com.watabou.utils.Random;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

//multiplayer fork (phase 3): a determinism spike for input lockstep.
//When the COOP_HARNESS env var names a script file, the game auto-starts
//a warrior run on a forced seed, plays the scripted orders for the hero
//and player 2's character, and writes a hash of the game state after
//every order. Two instances running the same script must produce
//identical output if the simulation is deterministic.
//Entirely inert when the env var is absent.
public class CoopHarness {

	private static final long FORCED_SEED = forcedSeed();

	private static boolean autoStarted = false;
	private static boolean driverStarted = false;

	private static long forcedSeed() {
		try {
			String s = System.getenv("COOP_SEED");
			if (s != null && !s.isEmpty()) {
				return Long.parseLong(s.trim());
			}
		} catch (NumberFormatException ignored) {
		}
		return 987654321L;
	}

	public static boolean enabled() {
		String v = System.getenv("COOP_HARNESS");
		return v != null && !v.isEmpty();
	}

	//called from Dungeon.init() after the seed has been finalized but
	//before it is used: force the harness seed and lock the RNG down
	public static void onRunInit() {
		if (!enabled()) return;
		Random.setLockstepMode(true);
		Dungeon.seed = FORCED_SEED;
		Random.seedBase(FORCED_SEED);
	}

	//called from Dungeon.loadGame() right after the seed is restored:
	//the loaded run's own seed drives the base generator, no forcing
	public static void onGameLoaded() {
		if (!enabled()) return;
		Random.setLockstepMode(true);
		Random.seedBase(Dungeon.seed);
	}

	//called at the end of TitleScene.create(): auto-start a fresh
	//warrior run, replicating HeroSelectScene's start button
	public static void onTitleScene() {
		if (!enabled() || autoStarted) return;
		autoStarted = true;

		GamesInProgress.selectedClass = HeroClass.WARRIOR;
		Dungeon.hero = null;
		Dungeon.daily = Dungeon.dailyReplay = false;
		Dungeon.initSeed();
		ActionIndicator.clearAction();
		InterlevelScene.mode = InterlevelScene.Mode.DESCEND;
		Game.switchScene(InterlevelScene.class);
	}

	//called from GameScene.create(): (re)seed the base generator and
	//start the script driver, once per process
	public static void onGameSceneCreate() {
		if (!enabled()) return;

		//Dungeon.init() calls Random.resetGenerators() after onRunInit(),
		//which discards the seeded base generator, so seed it again now
		//that the run is live. Also covers fresh GameScenes on later
		//floors, identically on every instance.
		Random.seedBase(Dungeon.seed);

		if (driverStarted) return;
		driverStarted = true;

		Thread driver = new Thread(CoopHarness::drive, "CoopHarnessDriver");
		driver.setDaemon(true);
		driver.start();
	}

	//***
	// Script driver. Runs on its own thread and drives the game the way
	// a player would: orders go through the same entry points as input.
	//***

	private static void drive() {

		//wait for the run to be live and the hero parked for input
		long deadline = System.currentTimeMillis() + 120_000;
		while (System.currentTimeMillis() < deadline) {
			if (Dungeon.hero != null && Dungeon.hero.ready) break;
			sleep(50);
		}
		if (Dungeon.hero == null || !Dungeon.hero.ready) {
			writeLine("ABORT no-start");
			return;
		}

		writeLine("idx=0 order=START " + stateReport());

		List<String> script = new ArrayList<>();
		try (BufferedReader reader = new BufferedReader(new FileReader(System.getenv("COOP_HARNESS")))) {
			String line;
			while ((line = reader.readLine()) != null) {
				script.add(line);
			}
		} catch (Exception e) {
			writeLine("ABORT no-script");
			return;
		}

		int idx = 0;
		for (String raw : script) {
			String line = raw.trim();
			if (line.isEmpty() || line.startsWith("#")) continue;
			idx++;
			if (!runOrder(idx, line)) {
				return; //a TIMEOUT line has already been written
			}
			writeLine("idx=" + idx + " order=" + line + " " + stateReport());
		}
		writeLine("DONE");
	}

	//issues one order and waits for the simulation to settle.
	//returns false if the settle timed out (TIMEOUT already written)
	private static boolean runOrder(int idx, String line) {
		String[] parts = line.split("\\s+");
		if (parts.length < 2) return true;

		boolean heroOrder = parts[0].equals("HERO");
		boolean allyOrder = parts[0].equals("ALLY");
		if (!heroOrder && !allyOrder) return true;

		PlayerAlly ally = PlayerAlly.findAlly();

		//drive the acting character the way a player would: control must
		//sit with the character whose order this is. While player 2's
		//character is controlled the hero takes hold turns, which is what
		//lets the ally's turns run at all (see phase 2.2).
		PlayerAlly.setControlled(allyOrder && ally != null);

		String action = parts[1];
		if (action.equals("STEP") && parts.length >= 4) {
			int dx = parseInt(parts[2]);
			int dy = parseInt(parts[3]);
			if (heroOrder) {
				int cell = Dungeon.hero.pos + dx + dy * Dungeon.level.width();
				if (Dungeon.hero.handle(cell)) Dungeon.hero.next();
			} else if (ally != null) {
				int cell = ally.pos + dx + dy * Dungeon.level.width();
				if (ally.handleCell(cell)) ally.next();
			}
		} else if (action.equals("WAIT")) {
			if (heroOrder) {
				//exactly what the game's wait key does (Toolbar's wait
				//button, whose keyAction is SPDAction.WAIT)
				Dungeon.hero.rest(false);
			} else if (ally != null) {
				ally.queueWait();
				ally.next();
			}
		} else if (action.equals("ATTACK")) {
			Char self = heroOrder ? Dungeon.hero : ally;
			Mob target = self == null ? null : nearestVisibleEnemy(self);
			if (target == null) {
				//no visible enemy: wait instead
				if (heroOrder) {
					Dungeon.hero.rest(false);
				} else if (ally != null) {
					ally.queueWait();
					ally.next();
				}
			} else if (heroOrder) {
				if (Dungeon.hero.handle(target.pos)) Dungeon.hero.next();
			} else {
				if (ally.handleCell(target.pos)) ally.next();
			}
		}

		long deadline = System.currentTimeMillis() + 60_000;

		if (allyOrder) {
			//wait for the ally to finish carrying out its order, then
			//hand control back to the hero so the sim parks in its
			//usual state (hero ready, nothing queued)
			while (System.currentTimeMillis() < deadline) {
				PlayerAlly a = PlayerAlly.findAlly();
				if (a == null || !a.hasOrders()) break;
				sleep(15);
			}
			PlayerAlly.setControlled(false);
		}

		return settle(idx, deadline);
	}

	//settled means: the hero is parked for input and player 2's
	//character has no orders left to carry out. curAction is checked
	//too: hero.ready only clears once the actor thread starts executing
	//an action, so ready alone could read true before an order is even
	//picked up.
	private static boolean settle(int idx, long deadline) {
		while (System.currentTimeMillis() < deadline) {
			PlayerAlly ally = PlayerAlly.findAlly();
			boolean heroReady = Dungeon.hero != null && Dungeon.hero.ready
					&& Dungeon.hero.curAction == null;
			boolean allyDone = ally == null || !ally.hasOrders();
			if (heroReady && allyDone) {
				return true;
			}
			//release the hero's park so a still-busy ally's turns can run
			if (heroReady) {
				Dungeon.hero.next();
			}
			sleep(15);
		}
		writeLine("TIMEOUT idx=" + idx);
		return false;
	}

	//the nearest living enemy in the acting character's own field of
	//view, ties broken by lower actor id
	private static Mob nearestVisibleEnemy(Char self) {
		if (Dungeon.level == null || self.fieldOfView == null
				|| self.fieldOfView.length != Dungeon.level.length()) {
			return null;
		}
		Mob best = null;
		int bestDist = Integer.MAX_VALUE;
		for (Mob m : Dungeon.level.mobs) {
			if (!m.isAlive() || m.alignment != Char.Alignment.ENEMY) continue;
			if (m.pos < 0 || m.pos >= self.fieldOfView.length || !self.fieldOfView[m.pos]) continue;
			int dist = Dungeon.level.distance(self.pos, m.pos);
			if (dist < bestDist || (dist == bestDist && best != null && m.id() < best.id())) {
				best = m;
				bestDist = dist;
			}
		}
		return best;
	}

	//***
	// State hashing. A canonical string of everything that identifies
	// the simulation state, SHA-256'd. The final field is a probe draw
	// from the gameplay generator, which both reflects its state and
	// advances it identically on every instance.
	//***

	//the canonical state string plus its hash. The string itself is
	//written to the output (not just the hash) so that when two
	//instances diverge, the differing fields are directly visible.
	private static String stateReport() {
		String state = canonicalState();
		return "state=" + state + " hash=" + sha256Hex(state);
	}

	//multiplayer fork (phase 3): the online session's periodic sync
	//check uses the same canonical state and hash as the harness
	//output. Note this advances the shared generator via the probe
	//draw in canonicalState, exactly as a harness hash line does.
	public static String stateHashHex() {
		return sha256Hex(canonicalState());
	}

	private static String canonicalState() {
		StringBuilder sb = new StringBuilder();
		try {
			sb.append(Dungeon.seed).append('|');
			sb.append(Dungeon.depth).append('|');
			sb.append(Dungeon.branch).append('|');

			Hero hero = Dungeon.hero;
			if (hero != null) {
				sb.append(hero.pos).append('|');
				sb.append(hero.HP).append('|');
				sb.append(hero.HT).append('|');
				sb.append(hero.exp).append('|');
				sb.append(hero.lvl).append('|');
			}
			sb.append(Dungeon.gold).append('|');

			PlayerAlly ally = PlayerAlly.findAlly();
			if (ally != null) {
				sb.append(ally.pos).append('|');
				sb.append(ally.HP).append('|');
				sb.append(ally.HT).append('|');
			}

			if (Dungeon.level != null) {
				ArrayList<Mob> mobs = new ArrayList<>(Dungeon.level.mobs);
				mobs.sort(Comparator.comparingInt(Mob::id));
				for (Mob m : mobs) {
					sb.append(m.getClass().getSimpleName()).append(',');
					sb.append(m.pos).append(',');
					sb.append(m.HP).append(';');
				}
				sb.append('|');

				sb.append(mapDigest()).append('|');

				ArrayList<Heap> heaps = new ArrayList<>(Dungeon.level.heaps.valueList());
				heaps.sort(Comparator.comparingInt(h -> h.pos));
				for (Heap h : heaps) {
					sb.append(h.pos).append(',');
					sb.append(h.type).append(',');
					Item top = h.peek();
					if (top != null) {
						sb.append(top.getClass().getSimpleName()).append(',');
						sb.append(top.quantity());
					}
					sb.append(';');
				}
				sb.append('|');
			}

			if (hero != null && hero.belongings != null && hero.belongings.backpack != null) {
				for (Item item : hero.belongings.backpack.items) {
					sb.append(item.getClass().getSimpleName()).append(',');
					sb.append(item.quantity()).append(',');
					sb.append(item.level()).append(';');
				}
				sb.append('|');
			}

			if (hero != null) sb.append(buffNames(hero)).append('|');
			if (ally != null) sb.append(buffNames(ally)).append('|');

			sb.append(Random.probeInt(1000000));
		} catch (Exception e) {
			//early or transitional states shouldn't kill the driver, and
			//a mismatching error marker is itself a divergence signal
			sb.append("HASH-ERROR:").append(e.getClass().getSimpleName());
		}
		return sb.toString();
	}

	private static String buffNames(Char ch) {
		ArrayList<String> names = new ArrayList<>();
		for (Buff b : ch.buffs()) {
			names.add(b.getClass().getSimpleName());
		}
		Collections.sort(names);
		return String.join(",", names);
	}

	private static String mapDigest() {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			byte[] buf = new byte[4];
			for (int cell : Dungeon.level.map) {
				buf[0] = (byte) (cell >>> 24);
				buf[1] = (byte) (cell >>> 16);
				buf[2] = (byte) (cell >>> 8);
				buf[3] = (byte) cell;
				md.update(buf);
			}
			return hex(md.digest());
		} catch (Exception e) {
			return "no-map";
		}
	}

	private static String sha256Hex(String text) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			return hex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (Exception e) {
			return "no-hash";
		}
	}

	private static String hex(byte[] bytes) {
		StringBuilder sb = new StringBuilder(bytes.length * 2);
		for (byte b : bytes) {
			sb.append(Character.forDigit((b >> 4) & 0xF, 16));
			sb.append(Character.forDigit(b & 0xF, 16));
		}
		return sb.toString();
	}

	//***
	// Output. One line at a time, appended and flushed immediately.
	//***

	private static final Object OUT_LOCK = new Object();

	private static void writeLine(String line) {
		synchronized (OUT_LOCK) {
			try {
				String path = System.getenv("COOP_HARNESS_OUT");
				if (path == null || path.isEmpty()) path = "coop-harness-out.txt";
				File out = new File(path);
				if (out.getParentFile() != null) {
					out.getParentFile().mkdirs();
				}
				try (BufferedWriter writer = new BufferedWriter(new FileWriter(out, true))) {
					writer.write(line);
					writer.newLine();
					writer.flush();
				}
			} catch (Exception e) {
				//never swallow this silently: a lost output file makes a
				//whole test run worthless (learned in the first spike run)
				System.out.println("CoopHarness: FAILED to write output line: " + e);
			}
		}
	}

	private static int parseInt(String s) {
		try {
			return Integer.parseInt(s);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private static void sleep(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
