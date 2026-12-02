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

import com.shatteredpixel.shatteredpixeldungeon.QuickSlot;
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroSubClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs.PlayerAlly;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;

//multiplayer fork (coop35): player 2's character sheet.
//
//Player 2's body on the map is PlayerAlly (an allied Mob, scheduled by
//the Actor system like any mob). Everything that makes a character a
//PLAYER in vanilla lives on Hero: belongings (backpack + equipped
//slots), class, subclass, talents, armor ability, level, exp, STR, HT
//growth, and every stat formula that reads them. Rather than re-
//implementing all of that on a Mob, player 2 owns one of these: a real
//Hero instance that is never added to the actor list and never acts.
//
//  - Buffs DELEGATE to the body: buff()/buffs()/add()/remove() read and
//    write the PlayerAlly's buff set, and a buff attached to the sheet
//    is retargeted onto the body (it acts on the body's clock and shows
//    on the body's sprite). So Hero formulas that read buffs (rings,
//    momentum, haste, ...) see player 2's own buffs, and items that buff
//    "the hero" buff player 2's body.
//  - Time DELEGATES to the body: spend()/spendAndNext()/next()/busy()
//    land on the PlayerAlly's clock (see CoopSession's ally item path).
//  - HP/pos/sprite/fieldOfView are synced from the body before any
//    delegated computation or item action (syncFromBody) and copied
//    back afterwards (syncToBody).
//
//Host: bound to its body (body != null). Guest: a display copy rebuilt
//from the host's bundle, unbound (its own empty buff set, never acts),
//used only to show player 2's inventory/level in the guest's UI.
public class CoopAllyHero extends Hero {

	//not saved: re-bound by PlayerAlly on construction/restore
	private transient PlayerAlly body = null;

	//player 2's own quickslot bar (Dungeon.quickslot is player 1's)
	public final QuickSlot quickslot = new QuickSlot();

	//set by busy() during an item action: the action went asynchronous
	//(an animation / projectile is in flight and will charge on landing)
	private transient volatile boolean asyncPending = false;
	//set by spend(): the action charged time
	private transient volatile boolean charged = false;

	public CoopAllyHero() {
		super();
		padTalentTiers();
	}

	//coop35 crashfix: INVARIANT: a sheet's talents list always holds
	//Talent.MAX_TALENT_TIERS tier maps (empty is fine), from construction
	//on. Vanilla only builds that list in class init (HeroClass.initHero ->
	//Talent.initClassTalents), which a real hero gets in Dungeon.init before
	//anything can store it. Player 2's sheet gets its class init much later
	//(CoopSession.ensureAllyKit, host, once a class is picked), but his body
	//is stored with every level save from depth 1 on, and offline the kit is
	//never given at all: Talent.storeTalentsInBundle's talents.get(i) then
	//threw on the empty list. The Talent init methods pad with the same
	//while-size loop, so class init over these pre-padded maps fills them in
	//place and never adds tiers.
	private void padTalentTiers() {
		while (talents.size() < Talent.MAX_TALENT_TIERS) {
			talents.add(new LinkedHashMap<>());
		}
	}

	//coop35 crashfix: a classless sheet's talent structure: every tier
	//empty, no metamorphosis replacements. A classless sheet still carries
	//Hero's field default heroClass (ROGUE), so a store/restore round trip
	//(Talent.restoreTalentsFromBundle -> initClassTalents(ROGUE)) fills it
	//with Rogue talents, which the later class init would ADD to instead of
	//replace (initClassTalents only puts). Called before the kit's class
	//init and after restoring a sheet whose kit was not given yet.
	public void resetClassTalents() {
		talents.clear();
		metamorphedTalents.clear();
		padTalentTiers();
	}

	//coop35 crashfix: the invariant, re-asserted on both bundle paths (a
	//no-op unless something replaced or trimmed the public talents list),
	//so a store or restore can never see fewer than MAX_TALENT_TIERS tiers
	@Override
	public void storeInBundle(com.watabou.utils.Bundle bundle) {
		padTalentTiers();
		super.storeInBundle(bundle);
	}

	@Override
	public void restoreFromBundle(com.watabou.utils.Bundle bundle) {
		padTalentTiers();
		super.restoreFromBundle(bundle);
	}

	public void bind(PlayerAlly ally) {
		body = ally;
	}

	public PlayerAlly body() {
		return body;
	}

	private boolean bound() {
		return body != null;
	}

	//***
	// sync with the body
	//***

