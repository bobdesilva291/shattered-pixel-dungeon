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
import com.shatteredpixel.shatteredpixeldungeon.SPDAction;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession;
import com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene;
import com.watabou.input.GameAction;
import com.watabou.noosa.BitmapText;
import com.watabou.noosa.Visual;

public class ActionIndicator extends Tag {

	Visual primaryVis;
	Visual secondVis;

	public static Action action;
	public static ActionIndicator instance;

	public ActionIndicator() {
		super( 0 );

		instance = this;

		setSize( SIZE, SIZE );
		visible = false;
	}
	
	@Override
	public GameAction keyAction() {
		return SPDAction.TAG_ACTION;
	}
	
	@Override
	public void destroy() {
		super.destroy();
		instance = null;
	}
	
	@Override
	protected synchronized void layout() {
		super.layout();
		
		if (primaryVis != null){
			if (!flipped)   primaryVis.x = x + (SIZE - primaryVis.width()) / 2f + 1;
			else            primaryVis.x = x + width - (SIZE + primaryVis.width()) / 2f - 1;
			primaryVis.y = y + (height - primaryVis.height()) / 2f;
			PixelScene.align(primaryVis);
			if (secondVis != null){
				if (secondVis.width() > 16) secondVis.x = primaryVis.center().x - secondVis.width()/2f;
				else                        secondVis.x = primaryVis.center().x + 8 - secondVis.width();
				if (secondVis instanceof BitmapText){
					//need a special case here for text unfortunately
					secondVis.y = primaryVis.center().y + 8 - ((BitmapText) secondVis).baseLine();
				} else {
					secondVis.y = primaryVis.center().y + 8 - secondVis.height();
				}
				PixelScene.align(secondVis);
			}
		}
	}
	
	private boolean needsRefresh = false;
	
	@Override
	public void update() {
		super.update();

		synchronized (ActionIndicator.class) {
			if (!visible && action != null) {
				visible = true;
				needsRefresh = true;
				flash();
			} else {
				visible = action != null;
			}

			if (needsRefresh) {
				if (primaryVis != null) {
					primaryVis.destroy();
					primaryVis.killAndErase();
					primaryVis = null;
				}
				if (secondVis != null) {
					secondVis.destroy();
					secondVis.killAndErase();
					secondVis = null;
				}
				if (action != null) {
					primaryVis = action.primaryVisual();
					add(primaryVis);

					secondVis = action.secondaryVisual();
					if (secondVis != null) {
						add(secondVis);
					}

					setColor(action.indicatorColor());
				}

				layout();
				needsRefresh = false;
			}

			//multiplayer fork (coop33, W9): on the guest the puppet
			//hero's ready flag never moves; dim on player 2's busy
			//flag instead, as BusyIndicator does (coop32)
			boolean coopReady = CoopSession.puppetMode
					? !CoopSession.guestBusy() : Dungeon.hero.ready;
			if (!coopReady) {
				if (primaryVis != null) primaryVis.alpha(0.5f);
				if (secondVis != null) secondVis.alpha(0.5f);
			} else {
				if (primaryVis != null) primaryVis.alpha(1f);
				if (secondVis != null) secondVis.alpha(1f);
			}
		}

	}

	@Override
	protected void onPointerDown() {
		if (action != null && Dungeon.hero.ready) brightnessWithColor(1.5f);
	}

	@Override
	protected void onPointerUp() {
		if (action != null && Dungeon.hero.ready) brightnessWithColor(1f);
	}

	@Override
	protected void onClick() {
		super.onClick();
		if (action != null && (Dungeon.hero.ready || CoopSession.inputOpenInAnyHeroState())) {
			//multiplayer fork (coop33, W10): in a session a fitted
			//activation becomes a hero order, run at the hero's input
			//point (see CoopSession.submitHeroAbility; the guest keeps
			//blocking there). Actions that manipulate actor time or
			//are item use stay blocked (CoopSession.blockAbilityUse).
			if (CoopSession.active) {
				final Action a = action;
				//coop35 run 3: on the guest the button is player 2's own
				//ability (a display proxy): its click sends his intent
				if (a instanceof CoopSession.GuestAllyAction) {
					a.doAction();
					return;
				}
				if (a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Berserk
						|| a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Momentum
						|| a instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation
						|| a instanceof com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon.Charger) {
					CoopSession.submitHeroAbility(() -> {
						//the indicator may have moved on while the
						//order waited (buff detached, stacks spent)
						if (ActionIndicator.action == a) a.doAction();
					});
				} else {
					CoopSession.blockAbilityUse();
				}
				return;
			}
			action.doAction();
		}
	}

	@Override
	protected String hoverText() {
		String text = (action == null ? null : action.actionName());
		if (text != null){
			return Messages.titleCase(text);
		} else {
			return null;
		}
	}

	public static void setAction(Action action){
		//multiplayer fork (coop35, W6): this indicator is the LOCAL
		//hero's. Player 2's own hero-target buffs (his Berserk, Momentum,
		//Preparation, Champion charger: targeted at his sheet) would
		//otherwise put his ability on player 1's button on the host, and
		//a click would run it as player 1's ability
		if (action instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff
				&& ((com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff) action).target != null
				&& ((com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff) action).target
					!= CoopSession.realHero()
				&& (((com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff) action).target instanceof com.shatteredpixel.shatteredpixeldungeon.coop.CoopAllyHero
					|| ((com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff) action).target instanceof com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly)){
			//coop35 run 3: recorded as player 2's own action instead; the
			//host's deltas carry it to his button on the guest
			CoopSession.noteAllyAction(action);
			return;
		}
		//coop35 run 3: on the guest this button is player 2's. The
		//puppets' restored buffs (player 1's Berserk, ...) must never
		//put player 1's ability on it; only the host-sent proxy shows
		if (CoopSession.puppetMode && !(action instanceof CoopSession.GuestAllyAction)){
			return;
		}
		synchronized (ActionIndicator.class) {
			ActionIndicator.action = action;
			refresh();
		}
	}

	public static void clearAction(){
		clearAction(null);
	}

	public static void clearAction(Action action){
		//multiplayer fork (coop35 run 3): player 2's recorded action
		CoopSession.clearAllyAction(action);
		//on the guest only the host's deltas clear player 2's proxy
		if (CoopSession.puppetMode && ActionIndicator.action instanceof CoopSession.GuestAllyAction
				&& !(action instanceof CoopSession.GuestAllyAction)){
			return;
		}
		synchronized (ActionIndicator.class) {
			if (action == null || ActionIndicator.action == action) {
				ActionIndicator.action = null;
			}
		}
	}

	public static void refresh(){
		synchronized (ActionIndicator.class) {
			if (instance != null) {
				instance.needsRefresh = true;
			}
		}
	}

	public interface Action {

		String actionName();

		default int actionIcon(){
			return HeroIcon.NONE;
		}

		//usually just a static icon, unless overridden
		default Visual primaryVisual(){
			return new HeroIcon(this);
		}

		//a smaller visual on the bottom-right, usually a tiny icon or bitmap text
		default Visual secondaryVisual(){
			return null; //no second visual by default
		}

		int indicatorColor();

		void doAction();

	}

}
