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

package com.shatteredpixel.shatteredpixeldungeon.actors.mobs.npcs;

import com.shatteredpixel.shatteredpixeldungeon.Assets;
import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Hunger;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopAllyHero;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.items.armor.glyphs.Viscosity;
import com.shatteredpixel.shatteredpixeldungeon.items.keys.CrystalKey;
import com.shatteredpixel.shatteredpixeldungeon.items.keys.GoldenKey;
import com.shatteredpixel.shatteredpixeldungeon.items.keys.IronKey;
import com.shatteredpixel.shatteredpixeldungeon.items.keys.Key;
import com.shatteredpixel.shatteredpixeldungeon.items.keys.WornKey;
import com.shatteredpixel.shatteredpixeldungeon.items.rings.RingOfWealth;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Wraith;
import com.shatteredpixel.shatteredpixeldungeon.effects.CellEmitter;
import com.shatteredpixel.shatteredpixeldungeon.effects.Speck;
import com.shatteredpixel.shatteredpixeldungeon.journal.Notes;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.levels.Terrain;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.PlayerAllySprite;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.watabou.noosa.Camera;
import com.watabou.noosa.audio.Sample;
import com.watabou.utils.Bundle;
import com.watabou.utils.PathFinder;
import com.watabou.utils.Random;

//Phase 2 of the multiplayer fork: a second, player-controllable character.
//It is an allied mob (not a second Dungeon.hero), driven by orders the player
//queues for it. Control can be toggled between the hero and this character;
//whoever is controlled parks in act() waiting for input, exactly like the hero
//does, while the uncontrolled character simply holds its position.
public class PlayerAlly extends DirectableAlly {

	{
		spriteClass = PlayerAllySprite.class;

		HP = HT = 20;
		defenseSkill = 5;

		alignment = Char.Alignment.ALLY;
		intelligentAlly = true;
		state = PASSIVE;

		//actPriority is inherited from DirectableAlly: MOB_PRIO + 1, before other mobs
	}

	//***
	// coop35: player 2's character sheet (see coop/CoopAllyHero). His
	// belongings, class, subclass, talents, level, exp, STR and HT live
	// on a Hero instance that never acts; every combat stat is the
	// hero's own formula evaluated on that sheet (synced from this body
	// first), replacing the coop33 placeholders (20 HP, 2-6, 10, 5).
	//***

	private final CoopAllyHero sheet = new CoopAllyHero();
	{
		//host / offline: the live sheet, delegating to this body. The
		//co-op guest's copy is display-only (never bound: its buffs and
		//passives stay inert on the sheet itself)
		if (!CoopSession.isGuest()) sheet.bind(this);
		//a fresh body carries a fresh lvl-1 sheet's HT (20, as before)
		HP = HT = sheet.HT;
	}

	//whether the sheet has received its class's starting kit. Saved, so
	//the kit is given exactly once per run (first session scene with a
	//class picked, see CoopSession.ensureAllyKit)
	private boolean kitGiven = false;
	private static final String COOP_SHEET = "coop_sheet";
	private static final String COOP_KIT = "coop_kit";
	private static final String COOP_QS = "coop_qs";

	public CoopAllyHero sheet() {
		return sheet;
	}

	public boolean kitGiven() {
		return kitGiven;
	}

	public void markKitGiven() {
		kitGiven = true;
	}

	//coop38 (W5): CoopSession.repairAllyKit only (a kit marked given on a
	//sheet whose class init never ran)
	public void coopClearKitGiven() {
		kitGiven = false;
	}

	//time an item action / pickup charged to the sheet (CoopAllyHero.spend):
	//lands on this body's clock, exactly where vanilla's hero.spend lands
	public void coopSpendFromSheet(float time) {
		spend(time);
	}

	@Override
	public int damageRoll() {
		sheet.syncFromBody();
		return sheet.damageRoll();
	}

	@Override
	public int attackSkill(Char target) {
		sheet.syncFromBody();
		return sheet.attackSkill(target);
	}

	@Override
	public int defenseSkill(Char enemy) {
		sheet.syncFromBody();
		return sheet.defenseSkill(enemy);
	}

	@Override
	public int drRoll() {
		sheet.syncFromBody();
		return sheet.drRoll();
	}

	@Override
	public int attackProc(Char enemy, int damage) {
		sheet.syncFromBody();
		int dmg = sheet.attackProc(enemy, damage);
		//weapon procs may heal the attacker (vampiric etc.) on the sheet
		sheet.syncToBody();
		return dmg;
	}

	@Override
	public int defenseProc(Char enemy, int damage) {
		sheet.syncFromBody();
		int dmg = sheet.defenseProc(enemy, damage);
		sheet.syncToBody();
		//the Mob side of defenseProc (aggro bookkeeping is for enemies;
		//Char.defenseProc already ran inside the sheet's chain)
		return dmg;
	}

	@Override
	public float speed() {
		sheet.syncFromBody();
		return sheet.speed();
	}

	@Override
	public float attackDelay() {
		sheet.syncFromBody();
		return sheet.attackDelay();
	}

	@Override
	protected boolean canAttack(Char enemy) {
		sheet.syncFromBody();
		return sheet.canAttack(enemy);
	}

	//coop35 (W5/W1, run 2): the info window (either screen) shows player
	//2's real level, class, subclass and gear. On the guest the sheet is
	//the host's last synced copy (CoopSession.guestSheet)
	@Override
	public String description() {
		StringBuilder sb = new StringBuilder(super.description());
		CoopAllyHero s = CoopSession.isGuest() ? CoopSession.guestSheet() : sheet;
		if (s == null) s = sheet;
		sb.append("\n\nLevel ").append(s.lvl);
		if (s.heroClass != null && kitGiven) sb.append(' ').append(s.heroClass.title());
		if (s.subClass != null && s.subClass != com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroSubClass.NONE) {
			sb.append(" (").append(s.subClass.title()).append(')');
		}
		sb.append(", ").append(s.exp).append('/').append(s.maxExp()).append(" XP.");
		if (s.belongings.weapon != null) sb.append("\nWeapon: ").append(s.belongings.weapon.name());
		if (s.belongings.armor != null) sb.append("\nArmor: ").append(s.belongings.armor.name());
		return sb.toString();
	}

	@Override
	public String defenseVerb() {
		return sheet.defenseVerb();
	}

	//glyph levels (AntiMagic, Brimstone, ...) are read off the defender:
	//player 2's own armor
	@Override
	public int glyphLevel(Class<? extends com.shatteredpixel.shatteredpixeldungeon.items.armor.Armor.Glyph> cls) {
		return sheet.glyphLevel(cls);
	}

	//***
	// coop35 (W2): player 2's item action in flight. Set when the ally's
	// input point consumes an ITEM order (CoopSession.allyInputPoint),
	// cleared when the action releases him (the sheet's next(), an
	// operate animation's completion, or a zero-time/refused action).
	// While set the ally is parked (act returns false), counts as
	// committed for the metronome gate, and is never woken by input.
	//***
	private volatile boolean itemInFlight = false;

	public boolean itemInFlight() {
		return itemInFlight;
	}

	public void beginItemAction() {
		clearOrders();
		itemInFlight = true;
	}

	public void endItemAction() {
		//coop36 (W1): the action charged its time at this release, but the
		//world has not metered that time yet: player 2 stays committed
		//until his next turn comes around (act clears it), as a walk's
		//last step does. Before coop36 he went uncommitted at the release,
		//so player 1's next step parked with player 2's throw tick still
		//unmetered (it ran only when player 2 queued again)
		//(run 2: only when the action charged time: consumed at his input
		//point with cooldown 0, so a positive cooldown is its charge; a
		//refused / zero-time action leaves nothing to meter)
		if (itemInFlight && CoopSession.active && cooldown() > 0) itemMetering = true;
		itemInFlight = false;
	}