	//what the sheet held at the last syncFromBody: syncToBody applies
	//only what changed ON THE SHEET since (a heal written to hero.HP, a
	//teleport written to hero.pos). Damage is delegated to the body
	//directly (damage()), so it is never double counted.
	private transient int hpAtSync = -1;
	private transient int posAtSync = -1;

	public synchronized void syncFromBody() {
		if (!bound()) return;
		//coop35 run 2: fold in what changed ON THE SHEET since the last
		//sync first (a Regeneration tick or a hero-target buff's heal
		//acting between player 2's turns writes the sheet's HP). Without
		//this, the next stat read's sync would silently discard it.
		syncToBody();
		pos = body.pos;
		HP = body.HP;
		hpAtSync = HP;
		posAtSync = pos;
		sprite = body.sprite;
		fieldOfView = body.fieldOfView;
		paralysed = body.paralysed;
		alignment = body.alignment;
		//coop35 run 4: run 3 moved the Invisibility/Levitation/Roots field
		//writes onto the body; mirror them so sheet-side reads (Dagger's
		//rooted check, flying for pits and terrain, invisible for talents)
		//see player 2's real state. Read-only mirrors, like paralysed
		rooted = body.rooted;
		flying = body.flying;
		invisible = body.invisible;
	}

	//copies sheet-side changes (healing, teleports, HT growth) back
	public synchronized void syncToBody() {
		if (!bound()) return;
		if (posAtSync >= 0 && pos != posAtSync && pos >= 0) {
			body.pos = pos;
		}
		body.HT = HT;
		//(run 2: never onto a dead or downed body: a sheet-side heal must
		//not stand a downed player 2 back up; only a revive does that)
		if (hpAtSync >= 0 && HP != hpAtSync && body.isAlive() && !body.isDowned()) {
			body.HP = Math.max(1, Math.min(HT, body.HP + (HP - hpAtSync)));
		}
		if (body.HP > HT) body.HP = HT;
		//the sheet now mirrors the body again
		HP = body.HP;
		hpAtSync = HP;
		pos = body.pos;
		posAtSync = pos;
	}

	//the sheet answers to the body's actor id: buffs and effects that
	//record "who" by id (Charm.object, mob targets) then name the body,
	//which is the character that exists on the map
	//coop35 run 4: Hero.attackTarget is set only by the hero's own attack
	//action (and by shoot, which a throw runs on this sheet). Player 2's
	//melee strike is his BODY's attack, so the sheet's field is null there
	//and the dagger family's surprise damage (Dagger, Dirk, AssassinsBlade,
	//Kunai, ThrowingKnife read it in damageRoll) never applied to him. Fall
	//back to his body's current attack target
	@Override
	public Char attackTarget() {
		Char t = super.attackTarget();
		if (t == null && body != null) t = body.coopTargetEnemy();
		return t;
	}

	@Override
	public int id() {
		if (bound()) return body.id();
		return super.id();
	}

	//Buffs whose code requires a Hero target ((Hero) target casts:
	//Berserk, the Duelist's weapon Charger, the warrior's seal shield,
	//combo, momentum, preparation, ...): kept targeted at THIS sheet
	//(a Hero) while still stored in, and shown on, the body's buff set.
	//Every other buff is retargeted to the body (its target.pos /
	//target.sprite / target.damage are then the body's, live).
	//coop35 run 2: after a restore, the body's bundle re-attached every
	//buff to the BODY (Char.restoreFromBundle), including the hero-only
	//ones above, whose (Hero) target casts would then throw on the
	//PlayerAlly. Point those back at this sheet (still stored in, and
	//shown on, the body's set). Host only (bound).
	public void retargetHeroBuffs() {
		if (!bound()) return;
		for (Buff b : body.buffs()) {
			if (keepsHeroTarget(b)) b.target = this;
			//run 3: a restoring buff (Berserk, Momentum) calls setAction
			//before it has a target, so the indicator's ownership guard
			//can't tell it is player 2's: it lands on the LOCAL button.
			//Take it back off and record it as his (CoopSession)
			if (b instanceof com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action
					&& com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.action == b) {
				com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.clearAction(
						(com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action) b);
				CoopSession.noteAllyAction((com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator.Action) b);
			}
		}
	}

