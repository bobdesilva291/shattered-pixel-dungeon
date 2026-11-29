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

package com.shatteredpixel.shatteredpixeldungeon.actors.buffs;

import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.ui.BuffIndicator;

public class LostInventory extends Buff {

	{
		type = buffType.NEGATIVE;
	}

	//multiplayer fork (coop36, W4): the belongings flipped are the target's
	//character sheet: the hero's own (exactly vanilla: heroOf(hero) is the
	//hero), or player 2's sheet when the target is his body (a PlayerAlly,
	//which is not a Hero, so before coop36 his unblessed ankh locked
	//nothing: his gear kept working). Offline no PlayerAlly exists, so
	//single-player behavior is unchanged
	private static Hero owner( Char target ) {
		return com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.heroOf( target );
	}

	@Override
	public boolean attachTo( Char target ) {
		if (super.attachTo( target )) {
			Hero h = owner( target );
			if (h != null && h.belongings != null){
				h.belongings.lostInventory(true);
			}
			return true;
		} else {
			return false;
		}
	}

	@Override
	public void detach() {
		super.detach();
		Hero h = owner( target );
		if (h != null && h.belongings != null){
			h.belongings.lostInventory(false);
		}
	}

	@Override
	public int icon() {
		return BuffIndicator.NOINV;
	}

}
