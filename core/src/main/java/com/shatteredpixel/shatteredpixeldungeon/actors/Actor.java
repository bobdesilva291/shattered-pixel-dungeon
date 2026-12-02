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

package com.shatteredpixel.shatteredpixeldungeon.actors;

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.Statistics;
import com.shatteredpixel.shatteredpixeldungeon.actors.blobs.Blob;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession;
import com.shatteredpixel.shatteredpixeldungeon.effects.TargetedCell;
import com.watabou.noosa.Game;
import com.watabou.utils.Bundlable;
import com.watabou.utils.Bundle;
import com.watabou.utils.Random;
import com.watabou.utils.SparseArray;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;

public abstract class Actor implements Bundlable {
	
	public static final float TICK	= 1f;

	private float time;

	private int id = 0;

	//default priority values for general actor categories
	//note that some specific actors pick more specific values
	//e.g. a buff acting before all normal buffs might have priority BUFF_PRIO + 1
	protected static final int VFX_PRIO    = 100;   //visual effects take priority
	protected static final int HERO_PRIO   = 0;     //positive is before hero, negative after
	protected static final int BLOB_PRIO   = -10;   //blobs act after hero, before mobs
	protected static final int MOB_PRIO    = -20;   //mobs act between buffs and blobs
	protected static final int BUFF_PRIO   = -30;   //buffs act last in a turn
	private static final int   DEFAULT     = -100;  //if no priority is given, act after all else

	//used to determine what order actors act in if their time is equal. Higher values act earlier.
	protected int actPriority = DEFAULT;

	public int actPriority(){
		return actPriority;
	}

	protected abstract boolean act();

	//Always spends exactly the specified amount of time, regardless of time-influencing factors
	protected void spendConstant( float time ){
		this.time += time;
		//if time is very close to a whole number, round to a whole number to fix errors
		float ex = Math.abs(this.time % 1f);
		if (ex < .001f){
			this.time = Math.round(this.time);
		}
	}

	//sends time, but the amount can be influenced
	protected void spend( float time ) {
		spendConstant( time );
	}

	public void spendToWhole(){
		time = (float)Math.ceil(time);
	}
	
	protected void postpone( float time ) {
		if (this.time < now + time) {
			this.time = now + time;
			//if time is very close to a whole number, round to a whole number to fix errors
			float ex = Math.abs(this.time % 1f);
			if (ex < .001f){
				this.time = Math.round(this.time);
			}
		}
	}
	
	public float cooldown() {
		return time - now;
	}

	public void clearTime() {
		spendConstant(-Actor.now());
		if (this instanceof Char){
			for (Buff b : ((Char) this).buffs()){
				b.spendConstant(-Actor.now());
			}
		}
	}

	public void timeToNow() {
		time = now;
	}

	//used when now is being cleared as a part of static fixTime()
	public void fixTime(float decrement){
		time -= decrement;
	}
	
	protected void diactivate() {
		time = Float.MAX_VALUE;
	}
	
	protected void onAdd() {}
	
	protected void onRemove() {}

	private static final String TIME    = "time";
	private static final String ID      = "id";

	@Override
	public void storeInBundle( Bundle bundle ) {
		bundle.put( TIME, time );
		bundle.put( ID, id );
	}

	@Override
	public void restoreFromBundle( Bundle bundle ) {
		time = bundle.getFloat( TIME );
		int incomingID = bundle.getInt( ID );
		if (Actor.findById(incomingID) == null){
			id = incomingID;
		} else {
			id = nextID++;
		}
	}

	public int id() {
		if (id > 0) {
			return id;
		} else {
			return (id = nextID++);
		}
	}

	// **********************
	// *** Static members ***
	// **********************
	
	private static HashSet<Actor> all = new HashSet<>();
	private static HashSet<Char> chars = new HashSet<>();
	private static volatile Actor current;

	private static SparseArray<Actor> ids = new SparseArray<>();
	private static int nextID = 1;

	private static float now = 0;
	
	public static float now(){
		return now;
	}
	
	public static synchronized void clear() {
		
		now = 0;

		all.clear();
		chars.clear();

		ids.clear();
	}

	public static synchronized void fixTime() {
		
		if (all.isEmpty()) return;
		
		float min = Float.MAX_VALUE;
		for (Actor a : all) {
			if (a.time < min) {
				min = a.time;
			}
		}

		//Only pull everything back by whole numbers
		//So that turns always align with a whole number
		min = (int)min;
		for (Actor a : all) {
			a.fixTime(min);
		}
		TargetedCell.fixTime(min);

		if (Dungeon.hero != null && all.contains( Dungeon.hero )) {
			Statistics.duration += min;
		}
		now -= min;
	}
	