	//coop35 run 2: player 2's Hero.live(): the hero's always-on
	//Regeneration and Hunger, given once (they are saved with the body
	//from then on). Before coop35 player 2 was a mob with neither; with a
	//real stat block and food in his own pack he needs both (decisions
	//list). Host only (bound).
	public void ensureLife() {
		if (!bound()) return;
		if (body.buff(com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Regeneration.class) == null) {
			Buff.affect(this, com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Regeneration.class);
		}
		if (body.buff(com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Hunger.class) == null) {
			Buff.affect(this, com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Hunger.class);
		}
	}

	//coop38 (W2): the sheet is never on the actor list, so a buff that
	//ever lands in its OWN set (Char.buffs field) or in the body's set
	//without being scheduled would never act: a wand/artifact/ring/class
	//armor charger frozen forever. By construction neither should happen
	//on the host (add() forwards to the body, Char.add / Actor.add(Char)
	//schedule the body's buffs), so this is an idempotent backstop, run at
	//the top of each of player 2's turns (PlayerAlly.act, host session):
	//strays in the sheet's own set move to the body, and every hero-target
	//buff in the body's set is scheduled (Actor.add is a no-op for one
	//already scheduled, so nothing is ever double-ticked)
	public void coopEnsureBuffsScheduled() {
		if (!bound()) return;
		for (Buff b : super.buffs()) {
			super.remove(b);
			add(b);
		}
		if (!com.shatteredpixel.shatteredpixeldungeon.actors.Actor.chars().contains(body)) return;
		for (Buff b : body.buffs()) {
			if (keepsHeroTarget(b)) com.shatteredpixel.shatteredpixeldungeon.actors.Actor.add(b);
		}
	}

	public static boolean keepsHeroTarget(Buff buff) {
		String n = buff.getClass().getName();
		return buff instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Berserk
				|| buff instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Combo
				|| buff instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Momentum
				|| buff instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Preparation
				|| buff instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Regeneration
				|| buff instanceof com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Hunger
				|| buff instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.Artifact.ArtifactBuff
				|| buff instanceof com.shatteredpixel.shatteredpixeldungeon.items.wands.Wand.Charger
				|| n.startsWith("com.shatteredpixel.shatteredpixeldungeon.items.weapon.melee.MeleeWeapon$")
				|| n.startsWith("com.shatteredpixel.shatteredpixeldungeon.items.BrokenSeal$")
				|| n.startsWith("com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent$")
				|| n.startsWith("com.shatteredpixel.shatteredpixeldungeon.items.weapon.Weapon$")
				|| n.startsWith("com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.")
				|| n.startsWith("com.shatteredpixel.shatteredpixeldungeon.items.potions.elixirs.ElixirOfMight$")
				|| n.startsWith("com.shatteredpixel.shatteredpixeldungeon.actors.buffs.PrismaticGuard");
	}

	//after a bundle restore: the sheet's HT is authoritative (level
	//growth), the body's HP is its own (saved with the body)
	public void syncToBodyStats() {
		if (!bound()) return;
		body.HT = HT;
		if (body.HP > HT) body.HP = HT;
	}

	//Hero.earnExp (the vanilla XP curve, HT growth, heal-on-level,
	//attack/defense skill growth, level cap Bless, artifact/talent exp
	//hooks on player 2's own belongings and buffs) WITHOUT the hero's
	//"Player 1 reached level N" presentation: that block only runs with
	//a sprite, so the sprite is withheld for the call and PlayerAlly
	//posts player 2's own line instead
	public void earnExpQuiet(int exp, Class source) {
		com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite s = sprite;
		sprite = null;
		try {
			super.earnExp(exp, source);
		} finally {
			sprite = s;
		}
	}

	//***
	// item action bookkeeping (CoopSession.runAllyItemAction)
	//***

	public void resetActionFlags() {
		asyncPending = false;
		charged = false;
	}

	public boolean actionCharged() {
		return charged;
	}

	public boolean actionAsync() {
		return asyncPending;
	}

	//***
	// buffs: delegated to the body
	//***

	@Override
	public synchronized LinkedHashSet<Buff> buffs() {
		if (bound()) return body.buffs();
		return super.buffs();
	}

	@Override
	public synchronized <T extends Buff> HashSet<T> buffs(Class<T> c) {
		if (bound()) return body.buffs(c);
		return super.buffs(c);
	}

	@Override
	public synchronized <T extends Buff> T buff(Class<T> c) {
		if (bound()) return body.buff(c);
		return super.buff(c);
	}

	@Override
	public synchronized boolean isCharmedBy(Char ch) {
		if (bound()) return body.isCharmedBy(ch);
		return super.isCharmedBy(ch);
	}

