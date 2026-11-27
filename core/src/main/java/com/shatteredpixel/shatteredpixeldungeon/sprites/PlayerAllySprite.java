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
import com.watabou.noosa.Camera;
import com.watabou.noosa.TextureFilm;
import com.watabou.utils.PointF;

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

	private static String allySpritesheet() {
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
		texture( allySpritesheet() );
		updateArmor();
	}

	public void updateArmor() {
		TextureFilm film = new TextureFilm(HeroSprite.tiers(), 0, FRAME_WIDTH, FRAME_HEIGHT);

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
