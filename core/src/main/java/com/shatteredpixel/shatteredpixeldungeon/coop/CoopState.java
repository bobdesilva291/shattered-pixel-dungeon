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
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.watabou.utils.Random;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;

//multiplayer fork (phase 3): a canonical string of everything that
//identifies the simulation state, SHA-256'd. The online session
//compares hashes at the end of every round to detect desyncs. The
//final field is a probe draw from the gameplay generator, which both
//reflects its state and advances it identically on every instance, so
//hash points must be taken at the same logical point on both clients
//(CoopSession only calls this at a fully settled round end).
public class CoopState {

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
			//early or transitional states shouldn't blow up the caller,
			//and a mismatching error marker is itself a divergence signal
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
}