	//coop36 (W1): see endItemAction. Read by isCommitted only; never by
	//wakeParty (the ally is not parked while it is set)
	private volatile boolean itemMetering = false;

	@Override
	public void onOperateComplete() {
		//an item action's operate animation (reading, applying, ...):
		//vanilla's hero ends the action here (Hero.onOperateComplete ->
		//next()); for player 2 that is the item-action release
		if (itemInFlight) {
			CoopSession.allyItemActionReleased(this);
			return;
		}
		super.onOperateComplete();
	}

	//coop35 (W5): the killer's XP. Mob.die credits player 2 instead of
	//the hero when player 2 dealt the kill (CoopSession.allyGetsKillCredit)
	public void earnExp(int exp, Class source) {
		sheet.syncFromBody();
		int oldLvl = sheet.lvl;
		sheet.earnExpQuiet(exp, source);
		sheet.syncToBody();
		if (sheet.lvl > oldLvl) {
			//the hero's level-up line and effect, credited to player 2
			if (sprite != null) {
				GLog.newLine();
				GLog.p(Messages.get(PlayerAlly.class, "coop_new_level", CoopSession.playerName(true), sheet.lvl));
				sprite.showStatus(com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite.POSITIVE,
						Messages.get(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero.class, "level_up"));
				Sample.INSTANCE.play(Assets.Sounds.LEVELUP);
			}
		}
	}

	//***
	// coop34 (W5): downed state (online co-op, downed/revive option on).
	// A downed player 2 stays in level.mobs as its own body: HP 0 (so
	// isAlive() is false: enemies ignore it, the hero's commitment gate
	// counts it as committed like a dead partner), no orders, no acting,
	// carried across floors by holdAllies like any DirectableAlly, saved
	// with the level, and sent to the guest in snapshots plus the delta
	// "down" section. A revive (CoopSession.revive) clears it.
	//***

	private static final String COOP_DOWNED = "coop_downed";
	private volatile boolean downed = false;

	public boolean isDowned() {
		return downed;
	}

	public void setDowned(boolean value) {
		downed = value;
	}

	//host: the downing itself (CoopSession.tryDownAlly): every order and
	//in-flight flag goes, exactly as a death clears them
	public void enterDowned() {
		downed = true;
		HP = 0;
		targetCell = -1;
		targetEnemy = null;
		waitQueued = false;
		awaitingInput = false;
		interactKind = INTERACT_NONE;
		interactTarget = null;
		attackInFlight = false;
		clearRequested = false;
	}

	@Override
	public void storeInBundle(Bundle bundle) {
		super.storeInBundle(bundle);
		//only while downed: every other save/snapshot is unchanged
		if (downed) bundle.put(COOP_DOWNED, true);
		//coop35: player 2's sheet (inventory, level, class, talents) rides
		//in the body's bundle, so it travels with every save, floor change
		//and floor snapshot exactly as the body does. Item bundles record
		//their quickslot position against Dungeon.quickslot, so player 2's
		//own quickslot bar stands in for the duration.
		//(run 2: stored WITHOUT swapping Dungeon.quickslot, which this
		//store can run off-thread for a floor snapshot; his quickslot bar
		//rides beside the sheet as item refs instead)
		Bundle sb = new Bundle();
		sheet.storeInBundle(sb);
		sb.put(COOP_QS, CoopSession.allyQuickslotRefs(sheet));
		bundle.put(COOP_SHEET, sb);
		if (kitGiven) bundle.put(COOP_KIT, true);
	}

	@Override
	public void restoreFromBundle(Bundle bundle) {
		super.restoreFromBundle(bundle);
		downed = bundle.getBoolean(COOP_DOWNED);
		kitGiven = bundle.getBoolean(COOP_KIT);
		//coop35 run 2: the body's restore attached every buff to the body,
		//hero-only ones included; point those back at the sheet
		sheet.retargetHeroBuffs();
		//coop35: after the body's own buffs (the vanilla Hero order:
		//Char buffs first, then belongings re-activate their passives).
		//Absent in pre-coop35 saves: a fresh lvl-1 sheet (kit given later).
		if (bundle.contains(COOP_SHEET)) {
			Bundle sb = bundle.getBundle(COOP_SHEET);
			sheet.restoreFromBundle(sb);
			//coop35 crashfix: no kit yet = still classless; drop the
			//default-ROGUE talents the restore just built (see
			//CoopAllyHero.resetClassTalents)
			if (!kitGiven) sheet.resetClassTalents();
			//coop36 (W4): the lost-inventory lock lives on the sheet's
			//belongings (LostInventory.owner); re-assert it from the restored
			//buff, whatever order the body and sheet restores ran in
			sheet.belongings.lostInventory(buff(com.shatteredpixel.shatteredpixeldungeon.actors.buffs.LostInventory.class) != null);
			CoopSession.applyAllyQuickslotRefs(sheet, sb.contains(COOP_QS) ? sb.getStringArray(COOP_QS) : null);
			sheet.syncToBodyStats();
			//the class pick is session-static (not saved); the sheet
			//remembers it once the kit was given
			if (kitGiven && chosenClass == null) chosenClass = sheet.heroClass;
		}
	}

	@Override
	public void die(Object cause) {
		//coop35 (W4): the holder's death trigger resolves FIRST: an ankh
		//in player 2's OWN inventory saves him exactly as the hero's ankh
		//saves the hero (CoopSession.allyAnkhSaves). Saved = no downing,
		//no death. Consumed or absent: the coop34 flow below.
		if (CoopSession.allyAnkhSaves(this, cause)) {
			return;
		}
		//coop34 (W5): with the downed/revive option on and player 1 alive,
		//player 2 is downed instead of dying (see CoopSession.tryDownAlly)
		if (CoopSession.tryDownAlly(this, cause)) {
			return;
		}
		if (controlled) {
			setControlled(false);
		}
		deadThisRun = true;
		targetCell = -1;
		targetEnemy = null;
		waitQueued = false;
		awaitingInput = false;
		interactKind = INTERACT_NONE;
		attackInFlight = false;
		//coop33 run 4 (F6): a death not dealt by a character (a trap,
		//a haunted chest's curse, fire, poison, ...) never reaches
		//Char.attack's "<mob> killed Player 2..." line, so player 2 died
		//silently. Name it here. Char-sourced deaths are left to
		//Char.attack's line (no double line); a character's non-attack
		//damage (an ability) stays silent, a recorded gap. Host only:
		//the line is forwarded to the guest like every log line.
		if (CoopSession.active && CoopSession.isHost() && !(cause instanceof Char)) {
			GLog.n(Messages.get(PlayerAlly.class, "coop_died", CoopSession.playerName(true)));
		}
		downed = false;
		super.die(cause);
		//coop34 (W5): player 2 died for good while player 1 lay downed:
		//no revive is possible any more, so the run ends now (the hero's
		//deferred death runs: ankh, game over, rankings)
		CoopSession.onAllyDied(cause);
	}

	//***
	// Control state. There is exactly one player ally per run, so this is static.
	// `controlled` is a session-level toggle and is not saved; control always
	// starts with the hero when a run is loaded.
	//***

	//volatile as these are written on the render thread and read on the actor thread
	private static volatile boolean controlled = false;
	private static volatile boolean deadThisRun = false;

	//player 2's picked class, appearance-only for now. Null until the player
	//picks one (the sprite then falls back to a class the hero isn't).
	//Also not saved, same as the control toggle above.
	public static HeroClass chosenClass = null;
	//whether this run has already been offered the class-choice window
	public static boolean classChoiceOffered = false;

