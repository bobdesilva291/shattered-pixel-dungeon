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

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Hunger;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.items.armor.glyphs.Viscosity;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.PlayerAllySprite;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.watabou.noosa.Camera;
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

	//placeholder combat stats for the local proof, roughly a lvl 1 hero with a basic weapon
	@Override
	public int damageRoll() {
		return Random.NormalIntRange(2, 6);
	}

	@Override
	public int attackSkill(Char target) {
		return 10;
	}

	@Override
	public int defenseSkill(Char enemy) {
		return 5;
	}

	@Override
	public void die(Object cause) {
		if (controlled) {
			setControlled(false);
		}
		deadThisRun = true;
		targetCell = -1;
		targetEnemy = null;
		waitQueued = false;
		awaitingInput = false;
		super.die(cause);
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
		waitQueued = true;
		targetCell = -1;
		targetEnemy = null;
	}

	//drops any queued order without spending a turn
	public void clearOrders() {
		targetCell = -1;
		targetEnemy = null;
		waitQueued = false;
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

	//the ally's equivalent of Hero.handle: converts a clicked cell into an order
	public boolean handleCell(int cell) {
		if (cell == -1 || !isAlive()) {
			return false;
		}

		if (cell == pos) {
			queueWait();
			return true;
		}

		Char ch = Actor.findChar(cell);
		if (ch != null && ch != this && ch.alignment == Alignment.ENEMY) {
			targetEnemy = ch;
			targetCell = -1;
			waitQueued = false;
		} else {
			//move toward the cell. Also used for cells occupied by the hero or
			//another ally: pathfinding stops as close as it can get.
			targetEnemy = null;
			targetCell = cell;
			waitQueued = false;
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
		CoopSession.noteInterrupt();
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
		super.damage(dmg, src);
		//damage from non-attack sources (fire, traps, and so on) also
		//interrupts, with the same exceptions Hero.damage makes
		if (!(src instanceof Hunger || src instanceof Viscosity.DeferedDamage)) {
			interruptMove();
		}
	}

	//enemies this character could see as of its last turn, used to spot
	//newly-seen enemies the way Hero.checkVisibleMobs does
	private java.util.ArrayList<Mob> visibleEnemies = new java.util.ArrayList<>();

	@Override
	protected boolean act() {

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
			CoopSession.noteInterrupt();
		}

		awaitingInput = false;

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
		if (CoopSession.active && !CoopSession.partnerCommitted(false)) {
			awaitingInput = true;
			CoopSession.diag("ALLY GATEPARK | " + CoopSession.diagState());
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
					return doAttack(enemy);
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
				if (targetCell == pos) {
					targetCell = -1;
					tryPickUp();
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
						if (pos == targetCell) {
							targetCell = -1;
							tryPickUp();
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
				CoopSession.diag("ALLY PARK inputpoint | " + CoopSession.diagState());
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
		} else {
			//hold position, never block the turn flow
			spend(TICK);
			return true;
		}
	}

	//items the ally walks onto go into the hero's (shared, for now) inventory,
	//using the game's regular pickup logic
	private void tryPickUp() {
		Heap heap = Dungeon.level.heaps.get(pos);
		if (heap != null && heap.type == Heap.Type.HEAP && !heap.isEmpty()) {
			Item item = heap.peek();
			if (item.doPickUp(Dungeon.hero, pos)) {
				heap.pickUp();
			}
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