	public static void init() {
		
		add( Dungeon.hero );

		//multiplayer fork (phase 3): add mobs in position order rather
		//than the level's hash-set order. Actor ids are handed out in add
		//order, and hash-set iteration order differs between processes,
		//so two networked clients would otherwise assign different ids
		//to the same mob and their simulations would diverge.
		ArrayList<Mob> sortedMobs = new ArrayList<>( Dungeon.level.mobs );
		sortedMobs.sort( Comparator.comparingInt( m -> m.pos ) );
		for (Mob mob : sortedMobs) {
			add( mob );
		}

		//mobs need to remember their targets after every actor is added
		for (Mob mob : Dungeon.level.mobs) {
			mob.restoreEnemy();
		}
		
		for (Blob blob : Dungeon.level.blobs.values()) {
			add( blob );
		}
		
		current = null;
	}

	private static final String NEXTID = "nextid";

	public static void storeNextID( Bundle bundle){
		bundle.put( NEXTID, nextID );
	}

	public static void restoreNextID( Bundle bundle){
		nextID = bundle.getInt( NEXTID );
	}

	public static void resetNextID(){
		nextID = 1;
	}

	/*protected*/public void next() {
		if (current == this) {
			current = null;
		}
	}

	//used to cancel a prior next call to ensure that acting does not progress while something is happening
	//(which we'll then call next() again at the end of)
	//Currently this is only used to solve a weird interaction between fury and time freeze
	//because fury spends time at the start of the hit chain instead of at the end.
	public void cancelNext(){
		if (current == null){
			current = this;
		}
	}

	public static boolean processing(){
		return current != null;
	}

	//multiplayer fork (coop38 W3b): true only while the actor thread is
	//asleep in process()'s park wait. Lets the co-op host tell "the world is
	//paused on this character" (parked, current kept) apart from "this
	//character is mid-act". Written by the actor thread only; never read
	//offline (CoopSession is the only reader, session host only)
	private static volatile boolean coopWaiting = false;

	//the actor the world is parked on, or null when the actor thread is
	//running (or idle with nothing current)
	public static Actor coopParkedActor(){
		return coopWaiting ? current : null;
	}

	public static int curActorPriority() {
		return current != null ? current.actPriority() : HERO_PRIO;
	}
	
	public static boolean keepActorThreadAlive = true;
	