	//coop33 run 4 (F3): the death latch is per run, so it travels in the
	//save bundle (Dungeon.saveGame writes it only when set, so saves
	//without a player 2 death are unchanged; Dungeon.loadGame restores
	//it in a session). Run 3 cleared it on every session load, which
	//resurrected player 2 when loading a save made after they died.
	public static boolean deathLatched() {
		return deadThisRun;
	}

	public static void restoreDeathLatch(boolean dead) {
		deadThisRun = dead;
	}

	public static void resetForNewRun() {
		controlled = false;
		deadThisRun = false;
		chosenClass = null;
		classChoiceOffered = false;
	}

	public static PlayerAlly findAlly() {
		if (Dungeon.level == null) return null;
		for (Mob m : Dungeon.level.mobs) {
			if (m instanceof PlayerAlly) {
				return (PlayerAlly) m;
			}
		}
		return null;
	}

	public boolean isControlled() {
		return controlled;
	}

	public static boolean allyAwaitingInput() {
		PlayerAlly ally = findAlly();
		return ally != null && controlled && ally.awaitingInput && ally.isAlive();
	}

	//true whenever player 2's character is the controlled one, even while it
	//is mid-order. Input routing uses this so the controlled character is the
	//single driver: orders given mid-order replace the in-progress one.
	public static boolean allyControlled() {
		PlayerAlly ally = findAlly();
		return ally != null && controlled && ally.isAlive();
	}

	//multiplayer fork: force the control flag on and (re)attach the
	//camera to this scene's ally sprite; returns true when the
	//camera was attached. setControlled is a toggle and does
	//nothing when the flag already has the requested value, but
	//the flag is a static that survives scene changes on the
	//guest (its scenes are built from snapshots and never pass a
	//new-run reset), while the ally's sprite is recreated with
	//every scene. A guest that changed floors or rejoined
	//therefore kept the flag but lost the camera binding, and
	//its view stayed centered on the hero. The session calls
	//this on every guest scene instead of the toggle.
	public static boolean bindControl() {
		controlled = true;
		PlayerAlly ally = findAlly();
		if (ally != null && ally.sprite != null) {
			Camera.main.panFollow(ally.sprite, 5f);
			return true;
		}
		return false;
	}

	public static void setControlled(boolean value) {
		if (controlled == value) return;
		controlled = value;

		PlayerAlly ally = findAlly();
		if (value) {
			//the hero hands over control, so cancel anything it had queued:
			//an auto-walk or action in progress would fight player 2's orders
			if (Dungeon.hero != null) {
				Dungeon.hero.interrupt();
				//release the hero's input park. The actor thread sleeps on
				//the parked hero and the render thread only wakes it once
				//Actor.current is null, which only next() achieves. Without
				//this the ally's turns never arrive and the game freezes.
				Dungeon.hero.next();
			}
			GLog.i(Messages.get(PlayerAlly.class, "control_on"));
			//camera follows the ally from the moment it parks for input (see act),
			//or immediately if it happens to be parked already
			if (ally != null && ally.awaitingInput && ally.sprite != null) {
				Camera.main.panFollow(ally.sprite, 5f);
			}
		} else {
			GLog.i(Messages.get(PlayerAlly.class, "control_off"));
			if (ally != null) {
				//drop any order player 2's character still had queued, so it
				//doesn't wander off on its own once control leaves it
				ally.clearOrders();
				//if the ally is parked waiting for input, release it so it goes
				//back to holding position instead of soft-locking the game
				if (ally.awaitingInput) ally.next();
				if (Dungeon.hero != null && Dungeon.hero.sprite != null) {
					Camera.main.panFollow(Dungeon.hero.sprite, 5f);
				}
			}
		}

		//the view belongs to the newly controlled character right away.
		//Full fog redraw, not just the area around the new viewer: the old
		//viewer's lit area may be far away and has to go dark again.
		if (Dungeon.level != null && Dungeon.hero != null) {
			Dungeon.observe();
			GameScene.updateFog();
			if (value && ally != null) {
				ally.lastVisionPos = ally.pos;
			}
		}
	}

	//coop33 (W1): the control flag is a static that survived both a
	//save load (only Dungeon.init resets it) and the end of a guest
	//session (bindControl sets it, nothing cleared it). A host whose
	//flag was left on made Dungeon.viewer() player 2's character and
	//sent player 1's movement and wait keys down the ally branches.
	//The session forces it to its role's value at every scene and
	//clears it when a session ends; no toggle side effects.
	public static void forceControlFlag(boolean value) {
		controlled = value;
	}

	public static void toggleControl() {
		PlayerAlly ally = findAlly();
		if (ally == null || !ally.isAlive()) return;
		setControlled(!controlled);
	}

	//***
	// Queued orders. Written on the render thread (input), read on the actor
	// thread (act), hence volatile, mirroring how Hero.curAction is shared.
	//***

	private volatile int targetCell = -1;
	private volatile Char targetEnemy = null;

	//coop35 run 4: the enemy his current order targets (null = none);
	//read by the metamorphosed Shield of Light passive
	public Char coopTargetEnemy() {
		Char t = targetEnemy;
		return (t != null && t.isAlive()) ? t : null;
	}
	private volatile boolean waitQueued = false;
	private volatile boolean awaitingInput = false;

	//position the game's field of view was last refreshed from, while this
	//character is the viewer (see Dungeon.viewer)
	private int lastVisionPos = -1;

	//while controlled, the game's field of view belongs to this character:
	//refresh it as it moves, the same upkeep the hero gets on his turns
	private void refreshVision() {
		if (controlled && isAlive() && Dungeon.level != null) {
			lastVisionPos = pos;
			Dungeon.observe();
		}
	}

	public boolean isAwaitingInput() {
		return awaitingInput;
	}

	public void queueWait() {
		clearRequested = false;
		waitQueued = true;
		targetCell = -1;
		targetEnemy = null;
		interactKind = INTERACT_NONE;
	}

	//drops any queued order without spending a turn
	public void clearOrders() {
		targetCell = -1;
		targetEnemy = null;
		waitQueued = false;
		interactKind = INTERACT_NONE;
	}

	//***
	// coop33 (W2): click-to-interact, mirroring Hero.handle's action set.
	// A cell order may carry an interaction to perform when the walk
	// gets there; targetCell stays the order's cell, so every existing
	// reader (hasOrders, the readout, the commitment gate) sees an
	// interaction order exactly like a move order.
	//***

	public static final int INTERACT_NONE = 0;
	public static final int INTERACT_PICKUP = 1;  //plain heap: pick up on arrival
	public static final int INTERACT_CHEST = 2;   //chest / locked / crystal chest / tomb / skeleton / remains: open from adjacent or on it
	public static final int INTERACT_UNLOCK = 3;  //locked / crystal door, locked exit: unlock from adjacent
	public static final int INTERACT_NPC = 4;     //an NPC: interact from adjacent instead of pathing onto it
	//coop34 (W3): stairs / level transitions: walk there, then take the
	//whole party to the next floor (CoopSession.allyActivateTransition)
	public static final int INTERACT_TRANSITION = 5;
	//coop34 (W5): a downed partner's body: revive from within 1 tile
	public static final int INTERACT_REVIVE = 6;
	private volatile int interactKind = INTERACT_NONE;
	private volatile Char interactTarget = null;

	public int interactKind() {
		return interactKind;
	}

	//coop33 (W5): true from the moment doAttack launches an animated
	//attack until onAttackComplete resolves it. Between those two
	//points the ally has no order fields set, yet its swing is real
	//engine time in flight: the commitment check (isCommitted) and the
	//readout pricing both read this, so player 2's swing is no longer
	//invisible time.
	private volatile boolean attackInFlight = false;

	public boolean attackInFlight() {
		return attackInFlight;
	}

