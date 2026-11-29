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

package com.shatteredpixel.shatteredpixeldungeon.ui;

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession;
import com.watabou.noosa.Image;

public class BusyIndicator extends Image {
	
	public BusyIndicator() {
		super();
		copy( Icons.BUSY.get() );
		
		origin.set( width / 2, height / 2 );
		angularSpeed = 720;
	}
	
	@Override
	public void update() {
		super.update();
		if (CoopSession.puppetMode) {
			//multiplayer fork (coop32): on the co-op guest,
			//Dungeon.hero is a puppet that never acts, so its
			//ready flag stays false forever (a permanent spinner).
			//The guest's spinner mirrors its own character instead:
			//player 2's busy flag from the host's deltas.
			//(coop34 W5: also while player 1 lies downed)
			visible = CoopSession.heroRunLives() && CoopSession.guestBusy();
			return;
		}
		visible = Dungeon.hero.isAlive() && !Dungeon.hero.ready;
	}
}
