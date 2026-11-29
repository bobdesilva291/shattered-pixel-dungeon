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

package com.shatteredpixel.shatteredpixeldungeon.windows;

import com.shatteredpixel.shatteredpixeldungeon.ShatteredPixelDungeon;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession;
import com.shatteredpixel.shatteredpixeldungeon.ui.Icons;

//multiplayer fork (phase 3): the title screen's online co-op entry
//point. One player hosts a room and shares its code, the other joins
//with the code; the actual session lives in CoopSession.
public class WndCoop extends WndOptions {

	public WndCoop() {
		super(Icons.get(Icons.INFO),
				"Online Co-op",
				CoopSession.active ? activeMessage() :
				"Play a run together over the internet.\n\n" +
				"One player hosts a room and gets a code. The other player " +
				"joins with that code. Once both players are in the room, " +
				"the host starts a run as usual and the guest's game " +
				"starts automatically.\n\n" +
				//coop34 (W5): the host's option, set before hosting
				"Host option: when revives are on, a player who dies while " +
				"their partner lives is downed instead, and the partner can " +
				"revive them by tapping the body. The guest gets the host's " +
				"setting.",
				CoopSession.active
						? new String[]{"End session"}
						: new String[]{"Host a game", "Join a game", reviveOptionLabel()});
	}

	//coop34 (W5): the downed/revive toggle, shown on this setup window
	//before the Host button is pressed (the setting is fixed for the
	//session at room creation and sent to the guest in "start")
	private static String reviveOptionLabel() {
		return "Revives (host): " + (CoopSession.downedOptionChosen ? "ON" : "OFF");
	}

	private static String activeMessage() {
		if (CoopSession.isHost()) {
			return "You are already in an online session.\n\n" +
					"Room code: " + CoopSession.roomCode + "\n\n" +
					(CoopSession.guestPresent
							? "Your partner is in the room."
							: "Waiting for your partner to join with the code.");
		}
		return "You are already in an online session.\n\n" +
				"Room code: " + CoopSession.roomCode + "\n\n" +
				"Waiting for the host to start the run.";
	}

	@Override
	protected void onSelect(int index) {
		if (CoopSession.active) {
			//the only option while a session is active. This window
			//has already hidden itself by the time onSelect runs, so
			//reopen with the normal host/join options now that the
			//session is over.
			CoopSession.endSession();
			ShatteredPixelDungeon.scene().addToFront(new WndCoop());
			return;
		}
		if (index == 0) {
			hostGame();
		} else if (index == 1) {
			joinGame();
		} else if (index == 2) {
			//coop34 (W5): flip the host option and show the window again
			//(it has already hidden itself) with the new state
			CoopSession.downedOptionChosen = !CoopSession.downedOptionChosen;
			ShatteredPixelDungeon.scene().addToFront(new WndCoop());
		}
	}

	private void hostGame() {
		CoopSession.setListener(new SessionEvents());
		CoopSession.hostCreateRoom(
				code -> showMessage("Your room code: " + code + "\n\n" +
						"Tell your partner the code, then press Play and " +
						"start a run once they've joined."),
				error -> showMessage("Could not host a game.\n\n" + describeError(error)));
	}

	private void joinGame() {
		ShatteredPixelDungeon.scene().addToFront(new WndTextInput(
				"Room code",
				"Enter the room code your partner gave you.",
				"",
				6,
				false,
				"Join",
				"Cancel") {
			@Override
			public void onSelect(boolean positive, String text) {
				if (!positive) return;
				String code = text.trim().toUpperCase();
				if (code.isEmpty()) return;
				CoopSession.setListener(new SessionEvents());
				CoopSession.guestJoinRoom(code,
						error -> showMessage("Could not join the room.\n\n" + describeError(error)));
			}
		});
	}

	//session events worth showing the player, whichever side of the
	//title/game flow they are on when they happen. CoopSession fires
	//these on the render thread, so showing windows here is safe.
	private static class SessionEvents implements CoopSession.Listener {
		@Override
		public void onPeerJoined() {
			if (CoopSession.isHost()) {
				showMessage("Partner joined!\n\n" +
						"Press Play and start a run. Your partner's game " +
						"will start automatically.");
			} else {
				showMessage("Connected — waiting for the host to start the run.\n\n" +
						"Your game will start automatically.");
			}
		}

		@Override
		public void onPeerLeft() {
			showMessage("Your partner disconnected.");
		}

		@Override
		public void onError(String error) {
			//handshake errors are already reported through the
			//host/join callbacks, nothing extra to show here
		}
	}

	private static void showMessage(String text) {
		ShatteredPixelDungeon.scene().addToFront(new WndMessage(text));
	}

	private static String describeError(String error) {
		switch (error) {
			case "no_such_room":
				return "No room with that code exists. Check the code and try again.";
			case "room_full":
				return "That room already has two players in it.";
			case "connect_failed":
				return "Could not reach the relay server. Check your connection and try again.";
			case "already_in_session":
				return "You are already in an online session.";
			default:
				return "Error: " + error;
		}
	}
}