	//coop33 (W5): the ally's commitment fact for the session gate: an
	//order in its fields, or an attack swing still resolving
	public boolean isCommitted() {
		//coop35: an item action in flight is real engine time too
		//coop36 (W1): and a released item action still being metered
		if (clearRequested) return attackInFlight || itemInFlight || itemMetering;
		return hasOrders() || attackInFlight || itemInFlight || itemMetering;
	}

	//coop33 (W5b): player 2's X button. Set from the net reader
	//thread; honored by act() at its next step boundary (the top of
	//act), so the order fields are never yanked out from under a
	//step in progress. Any new order supersedes the request.
	private volatile boolean clearRequested = false;

	public void requestClear() {
		clearRequested = true;
	}

	public boolean clearIsRequested() {
		return clearRequested;
	}

	@Override
	public void onAttackComplete() {
		try {
			if (CoopSession.active) CoopSession.beginAllyAction();
			super.onAttackComplete();
		} finally {
			if (CoopSession.active) CoopSession.endAllyAction();
			attackInFlight = false;
		}
	}

	//coop33 (W2): time charged by hero-side pickup code while this
	//character is the one acting (Hero.spendAndNextOutsideAction
	//redirects it here, see CoopSession.allyActing). Spent by the
	//ally itself right after the pickup returns, so the charge lands
	//on player 2's clock, not player 1's.
	private static float pendingActingCharge = 0;

	public static void chargeActing(float time) {
		pendingActingCharge += time;
	}

	private float takeActingCharge() {
		float t = pendingActingCharge;
		pendingActingCharge = 0;
		return t;
	}

	//multiplayer fork (phase 3): true while this character still has an
	//order to carry out, used by the co-op harness to detect settling
	public boolean hasOrders() {
		return targetCell != -1 || targetEnemy != null || waitQueued;
	}

	//multiplayer fork (phase 3): the in-flight order's destination
	//cell (the enemy's position for an attack order), or -1 when
	//there is none. Used by the co-op queue readout's tick
	//accounting.
	public int inFlightTargetCell() {
		if (targetEnemy != null) return targetEnemy.pos;
		return targetCell;
	}

	public boolean inFlightIsAttack() {
		return targetEnemy != null;
	}

	public boolean waitIsQueued() {
		return waitQueued;
	}

	private void setCellOrder(int cell, int kind, Char target) {
		clearRequested = false;
		targetEnemy = null;
		waitQueued = false;
		interactTarget = target;
		interactKind = kind;
		targetCell = cell;
	}

	//the ally's equivalent of Hero.handle: converts a clicked cell into an order
	public boolean handleCell(int cell) {
		if (cell == -1 || !isAlive()) {
			return false;
		}

		//coop33 (W1/W3): blockingCharAt is exactly Actor.findChar
		//offline; in a session it skips the hero (player co-occupancy),
		//so a tap on player 1's cell is an ordinary order for that
		//cell and never targets player 1
		Char ch = CoopSession.blockingCharAt(this, cell);
		Heap heap = Dungeon.level.heaps.get(cell);

		//coop34 (W5): a tap on the downed hero's body is a revive order
		//(the hero is never a blocking char for player 2, so this is
		//checked before anything else resolves the cell)
		if (CoopSession.active && CoopSession.downedHeroAt(cell)) {
			setCellOrder(cell, INTERACT_REVIVE, Dungeon.hero);
			return true;
		}

		//coop34 (W3): stairs, with Hero.handle's own conditions for a
		//LvlTransition (no visible enemies unless it is your own cell, an
		//unlocked level, no plant on the cell, the depth-26+ rule).
		//Checked before the own-cell branch, as Hero.handle checks the
		//transition for cell == pos too (tapping the stairs you stand on)
		//(a character on the cell, or a heap Hero.handle would take
		//first, keeps precedence exactly as in Hero.handle)
		boolean heapFirst = heap != null && (visibleEnemies.isEmpty() || cell == pos
				|| (heap.type != Heap.Type.HEAP && heap.type != Heap.Type.FOR_SALE));
		if (CoopSession.active && Dungeon.level.getTransition(cell) != null
				&& (ch == null || ch == this)
				&& !heapFirst
				&& (visibleEnemies.isEmpty() || cell == pos)
				&& !Dungeon.level.locked
				&& !Dungeon.level.plants.containsKey(cell)
				&& (Dungeon.depth < 26 || Dungeon.level.getTransition(cell).type
					== com.shatteredpixel.shatteredpixeldungeon.levels.features.LevelTransition.Type.REGULAR_ENTRANCE)) {
			setCellOrder(cell, INTERACT_TRANSITION, null);
			return true;
		}

		if (cell == pos) {
			//vanilla: a tap on your own cell picks up what is there
			if (CoopSession.active && heap != null && heap.type == Heap.Type.HEAP && !heap.isEmpty()) {
				setCellOrder(cell, INTERACT_PICKUP, null);
				return true;
			}
			queueWait();
			return true;
		}

		if (ch != null && ch != this && ch.alignment == Alignment.ENEMY) {
			clearRequested = false;
			targetEnemy = ch;
			targetCell = -1;
			waitQueued = false;
			interactKind = INTERACT_NONE;
			return true;
		}

		if (!CoopSession.active) {
			//offline (phase 2 local play): unchanged
			setCellOrder(cell, INTERACT_NONE, null);
			return true;
		}

		//coop33 (W2): the hero's click-to-interact set, in Hero.handle's
		//order of precedence (alchemy, mining, shops and level
		//transitions are hero-only; see the W2 table in the report)
		if (ch instanceof NPC && ch.alignment != Alignment.ENEMY
				&& (fieldOfView == null || fieldOfView[cell] || Char.hasProp(ch, Property.OBJECT))) {
			setCellOrder(cell, INTERACT_NPC, ch);
		} else if (ch instanceof com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mimic
				&& ch.alignment == Alignment.NEUTRAL && ((Mob) ch).heroShouldInteract()
				&& (fieldOfView == null || fieldOfView[cell])) {
			//coop36 (W5 F2a): a hidden mimic ("chest"): Hero.handle makes
			//this tap an Interact (heroShouldInteract), whose Mimic.interact
			//springs it. Before coop36 player 2's tap was a plain move that
			//stopped beside it: he could never trigger it, and the hero's
			//interact path refused him (c != Dungeon.hero). Same order shape
			//as an NPC: walk into reach, then performInteraction springs it
			setCellOrder(cell, INTERACT_NPC, ch);
		} else if (heap != null && heap.type != Heap.Type.HEAP && heap.type != Heap.Type.FOR_SALE) {
			//chests and similar open even with enemies near (Hero.handle)
			setCellOrder(cell, INTERACT_CHEST, null);
		} else if (heap != null && heap.type == Heap.Type.HEAP && visibleEnemies.isEmpty()) {
			//"moving to an item doesn't auto-pickup when enemies are near"
			setCellOrder(cell, INTERACT_PICKUP, null);
		} else if (Dungeon.level.map[cell] == Terrain.LOCKED_DOOR
				|| Dungeon.level.map[cell] == Terrain.CRYSTAL_DOOR
				|| Dungeon.level.map[cell] == Terrain.LOCKED_EXIT) {
			setCellOrder(cell, INTERACT_UNLOCK, null);
		} else {
			//a move. Also used for cells occupied by the hero (co-
			//occupancy) or another ally: pathfinding stops as close as
			//it can get.
			setCellOrder(cell, INTERACT_NONE, null);
		}
		return true;
	}