	@Override
	public boolean add(Buff buff) {
		if (bound()) {
			//Buff.attachTo set target = this sheet; the buff lives in
			//the body's set (acts on the actor clock, shows on the
			//body's sprite and HUD). Hero-only buffs keep the sheet as
			//their target (see keepsHeroTarget)
			if (!keepsHeroTarget(buff)) buff.target = body;
			return body.add(buff);
		}
		return super.add(buff);
	}

	@Override
	public boolean remove(Buff buff) {
		if (bound()) return body.remove(buff);
		return super.remove(buff);
	}

	//***
	// life: delegated to the body
	//***

	@Override
	public boolean isAlive() {
		if (bound()) return body.isAlive();
		return HP > 0;
	}

	@Override
	public void damage(int dmg, Object src) {
		if (bound()) {
			body.damage(dmg, src);
			//mirror the body WITHOUT leaving a sheet-side delta for the
			//next sync to fold in (that would apply this damage twice)
			synchronized (this) {
				HP = body.HP;
				hpAtSync = HP;
			}
			return;
		}
		super.damage(dmg, src);
	}

	@Override
	public void die(Object cause) {
		if (bound()) {
			body.die(cause);
			return;
		}
	}

	//run 3: a move of "the hero" (teleport appear(), knockback, ...) is
	//his BODY's move: doors, previous position and sprite belong to the
	//character on the map. The sheet then mirrors the body.
	@Override
	public void move(int step, boolean travelling) {
		if (bound()) {
			syncToBody();
			body.move(step, travelling);
			synchronized (this) {
				pos = body.pos;
				posAtSync = pos;
			}
			return;
		}
		super.move(step, travelling);
	}

	@Override
	public boolean act() {
		//never scheduled; defensive
		return true;
	}

	//***
	// time: delegated to the body's clock
	//***

	@Override
	public void spend(float time) {
		//run 4: a non-positive spend is vanilla's "this costs no time"
		//idiom (WndTradeItem.sell's hero.spend(-hero.cooldown()), reached
		//by Alchemize's sell): applied to his clock as vanilla would, but
		//not an action charge, so a zero-time action still releases him
		if (time > 0) charged = true;
		if (bound()) body.coopSpendFromSheet(time);
	}

	@Override
	public void spendConstant(float time) {
		if (time > 0) charged = true; //run 4: as spend
		if (bound()) body.coopSpendFromSheet(time);
	}

	//run 4: the sheet is never on the actor list, so Actor.cooldown()
	//(time - now) would read -now: vanilla's spend(-cooldown()) refund
	//would then charge his body ~now turns. His cooldown is his body's
	//run 4: the guest's display copy (unbound: no body, so no buffs) gets
	//the Divine Inspiration boosted tiers from the host's sheet payload
	private transient boolean[] guestBoost = null;

	public void coopSetGuestBoost(boolean[] tiers) {
		guestBoost = tiers;
	}

	//run 4: Hero.bonusTalentPoints, answered from guestBoost on the
	//unbound display copy (same gating as vanilla); the host's bound
	//sheet reads the real tracker through its body, unchanged
	@Override
	public int bonusTalentPoints(int tier) {
		if (bound() || guestBoost == null) return super.bonusTalentPoints(tier);
		if (lvl < (Talent.tierLevelThresholds[tier]-1)
				|| (tier == 3 && subClass == HeroSubClass.NONE)
				|| (tier == 4 && armorAbility == null)) {
			return 0;
		}
		return (tier >= 0 && tier < guestBoost.length && guestBoost[tier]) ? 2 : 0;
	}

	@Override
	public float cooldown() {
		if (bound()) return body.cooldown();
		return super.cooldown();
	}

	@Override
	public void spendAndNext(float time) {
		busy();
		spend(time);
		next();
	}

	@Override
	public void spendAndNextConstant(float time) {
		busy();
		spendConstant(time);
		next();
	}

	@Override
	public void spendAndNextOutsideAction(float time) {
		//pickups: always charged to player 2's clock, never released here
		charged = true;
		if (bound()) body.coopSpendFromSheet(time);
	}

	@Override
	public void busy() {
		asyncPending = true;
	}

	@Override
	public void next() {
		//the action is over: release player 2's park (CoopSession)
		if (bound()) CoopSession.allyItemActionReleased(body);
	}

	@Override
	public void interrupt() {
		//no hero action to cancel; player 2's orders are the body's
		if (bound()) body.clearOrders();
	}

	@Override
	public String name() {
		if (bound()) return body.name();
		return super.name();
	}
}
