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

package com.shatteredpixel.shatteredpixeldungeon.sprites;

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession;
import com.watabou.noosa.Camera;
import com.watabou.noosa.TextureFilm;
import com.watabou.utils.PointF;
import com.watabou.utils.RectF;

//Sprite for player 2's character: a real hero-class appearance, deliberately
//a different class from the hero's so the two are easy to tell apart.
//Modelled on MirrorSprite, but safe to link to a non-hero character.
public class PlayerAllySprite extends MobSprite {

	private static final int FRAME_WIDTH	= 12;
	private static final int FRAME_HEIGHT	= 15;

	public PlayerAllySprite() {
		super();

		texture( allySpritesheet() );
		updateArmor();
		idle();
	}

	//multiplayer fork (coop38 W6): the Hero sheet whose gear this sprite
	//shows: player 2's own (the host's live sheet; the guest's synced display
	//copy, resent whenever his gear changes). Session only; null otherwise
	private com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero ownerSheet() {
		if (!CoopSession.active || !(ch instanceof PlayerAlly)) return null;
		if (CoopSession.isGuest()) {
			com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero g = CoopSession.guestSheet();
			if (g != null) return g;
		}
		return ((PlayerAlly) ch).sheet();
	}

	//coop38 (W6): his armor's appearance tier (Hero.tier, the value
	//HeroSprite.updateArmor reads for the hero). Before coop38 this sprite
	//always used row 0 (no armor), whatever he wore. Offline: 0, unchanged
	private int appearanceTier() {
		com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero s = ownerSheet();
		if (s == null) return 0;
		try {
			return s.tier();
		} catch (RuntimeException e) {
			return 0;
		}
	}

	private String allySpritesheet() {
		//coop38 (W6): in a session, his sheet's class once his class init ran
		//(the static pick below can be stale or unset on either screen)
		com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero s = ownerSheet();
		if (s != null && CoopSession.hasClassTalents(s)) {
			return s.heroClass.spritesheet();
		}
		//multiplayer fork (phase 2): use player 2's picked class once chosen,
		//otherwise fall back to a class the hero isn't, for readability
		if (PlayerAlly.chosenClass != null) {
			return PlayerAlly.chosenClass.spritesheet();
		}
		HeroClass heroClass = Dungeon.hero != null ? Dungeon.hero.heroClass : HeroClass.WARRIOR;
		return (heroClass == HeroClass.WARRIOR ? HeroClass.MAGE : HeroClass.WARRIOR).spritesheet();
	}

	@Override
	public void link(Char ch) {
		super.link(ch);
		//refresh the appearance now that we know the hero's class for sure
		refreshAppearance();
	}

	//re-applies the current appearance, e.g. right after player 2 picks a class
	public void refreshAppearance() {
		//coop33 (W7, the startup sprite dump): Image.texture() resets
		//the frame to the WHOLE texture (RectF 0,0,1,1), and
		//updateArmor() only builds new Animation objects, it never
		//plays one. So after every refresh (link() on each scene
		//build: game open, floor change, save load, snapshot load;
		//and the class pick) this sprite drew its entire class
		//spritesheet, a grid of hero frames, until the old idle
		//animation (1 frame per second) next advanced a frame and
		//set a real one: the ~1 second "grid of hero sprites".
		//Fix: carry the running animation over onto the new objects
		//WITHOUT restarting it (same frame index, timer, finished
		//flag) and set its current frame right away. Not restarting
		//matters: replaying a finished attack (attack(cell, callback)
		//leaves curAnim == attack, finished) would fire onComplete a
		//second time -> a duplicate ch.onAttackComplete() on the host.
		Animation prev = curAnim;
		int which = 0;
		if (prev != null) {
			if (prev == run) which = 1;
			else if (prev == attack) which = 2;
			else if (prev == zap) which = 3;
			else if (prev == operate) which = 4;
			else if (prev == die) which = 5;
		}
		texture( allySpritesheet() );
		updateArmor();
		appliedLook = lookKey();
		Animation next;
		switch (which) {
			case 1: next = run; break;
			case 2: next = attack; break;
			case 3: next = zap; break;
			case 4: next = operate; break;
			case 5: next = die; break;
			default: next = idle; break;
		}
		if (ch != null && CoopSession.isDownedBody( ch )) {
			//coop34 (W5): a downed player 2 keeps the knocked-down pose
			coopShowDowned();
		} else if (prev == null || which == 0) {
			//nothing (or idle) was running: plain idle, frame set by play()
			play( idle, true );
		} else {
			curAnim = next;
			if (curFrame >= next.frames.length) curFrame = next.frames.length - 1;
			if (curFrame < 0) curFrame = 0;
			frame( next.frames[curFrame] );
		}
	}

	public void updateArmor() {
		TextureFilm film = new TextureFilm(HeroSprite.tiers(), appearanceTier(), FRAME_WIDTH, FRAME_HEIGHT);

		idle = new Animation(1, true);
		idle.frames(film, 0, 0, 0, 1, 0, 0, 1, 1);

		run = new Animation(20, true);
		run.frames(film, 2, 3, 4, 5, 6, 7);

		die = new Animation(20, false);
		die.frames(film, 0);

		attack = new Animation(15, false);
		attack.frames(film, 13, 14, 15, 0);

		zap = attack.clone();
		operate = attack.clone();

		//coop34 (W5): the knocked-down pose, the hero sheet's lying frame
		//(the last frame of HeroSprite's die animation). This sprite's
		//own die animation is a single standing frame, unchanged
		downedFrame = film.get(11);
	}

	private RectF downedFrame;

	//coop38 (W6): the class sheet + armor tier last applied. HeroSprite is
	//refreshed by the equip paths (updateArmorSprite) on the host only; the
	//guest learns of his gear only through sheet resends, and a kit grant or
	//class pick changes it too. So in a session the sprite re-checks its look
	//every frame (a string compare) and refreshes when it changed, on both
	//screens. Offline: never runs
	private String appliedLook = null;

	private String lookKey() {
		return allySpritesheet() + "#" + appearanceTier();
	}

	@Override
	public void update() {
		super.update();
		if (CoopSession.active && ch != null && parent != null) {
			if (!lookKey().equals(appliedLook)) refreshAppearance();
		}
	}

	@Override
	protected RectF coopDownedFrame() {
		return downedFrame != null ? downedFrame : super.coopDownedFrame();
	}

	@Override
	public void place(int cell) {
		super.place(cell);
		if (ch instanceof PlayerAlly && ((PlayerAlly) ch).isControlled()) {
			Camera.main.panFollow(this, 5f);
		}
	}

	@Override
	public void move(int from, int to) {
		super.move(from, to);
		if (ch instanceof PlayerAlly && ((PlayerAlly) ch).isControlled()) {
			Camera.main.panFollow(this, 20f);
		}
	}

	@Override
	public void bloodBurstA(PointF from, int damage) {
		//does nothing, same as hero sprites
	}
}