	//the ally's equivalent of the hero's damageInterrupt + interrupt():
	//an attack on this character cancels its queued move, so the player
	//can react instead of watching player 2 walk on through an ambush.
	//Attack orders are never cancelled, same as the hero's attack action
	//surviving a hit. Called from Char.hit on every attack attempt
	//(landed or whiffed, exactly like the hero) and from damage() below.
	public void interruptMove() {
		//multiplayer fork: this is player 2's interrupt funnel. Its
		//only callers are the simulation (Char.hit's attack attempts
		//and damage() below), so noting the session here catches
		//exactly the game's own interrupt mechanics for this
		//character, nothing input-originated.
		//coop36 (W3): the move this interrupt cuts (attack orders survive)
		CoopSession.noteInterrupt(targetCell != -1);
		//multiplayer fork (phase 3): in a session this character is
		//queue-driven on both clients even though control is never
		//toggled to it, so the cancel applies there too, identically
		//on both clients
		if ((controlled || CoopSession.active) && targetCell != -1) {
			targetCell = -1;
		}
	}

	@Override
	public void damage(int dmg, Object src) {
		//coop34 (W5): a downed body takes nothing and fires no interrupt
		//(interruptMove would clear player 1's queue every tick)
		if (downed) return;
		//coop35 run 3: Hero.damage parity. Hero.damage never runs for
		//player 2 (his sheet delegates damage here), so its player-only
		//steps are mirrored here, in its order, for his own buffs (they
		//live on this body) and talents (his sheet):
		//  - time stasis immunity
		if (buff(com.shatteredpixel.shatteredpixeldungeon.items.artifacts.TimekeepersHourglass.timeStasis.class) != null
				|| buff(com.shatteredpixel.shatteredpixeldungeon.actors.buffs.TimeStasis.class) != null) {
			return;
		}
		//  - pain wakes him from drowsiness
		if (buff(com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Drowsy.class) != null) {
			com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff.detach(this, com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Drowsy.class);
			GLog.w(CoopSession.attributed(true, Messages.get(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero.class, "pain_resist")));
		}
		float damage = dmg;
		//  - non-character damage: Endure, the Challenge arena, Meditate
		//    (character damage was already reduced on the attack path)
		if (!(src instanceof Char)) {
			com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.warrior.Endure.EndureTracker endure =
					buff(com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.warrior.Endure.EndureTracker.class);
			if (endure != null) {
				damage = endure.adjustDamageTaken(dmg);
			}
			if (buff(com.shatteredpixel.shatteredpixeldungeon.items.scrolls.exotic.ScrollOfChallenge.ChallengeArena.class) != null) {
				damage *= 0.67f;
			}
			if (buff(com.shatteredpixel.shatteredpixeldungeon.actors.buffs.MonkEnergy.MonkAbility.Meditate.MeditateResistance.class) != null) {
				damage *= 0.2f;
			}
		}
		//  - Iron Stomach while eating
		if (buff(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent.WarriorFoodImmunity.class) != null) {
			int pts = sheet.pointsInTalent(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent.IRON_STOMACH);
			if (pts == 1)       damage /= 4f;
			else if (pts == 2)  damage = 0;
		}
		dmg = Math.round(damage);
		//coop35 (W5, run 2): Hero.damage's Ring of Tenacity reduction, for
		//player 2's own ring (its buff lives on this body)
		if (dmg > 0) {
			dmg = (int)Math.ceil(dmg * com.shatteredpixel.shatteredpixeldungeon.items.rings.RingOfTenacity.effectiveDamageMultiplier(this));
		}
		int preHP = HP + shielding();
		if (src instanceof Hunger) preHP -= shielding();
		super.damage(dmg, src);
		//  - the Duelist's Challenge counts the damage he actually took
		int postHP = HP + shielding();
		if (src instanceof Hunger) postHP -= shielding();
		if (preHP - postHP > 0) {
			com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.duelist.Challenge.DuelParticipant duel =
					buff(com.shatteredpixel.shatteredpixeldungeon.actors.hero.abilities.duelist.Challenge.DuelParticipant.class);
			if (duel != null) duel.addDamage(preHP - postHP);
		}
		//damage from non-attack sources (fire, traps, and so on) also
		//interrupts, with the same exceptions Hero.damage makes
		if (!(src instanceof Hunger || src instanceof Viscosity.DeferedDamage)) {
			interruptMove();
		}
	}

	//coop35 run 3: Hero.isAlive's Deathless Fury, for player 2. A berserker
	//at 0 HP whose rage can carry him (Berserk.berserking starts it with the
	//talent) stays alive while the rage shield lasts; Berserk.act then
	//kills him through his sheet (die -> this body's die: ankh, downed,
	//death) when it runs out. Cached like Hero's, as isAlive is read while
	//drawing. A downed body keeps its coop34 semantics untouched.
	private transient com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Berserk coopBerserk;

	@Override
	public boolean isAlive() {
		if (HP <= 0 && !deathMarked && !downed && sheet != null) {
			if (coopBerserk == null || coopBerserk.target == null) {
				coopBerserk = buff(com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Berserk.class);
			}
			return coopBerserk != null && coopBerserk.berserking();
		}
		coopBerserk = null;
		return super.isAlive();
	}

	//enemies this character could see as of its last turn, used to spot
	//newly-seen enemies the way Hero.checkVisibleMobs does
	private java.util.ArrayList<Mob> visibleEnemies = new java.util.ArrayList<>();

