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

package com.shatteredpixel.shatteredpixeldungeon.items.weapon.missiles.darts;

import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Adrenaline;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Cripple;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSpriteSheet;

public class AdrenalineDart extends TippedDart {
	
	{
		image = ItemSpriteSheet.ADRENALINE_DART;
	}

	@Override
	public int damageRoll(Char owner) {
		if (owner instanceof Hero) {
			if (((Hero) owner).attackTarget().alignment == owner.alignment){
				return 0; //does not deal damage to allies
			}
		}
		return super.damageRoll(owner);
	}

	@Override
	public int proc(Char attacker, Char defender, int damage) {

		//multiplayer fork (coop36, W4 low): player 2's charged shot reaches
		//here with his sheet as the attacker and his body as the defender
		//(or the reverse); CoopSession.bodyOf maps both to the body, so his
		//own shot skips him as the hero's skips the hero. Offline bodyOf is
		//the identity: exactly vanilla's defender == attacker
		if (processingChargedShot && com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.bodyOf(defender)
				== com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.bodyOf(attacker)) {
			//do nothing to the hero when processing charged shot
		} else if (attacker.alignment == defender.alignment){
			//coop35 run 4 (owner-approved TIME-BENDING block): no Adrenaline
			//from the dart in a session, on anyone, with the standard notice.
			//The dart still lands harmlessly (0 damage to allies, as vanilla);
			//against enemies it still cripples. Offline: unchanged
			if (!com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.blockTimeBending( com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.isPlayerChar(attacker) ? attacker : null, "The adrenaline dart's adrenaline" )) {
				Buff.prolong( defender, Adrenaline.class, Adrenaline.DURATION);
			}
			return 0; //also skips on-hit fx like enchants for allies
		} else {
			Buff.prolong( defender, Cripple.class, Cripple.DURATION/2);
		}
		
		return super.proc(attacker, defender, damage);
	}
}