	public static void process() {

		//multiplayer fork: the actor thread is the gameplay thread, its
		//random draws are the simulation's draws in lockstep mode
		Random.registerGameplayThread( Thread.currentThread() );

		boolean doNext;
		boolean interrupted = false;

		do {

			//multiplayer fork (phase 3): in a co-op session the guest
			//never simulates: its restored actors are display puppets
			//driven by the host's deltas, so while puppet mode is set
			//this thread waits instead of picking actors. The wait is
			//in short slices so the flag clearing (session end, title
			//screen) and the thread's own shutdown both land promptly.
			//Strictly inert when puppetMode is false, which is always
			//the case outside a guest session.
			if (CoopSession.puppetMode) {
				//coop33 (W8): GameScene.destroy interrupts this thread
				//and then waits on it for the "processing finished"
				//notify that vanilla's idle path sends. The old gate
				//swallowed the interrupt and went straight back to
				//sleeping, so it never notified: every guest scene
				//teardown (each floor change, and the return to the
				//title when the host leaves) stalled 4.5 s in
				//waitForActorThread, and once the title screen
				//cleared puppetMode this thread fell out of the gate
				//into the vanilla scheduler and started acting the
				//guest's stale puppet actors with no game scene
				//(sprite/emote code dereferencing a destroyed scene:
				//the crash when the host closes their game). Now an
				//interrupt, or the flag clearing, parks the thread
				//exactly like vanilla's idle path: notify, then wait
				//until a game scene's update loop wakes it again.
				boolean stopRequested = false;
				while (CoopSession.puppetMode && keepActorThreadAlive) {
					try {
						Thread.sleep( 100 );
					} catch (InterruptedException e) {
						//the interrupt flag is consumed here on
						//purpose: it is answered by the park below
						stopRequested = true;
						break;
					}
				}
				if (!keepActorThreadAlive) {
					break;
				}
				if (stopRequested || !CoopSession.puppetMode) {
					synchronized (Thread.currentThread()) {
						current = null;
						//signals to the gamescene that actor
						//processing is finished for now
						Thread.currentThread().notify();
						try {
							Thread.currentThread().wait();
						} catch (InterruptedException e) {
							//a second teardown while parked: answer
							//it at once as well
							Thread.currentThread().notify();
						}
					}
					interrupted = false;
				}
				continue;
			}

			current = null;
			if (!interrupted && !Game.switchingScene()) {
				float earliest = Float.MAX_VALUE;

				//multiplayer fork (coop38 W3b): phase priority. At a resume
				//from a full co-op pause the players' queued targeted item
				//orders act first (CoopSession.phasePick, validated there),
				//each in its own step at its own time counter; everything
				//else keeps the normal pick below. Taken outside the Actor
				//lock (phasePick takes the session's queue lock). Always
				//null offline: the queue only fills on a session host.
				Actor phase = CoopSession.active ? CoopSession.phasePick() : null;

				synchronized (Actor.class) {
					if (phase != null && all.contains( phase )) {
						current = phase;
					} else {
						for (Actor actor : all) {

							//some actors will always go before others if time is equal.
							//multiplayer fork: full ties (same time and priority) are
							//broken by lower actor id, so the pick never depends on
							//the iteration order of the actor set
							if (actor.time < earliest ||
									actor.time == earliest && (current == null || actor.actPriority() > current.actPriority()) ||
									actor.time == earliest && current != null && actor.actPriority() == current.actPriority() && actor.id() < current.id()) {
								earliest = actor.time;
								current = actor;
							}

						}

						//multiplayer fork (coop38 W14): random tie-break between
						//the two players (owner ruling, Nov 28, 2026). If the scan
						//winner is one of the two player characters and the other
						//one is due at exactly the same time, the host flips a coin
						//between them, ignoring their priority gap (hero 0, ally
						//-19). Any actor that won the slot outright (earlier time,
						//or higher priority at that time) already beat both, so
						//nothing else is touched. tiePartner is null offline, on
						//the guest, and for any other winner. One flip per tied
						//slot (a re-scan after a park/wake reuses it), and the
						//coin is not the gameplay RNG (see CoopSession.tieWinner)
						if (current != null && CoopSession.active) {
							Actor partner = CoopSession.tiePartner( current );
							if (partner != null && partner.time == current.time
									&& all.contains( partner )) {
								current = CoopSession.tieWinner( current, partner, current.time );
							}
						}
					}
				}
			}

			if  (current != null) {

				now = current.time;
				Actor acting = current;

				if (acting instanceof Char && ((Char) acting).sprite != null) {
					// If it's character's turn to act, but its sprite
					// is moving, wait till the movement is over
					try {
						synchronized (((Char)acting).sprite) {
							if (((Char)acting).sprite.isMoving) {
								((Char) acting).sprite.wait();
							}
						}
					} catch (InterruptedException e) {
						interrupted = true;
					}
				}
				
				interrupted = interrupted || Thread.interrupted();
				
				if (interrupted){
					doNext = false;
					current = null;
				} else {
					doNext = acting.act();
					//multiplayer fork (coop34, W5): a downed hero (online
					//co-op, revive possible) does not end the run
					if (doNext && !CoopSession.heroRunLives()) {
						doNext = false;
						current = null;
					}
				}
			} else {
				doNext = false;
			}

			if (!doNext){
				synchronized (Thread.currentThread()) {
					
					interrupted = interrupted || Thread.interrupted();
					
					if (interrupted){
						current = null;
						interrupted = false;
					}

					//signals to the gamescene that actor processing is finished for now
					Thread.currentThread().notify();

					try {
						coopWaiting = true; //coop38 W3b, see coopParkedActor
						Thread.currentThread().wait();
					} catch (InterruptedException e) {
						interrupted = true;
					} finally {
						coopWaiting = false;
					}
				}
			}

		} while (keepActorThreadAlive);
	}
	
	public static void add( Actor actor ) {
		add( actor, now );
	}
	
	public static void addDelayed( Actor actor, float delay ) {
		add( actor, now + Math.max(delay, 0) );
	}
	
	private static synchronized void add( Actor actor, float time ) {
		
		if (all.contains( actor )) {
			return;
		}

		ids.put( actor.id(),  actor );

		all.add( actor );
		actor.time += time;
		actor.onAdd();
		
		if (actor instanceof Char) {
			Char ch = (Char)actor;
			chars.add( ch );
			for (Buff buff : ch.buffs()) {
				add(buff);
			}
		}
	}
	
	public static synchronized void remove( Actor actor ) {
		
		if (actor != null) {
			all.remove( actor );
			chars.remove( actor );
			actor.onRemove();

			if (actor.id > 0) {
				ids.remove( actor.id );
			}
		}
	}

	//'freezes' a character in time for a specified amount of time
	//USE CAREFULLY! Manipulating time like this is useful for some gameplay effects but is tricky
	public static void delayChar( Char ch, float time ){
		ch.spendConstant(time);
		for (Buff b : ch.buffs()){
			b.spendConstant(time);
		}
	}
	
	public static synchronized Char findChar( int pos ) {
		for (Char ch : chars){
			if (ch.pos == pos)
				return ch;
		}
		return null;
	}

	public static synchronized Actor findById( int id ) {
		return ids.get( id );
	}

	public static synchronized HashSet<Actor> all() {
		return new HashSet<>(all);
	}

	public static synchronized HashSet<Char> chars() { return new HashSet<>(chars); }
}