	@Override
	protected boolean act() {

		//coop36 (W1): this character's turn came around, so the time its
		//last released item action charged has been metered out
		itemMetering = false;

		//coop34 (W5): a downed player 2 does nothing: holds a tick at a
		//time (never parks: the living player must keep moving). Outside a
		//downed-enabled session the flag can't be honored (a save loaded
		//offline) and no revive is possible: the deferred real death runs
		//(never a resurrection, owner rule C1).
		if (downed) {
			if (!CoopSession.downedActive()) {
				CoopSession.downedFlagUnhonorable(this);
				return true;
			} else {
				awaitingInput = false;
				spend(TICK);
				return true;
			}
		}

		//coop33 run 4 (F2): an attack swing is still animating. act()
		//DOES run again mid-swing: every routed input wakes the party
		//(CoopSession.wakeParty → next()). Feeding or stepping now would
		//replace the swing's animation, which then never completes, and
		//the attack would be lost (no damage, no attackDelay). So park,
		//touching nothing (flag kept, nothing fed, isCommitted stays
		//true), until onAttackComplete resolves it and its next()
		//releases us. A flag whose animation is no longer running
		//(replaced, or the sprite left the scene) is stale: drop it and
		//act normally, so it can never wedge the session.
		if (attackInFlight) {
			if (CoopSession.active && sprite != null && sprite.attackAnimating()) {
				return false;
			}
			attackInFlight = false;
		}

		//coop35 (W2): an item action is running for player 2 (render
		//thread, his sheet as the user): stay parked until it releases
		//us, exactly as the hero stays parked through a W10 activation
		if (itemInFlight) {
			if (CoopSession.active) {
				awaitingInput = false;
				return false;
			}
			itemInFlight = false;
		}

		//coop35: keep the sheet's view of the body fresh each turn, and
		//hand out the class starting kit once (host, class picked)
		sheet.syncFromBody();
		//coop38 (W5): a kit marked given on a classless sheet is re-granted
		if (CoopSession.active && CoopSession.isHost()) CoopSession.repairAllyKit(this);
		if (CoopSession.active && CoopSession.isHost() && !kitGiven && chosenClass != null) {
			CoopSession.ensureAllyKit(this);
		}
		//coop38 (W2): his sheet's time-driven buffs stay scheduled
		if (CoopSession.active && CoopSession.isHost()) {
			sheet.coopEnsureBuffsScheduled();
		}

		//same FOV upkeep Char.act performs, so our pathfinding works
		if (fieldOfView == null || fieldOfView.length != Dungeon.level.length()) {
			fieldOfView = new boolean[Dungeon.level.length()];
		}
		Dungeon.level.updateFieldOfView(this, fieldOfView);

		//mirror Hero.checkVisibleMobs: a newly-seen enemy interrupts a
		//queued move, so the player can react to what this character just
		//saw. Tracked every turn (even uncontrolled) so the comparison is
		//never stale, but only the controlled character's queue is cut
		//(in an online session this character is always the driven one,
		//so its queue is cut there too, identically on both clients).
		boolean newEnemy = false;
		java.util.ArrayList<Mob> visible = new java.util.ArrayList<>();
		for (Mob m : Dungeon.level.mobs.toArray(new Mob[0])) {
			if (m.isAlive() && fieldOfView[m.pos] && m.alignment == Alignment.ENEMY) {
				visible.add(m);
				if (!visibleEnemies.contains(m)) {
					newEnemy = true;
				}
			}
		}
		visibleEnemies = visible;
		if (newEnemy && (controlled || CoopSession.active) && targetCell != -1) {
			targetCell = -1;
			//multiplayer fork: this branch bypasses interruptMove(),
			//so note the session's new-enemy interrupt here too
			//(coop36 W3: it just cut player 2's move order)
			CoopSession.noteInterrupt(true);
		}

		awaitingInput = false;
		//(coop33 run 4: the attackInFlight handling moved to the top of
		//act(); the run-3 premise that act() can't re-run mid-swing was
		//false)
		if (clearRequested) {
			//coop33 (W5b): the X button, at this step boundary
			clearRequested = false;
			clearOrders();
		}

		if (paralysed > 0) {
			spend(TICK);
			return true;
		}

		//multiplayer fork (coop25): the step gate, the hero's
		//mirror. With an order in flight this act() call would
		//execute its next step; with none, it would feed or park
		//below. Either way, if the hero has nothing queued or in
		//flight, time must pause: park here, order fields kept,
		//so an in-flight order suspends at its step boundary and
		//resumes when the hero queues again.
		if (CoopSession.active && !CoopSession.partnerCommitted(false)
				//coop34 (W3): activating a floor change costs no time
				&& !CoopSession.allyFloorChangeReady(this)) {
			awaitingInput = true;
			if (CoopSession.isGuest() && sprite != null) {
				Camera.main.panFollow(sprite, 5f);
			}
			return false;
		}

		//multiplayer fork (phase 3): in an online session this
		//character is fed by player 2's queue at the same point local
		//play parks it for input, so the order sections run in a
		//loop: when no order is in flight, a session feeds the next
		//queued order and loops back to execute a step of it, or
		//parks (freezing time for everyone) if the queue is empty.
		//In local play the loop never repeats: it breaks straight to
		//the park/hold tail below, exactly as before.
		boolean fedFromQueue = false;
		while (true) {

			if (waitQueued) {
				waitQueued = false;
				spend(TICK);
				return true;
			}

			//attack order: move toward the enemy until in reach, then hit it
			Char enemy = targetEnemy;
			if (enemy != null && (!enemy.isAlive() || enemy == this)) {
				targetEnemy = null;
				enemy = null;
			}
			if (enemy != null) {
				this.enemy = enemy; //Mob.onAttackComplete strikes this field
				if (canAttack(enemy)) {
					//one click, one attack, like the hero's attack action: the
					//order is consumed as the attack launches, so the player
					//re-evaluates after each exchange instead of player 2
					//fighting to the death on a single click
					targetEnemy = null;
					//coop33 (W5): an animated swing is in flight until
					//onAttackComplete; an unanimated one resolved
					//inside doAttack (returns true)
					attackInFlight = CoopSession.active;
					boolean resolved;
					try {
						if (CoopSession.active) CoopSession.beginAllyAction();
						resolved = doAttack(enemy);
					} finally {
						if (CoopSession.active) CoopSession.endAllyAction();
					}
					if (resolved) attackInFlight = false;
					return resolved;
				} else {
					int oldPos = pos;
					if (getCloser(enemy.pos)) {
						spend(1 / speed());
						boolean moved = moveSprite(oldPos, pos);
						refreshVision();
						return moved;
					} else {
						//can't get closer: the order ends, exactly
						//like the hero's attack action giving up
						//when it cannot close, and like this
						//character's own move branch below. Holding
						//the order here instead wedged sessions:
						//the character counted as having an action
						//in flight forever, standing still and
						//burning ticks, whenever the target was
						//unreachable or the only path ran through
						//the hero's body (every 1-wide corridor).
						targetEnemy = null;
						if (fedFromQueue) {
							//coop31: the order fed in this very
							//call never started: say so (see
							//CoopSession.noteFedFizzle)
							CoopSession.noteFedFizzle(false);
						}
						spend(TICK);
						return true;
					}
				}
			}

			//move order: one step per turn, like the hero's move action
			if (targetCell != -1) {
				//coop33 (W2): an interaction order performs its
				//interaction once in reach, instead of stepping onto
				//the cell (chests are passable: the old walk-on bug)
				int kind = interactKind;
				//coop34 (W3): standing inside the tapped transition: take
				//the party there (zero time, like the hero's actTransition)
				if (kind == INTERACT_TRANSITION && CoopSession.transitionReadyAt(this, targetCell)) {
					int cell = targetCell;
					clearOrders();
					if (CoopSession.allyActivateTransition(this, cell)) {
						//the scene is switching: park, as the hero's
						//actTransition does (returns false, spends nothing)
						return false;
					}
					//refused (rooted, a level-specific refusal such as the
					//surface without the amulet): the order is over
					continue;
				}
				if (kind == INTERACT_CHEST || kind == INTERACT_UNLOCK || kind == INTERACT_NPC
						|| kind == INTERACT_REVIVE) {
					boolean inReach = Dungeon.level.adjacent(pos, targetCell)
							|| ((kind == INTERACT_CHEST || kind == INTERACT_REVIVE) && pos == targetCell);
					if (kind == INTERACT_REVIVE) {
						//coop34 (W5): the body must still be a downed
						//partner (revived or truly dead since: order over)
						if (!CoopSession.downedHeroAt(targetCell)) {
							clearOrders();
							continue;
						}
					}
					if (kind == INTERACT_NPC) {
						Char t = interactTarget;
						if (t == null || !t.isAlive()) {
							clearOrders();
							continue;
						}
						//the NPC may have moved: follow it
						targetCell = t.pos;
						inReach = Dungeon.level.adjacent(pos, t.pos);
					}
					if (inReach) {
						int cell = targetCell;
						clearOrders();
						float cost;
						try {
							CoopSession.beginAllyAction();
							cost = performInteraction(kind, cell);
						} finally {
							CoopSession.endAllyAction();
						}
						if (cost > 0) {
							spend(cost);
							return true;
						}
						//no time charged (vanilla charges none either,
						//e.g. NPC talk, or a locked chest with no
						//key): the order is done, loop back
						continue;
					}
				}
				if (targetCell == pos) {
					targetCell = -1;
					if (tryPickUp()) {
						//coop33 (W2): the pickup charged its time
						return true;
					}
					//the order is complete without a step: loop back
					//(a session may feed the next order; local play
					//breaks to the tail), instead of falling through
					continue;
				} else {
					int oldPos = pos;
					if (getCloser(targetCell)) {
						spend(1 / speed());
						boolean moved = moveSprite(oldPos, pos);
						refreshVision();
						//(coop34: a transition order activates on the next act,
						//as the hero's does; a revive order never walks onto
						//the cell it targets past the in-reach check)
						if (pos == targetCell && interactKind != INTERACT_CHEST
								&& interactKind != INTERACT_TRANSITION) {
							if (CoopSession.active && interactKind == INTERACT_PICKUP) {
								//coop36 (W1b): the pickup is its own step, as
								//the hero's is (Hero.actPickUp: the arrival
								//step only moves; the NEXT act, with the hero
								//standing on the heap, picks up and charges
								//pickupDelay). The order stays set (pos ==
								//targetCell), so this character's next act
								//takes the targetCell == pos branch above:
								//picked up and charged in that one step,
								//after the arrival step's time was metered.
								//Before coop36 the item went into his pack
								//inside the arrival step, for free, and its
								//charge was only metered afterwards
							} else {
								targetCell = -1;
								tryPickUp();
							}
						}
						return moved;
					} else {
						//path is blocked or the target is unreachable, drop the order
						targetCell = -1;
						if (fedFromQueue) {
							//coop31: fed this call, never started
							CoopSession.noteFedFizzle(false);
						}
						spend(TICK);
						return true;
					}
				}
			}

			//no order in flight: this is the input point
			if (CoopSession.active && !fedFromQueue) {
				fedFromQueue = true;
				int input = CoopSession.allyInputPoint(this);
				if (input == CoopSession.INPUT_FED) {
					//an order was fed: loop back and execute a step
					//of it
					if (hasOrders()) {
						continue;
					}
					return true;
				}
				//park like the controlled ally does, until input
				//releases us: either we have no order yet, or ours
				//is waiting on the both-must-queue gate (the hero
				//has nothing queued or in flight). The camera
				//follows on player 2's own client only.
				awaitingInput = true;
				if (CoopSession.isGuest() && sprite != null) {
					Camera.main.panFollow(sprite, 5f);
				}
				return false;
			}

			break;
		}

		if (controlled) {
			//in case our position changed without a step of ours (a push,
			//a teleport), make sure the view is ours before we park
			if (pos != lastVisionPos) {
				refreshVision();
			}
			//park until the player gives this character an order, exactly how
			//the hero waits: return false without spending any time, input
			//queues an order and calls next() to resume the actor thread
			awaitingInput = true;
			if (sprite != null) {
				Camera.main.panFollow(sprite, 5f);
			}
			return false;
		} else if (CoopSession.active) {
			//coop33 (W2): reached only when an order fed in this very
			//call finished without charging time (a zero-time
			//interaction: NPC talk, a locked chest with no key, an
			//arrival pickup that failed). Vanilla's hero parks at
			//ready() for these, charging nothing; the old fall-through
			//charged player 2 a hold tick. Park exactly as the input
			//point does; the next input wakes us (wakeParty).
			awaitingInput = true;
			if (CoopSession.isGuest() && sprite != null) {
				Camera.main.panFollow(sprite, 5f);
			}
			return false;
		} else {
			//hold position, never block the turn flow
			spend(TICK);
			return true;
		}
	}

