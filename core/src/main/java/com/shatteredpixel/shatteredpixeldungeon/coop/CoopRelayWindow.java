/*
 * Pixel Dungeon
 * Copyright (C) 2012-2015 Oleg Dobrokhotov
 *
 * Shattered Pixel Dungeon
 * Copyright (C) 2014-2025 Evan Debenham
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

//multiplayer fork (coop35 run 4): a custom choice window (not a
//WndOptions) that player 2's item action can open on the host, relayed
//to the guest as a list of options through run 3's guest window
//mechanism (CoopSession.relayAllyWindow / applyAllyWindowAnswer).
//
//The window is built on the host exactly as vanilla builds it (inside
//the swap, so it reads player 2's sheet), never shown there. The guest
//sees a WndOptions with coopOptions(); its answer runs coopSelect(index)
//inside the swap, which must do exactly what the index-th button does
//(hiding the window included). A back/cancel runs the window's own
//onBackPressed() inside the swap. Offline nothing calls these.
public interface CoopRelayWindow {

	String coopTitle();

	String coopMessage();

	String[] coopOptions();

	boolean coopEnabled( int index );

	void coopSelect( int index );

	//multiplayer fork (coop35 run 4): an info-only window (nothing to
	//answer) opened by player 2's action: relayed one-way to the guest,
	//and player 2 is NOT kept parked for it
	interface Info {
		String coopTitle();
		String coopMessage();
	}
}