	//items the ally walks onto go into the hero's (shared, for now) inventory,
	//using the game's regular pickup logic
	//returns true when time was charged (session pickup)
	private boolean tryPickUp() {
		int kind = interactKind;
		interactKind = INTERACT_NONE;
		interactTarget = null;
		//coop33 (W2): in a session, mirror the hero: a walk that ended
		//on an item picks it up only when the order was a pickup (the
		//hero's tap became a plain Move when enemies were near)
		if (CoopSession.active && kind != INTERACT_PICKUP) return false;
		Heap heap = Dungeon.level.heaps.get(pos);
		if (heap != null && heap.type == Heap.Type.HEAP && !heap.isEmpty()) {
			Item item = heap.peek();
			if (!CoopSession.active) {
				//offline (phase 2 local play): unchanged
				if (item.doPickUp(Dungeon.hero, pos)) {
					heap.pickUp();
				}
				return false;
			}
			//inside the acting block: Heap.pickUp logs the
			//"Player 2 picked up" line (W4) and the pickup's time
			//charge is redirected to this character (W2)
			//coop35 (W1): into player 2's OWN backpack: the hero's pickup
			//code runs with player 2's sheet as the hero (CoopSession.asAlly),
			//so Item.collect, quickslot placeholders and the pickup's time
			//charge (spendAndNextOutsideAction -> this body) are his
			final boolean[] picked = {false};
			CoopSession.asAlly(this, () -> picked[0] = item.doPickUp(sheet, pos));
			try {
				CoopSession.beginAllyAction();
				if (picked[0]) {
					heap.pickUp();
				} else if (!(item instanceof com.shatteredpixel.shatteredpixeldungeon.items.Dewdrop
						|| item instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.TimekeepersHourglass.sandBag
						|| item instanceof com.shatteredpixel.shatteredpixeldungeon.items.artifacts.DriedRose.Petal
						|| item instanceof Key
						//coop33 run 4 (F6): the discarded dwarf token,
						//silent in Hero.logPickUp. (With the mirror used,
						//DwarfToken.doPickUp always succeeds, so this is
						//parity insurance; a token refused for a full pack
						//still logs, exactly as the hero's does.)
						|| (item instanceof com.shatteredpixel.shatteredpixeldungeon.items.quest.DwarfToken
							&& Imp.Quest.mirrorUsed))) {
					//the same item classes Hero.actPickUp stays silent for
					com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero.logCantPickUp(item, true);
				}
			} finally {
				CoopSession.endAllyAction();
			}
			//the pickup's own time (Item.pickupDelay): coop35 charges it
			//straight to this body through the sheet (CoopAllyHero.
			//spendAndNextOutsideAction); the coop33 redirect remains for
			//any hero-side charge made while acting
			float t = takeActingCharge();
			if (t > 0) {
				spend(t);
				return true;
			}
			if (picked[0]) return true;
		}
		return false;
	}

	//coop33 (W2): performs one in-reach interaction for player 2,
	//mirroring the hero's action (Hero.actOpenChest + onOperateComplete,
	//Hero.actUnlock + onOperateComplete, Hero.actInteract). Returns the
	//time to charge, which is the hero's charge for the same action.
	//Host actor thread only, inside a session.
	private float performInteraction(int kind, int cell) {
		if (sprite != null) sprite.turnTo(pos, cell);
		switch (kind) {
			case INTERACT_CHEST: {
				Heap heap = Dungeon.level.heaps.get(cell);
				if (heap == null || heap.type == Heap.Type.HEAP || heap.type == Heap.Type.FOR_SALE) {
					return 0;
				}
				boolean hasKey = true;
				//coop33 run 4 (F6): the skeleton key's replacement
				//tracker (a hero buff) counts every lock opened with a
				//key on this floor, whoever opened it, exactly as
				//Hero.onOperateComplete does; otherwise player 2's
				//openings leave its counts high and excess keys are
				//never discarded. (The cursed key's "distracted" roll is
				//NOT mirrored: it is the hero fumbling with his own
				//cursed artifact; player 2 doesn't use it.)
				com.shatteredpixel.shatteredpixeldungeon.items.artifacts.SkeletonKey.KeyReplacementTracker keyUseTrack = Dungeon.hero == null ? null
						: Dungeon.hero.buff(com.shatteredpixel.shatteredpixeldungeon.items.artifacts.SkeletonKey.KeyReplacementTracker.class);
				if (heap.type == Heap.Type.LOCKED_CHEST) {
					hasKey = Dungeon.branch == 0 && Notes.remove(new GoldenKey(Dungeon.depth));
					if (hasKey && keyUseTrack != null) keyUseTrack.processGoldLockOpened();
				} else if (heap.type == Heap.Type.CRYSTAL_CHEST) {
					hasKey = Dungeon.branch == 0 && Notes.remove(new CrystalKey(Dungeon.depth));
					if (hasKey && keyUseTrack != null) keyUseTrack.processCrystalLockOpened();
				}
				if (!hasKey) {
					GLog.w(CoopSession.attributed(true, Messages.get(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero.class, "locked_chest")));
					return 0;
				}
				switch (heap.type) {
					case TOMB:
						Sample.INSTANCE.play(Assets.Sounds.TOMB);
						break;
					case SKELETON:
					case REMAINS:
						Sample.INSTANCE.play(Assets.Sounds.BONES);
						break;
					default:
						Sample.INSTANCE.play(Assets.Sounds.UNLOCK);
				}
				GameScene.updateKeyDisplay();
				//coop34 (W1): the hero's chest opening plays his operate
				//animation (Hero.actOpenChest); player 2's played none, on
				//either screen. CharSprite.operate forwards it to the guest
				//(noteSpriteOperate); its completion only calls next(),
				//harmless for an actor that isn't the parked one
				if (sprite != null) sprite.operate(cell);
				openHeap(heap);
				return Key.TIME_TO_UNLOCK;
			}
			case INTERACT_UNLOCK: {
				int door = Dungeon.level.map[cell];
				boolean hasKey = false;
				//coop33 run 4 (F6): replacement tracker, as for chests
				com.shatteredpixel.shatteredpixeldungeon.items.artifacts.SkeletonKey.KeyReplacementTracker keyUseTrack = Dungeon.hero == null ? null
						: Dungeon.hero.buff(com.shatteredpixel.shatteredpixeldungeon.items.artifacts.SkeletonKey.KeyReplacementTracker.class);
				if (Dungeon.branch == 0) {
					if (door == Terrain.LOCKED_DOOR) {
						hasKey = Notes.remove(new IronKey(Dungeon.depth));
						if (hasKey) {
							if (keyUseTrack != null) keyUseTrack.processIronLockOpened();
							Level.set(cell, Terrain.DOOR);
						}
					} else if (door == Terrain.CRYSTAL_DOOR) {
						hasKey = Notes.remove(new CrystalKey(Dungeon.depth));
						if (hasKey) {
							if (keyUseTrack != null) keyUseTrack.processCrystalLockOpened();
							Level.set(cell, Terrain.EMPTY);
							Sample.INSTANCE.play(Assets.Sounds.TELEPORT);
							CellEmitter.get(cell).start(Speck.factory(Speck.DISCOVER), 0.025f, 20);
						}
					} else if (door == Terrain.LOCKED_EXIT) {
						hasKey = Notes.remove(new WornKey(Dungeon.depth));
						if (hasKey) Level.set(cell, Terrain.UNLOCKED_EXIT);
					}
				}
				if (!hasKey) {
					GLog.w(CoopSession.attributed(true, Messages.get(com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero.class, "locked_door")));
					return 0;
				}
				Sample.INSTANCE.play(Assets.Sounds.UNLOCK);
				//coop34 (W1): the "doors unlocked by P2 show no animation"
				//report. The hero's unlock plays his operate animation
				//(Hero.actUnlock); player 2's played none on either
				//screen. Forwarded to the guest by CharSprite.operate
				if (sprite != null) sprite.operate(cell);
				GameScene.updateKeyDisplay();
				GameScene.updateMap(cell);
				return Key.TIME_TO_UNLOCK;
			}
			case INTERACT_REVIVE: {
				//coop34 (W5): the chest shape: operate animation, then
				//the chest's cost (Key.TIME_TO_UNLOCK)
				if (!CoopSession.downedHeroAt(cell)) return 0;
				if (sprite != null) sprite.operate(cell);
				CoopSession.revive(Dungeon.hero, this);
				return Key.TIME_TO_UNLOCK;
			}
			case INTERACT_NPC: {
				Char t = Actor.findChar(cell);
				//coop33 run 4 (F4): the Ghost and the Rat King hand a
				//non-hero caller to super.interact, which resolves to
				//Char.interact: the position SWAP. They are the only
				//NPCs in npcs/ that delegate that way (grep
				//"super.interact"); every other quest NPC returns early
				//for a non-hero. Mirror that hero-guard: nothing happens,
				//no swap, no time charged. (Ally NPCs with no interact
				//override, e.g. mirror images, still swap with player 2,
				//as they do with the hero: vanilla ally semantics.)
				if (t instanceof Ghost || t instanceof RatKing) {
					return 0;
				}
				//coop36 (W5 F2a): a hidden mimic springs on player 2 exactly
				//as Mimic.interact springs it on the hero (operate animation,
				//the surprise hit, 1 turn), the turn charged here, in his own
				//step (Mimic.coopSpringFor), never to player 1
				if (t instanceof com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mimic
						&& t.alignment == Alignment.NEUTRAL && t.isAlive() && t.canInteract(this)) {
					if (sprite != null) sprite.operate(cell);
					return ((com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mimic) t).coopSpringFor(this);
				}
				if (t instanceof NPC && t.isAlive() && t.canInteract(this)) {
					//the NPC's own interact, with player 2 as the
					//interacting character (the hero's Interact passes
					//the hero). NPCs whose dialogue/quest is hero-only
					//(they check c != Dungeon.hero) do nothing, as they
					//do for every non-hero; see the W2 table.
					t.interact(this);
					//coop36 (W1c): the sheep's vanilla 1-turn cost (the hero
					//pays it in Sheep.interact), charged to player 2 here
					if (t instanceof Sheep && CoopSession.active) return 1f;
				}
				return 0;
			}
		}
		return 0;
	}

	//Heap.open(Hero), with player 2 as the opener: the tomb's wraiths
	//spawn around player 2 and a haunted heap's curse hits player 2.
	//The Ring of Wealth bonus stays the hero's (it is his ring).
	private void openHeap(Heap heap) {
		switch (heap.type) {
			case TOMB:
				Wraith.spawnAround(pos);
				break;
			case REMAINS:
			case SKELETON:
				CellEmitter.center(heap.pos).start(Speck.factory(Speck.RATTLE), 0.1f, 3);
				break;
			default:
		}
		if (heap.haunted) {
			if (Wraith.spawnAt(heap.pos) == null) {
				damage(HP / 2, heap);
			}
			Sample.INSTANCE.play(Assets.Sounds.CURSED);
		}
		heap.type = Heap.Type.HEAP;
		if (Dungeon.hero != null) {
			java.util.ArrayList<Item> bonus = RingOfWealth.tryForBonusDrop(Dungeon.hero, 1);
			if (bonus != null && !bonus.isEmpty()) {
				heap.items.addAll(0, bonus);
				RingOfWealth.showFlareForBonusDrop(heap.sprite);
			}
		}
		if (heap.sprite != null) {
			heap.sprite.link();
			heap.sprite.drop();
		}
	}

	//***
	// Spawning and floor transitions. Vanilla already carries DirectableAllies
	// between floors (Mob.holdAllies in InterlevelScene, Mob.restoreAllies in
	// Dungeon.switchLevel, which places them next to the hero), and level mobs
	// are saved/loaded with the level bundle. So all we need to do here is
	// create the ally if a level doesn't have one yet.
	//***

	public static void spawnIfNeeded(Level level, int heroPos) {
		if (deadThisRun) return;

		for (Mob m : level.mobs) {
			if (m instanceof PlayerAlly) {
				return; //already here: carried over, or restored from a save
			}
		}

		PlayerAlly ally = new PlayerAlly();

		int spawnPos = -1;
		for (int i : PathFinder.NEIGHBOURS8) {
			int cell = heroPos + i;
			if (cell >= 0 && cell < level.length()
					&& level.passable[cell] && !level.avoid[cell]
					&& level.findMob(cell) == null) {
				spawnPos = cell;
				break;
			}
		}
		ally.pos = spawnPos != -1 ? spawnPos : heroPos;

		level.mobs.add(ally);
		GLog.i(Messages.get(PlayerAlly.class, "joined"));
	}

}
