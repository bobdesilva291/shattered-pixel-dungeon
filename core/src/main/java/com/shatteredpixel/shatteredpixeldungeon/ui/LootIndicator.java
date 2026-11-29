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
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.watabou.input.GameAction;

public class LootIndicator extends Tag {
	
	private ItemSlot slot;
	
	private Item lastItem = null;
	private int lastQuantity = 0;
	
	public LootIndicator() {
		super( 0x185898 );
		
		setSize( SIZE, SIZE );
		
		visible = false;
	}

	@Override
	protected void createChildren() {
		super.createChildren();

		slot = new ItemSlot() {

			@Override
			protected void onPointerDown() {
				if (Dungeon.hero.ready) brightnessWithColor(1.5f);
			}

			@Override
			protected void onPointerUp() {
				if (Dungeon.hero.ready) brightnessWithColor(1f);
			}

			protected void onClick() {
				LootIndicator.this.onClick();
				//multiplayer fork (coop36, W1c): in a session the pickup is
				//an order for the local player's own character (a tap on
				//its own cell: Hero.handle / PlayerAlly.handleCell make that
				//the pickup), queued and metered like any other. Vanilla's
				//direct handle + next() here started player 1's pickup out
				//of band, and on the guest acted on player 1's puppet
				if (com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.active) {
					com.shatteredpixel.shatteredpixeldungeon.actors.Char me =
							com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.uiBody();
					if (me != null) {
						com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.submitLocalInput("CELL", me.pos);
					}
					return;
				}
				if (Dungeon.hero.ready && Dungeon.hero.handle(Dungeon.hero.pos)){
					Dungeon.hero.next();
				}

			}

			@Override
			public GameAction keyAction() {
				return SPDAction.TAG_LOOT;
			}

			@Override
			public GameAction secondaryTooltipAction() {
				return SPDAction.WAIT_OR_PICKUP;
			}
		};
		slot.showExtraInfo( false );
		add( slot );
	}
	
	@Override
	protected void layout() {
		super.layout();

		if (!flipped) {
			slot.setRect( x, y, SIZE, height );
			slot.setMargins(2, 2, 0, 2);
		} else {
			slot.setRect( x+(width()-SIZE), y, SIZE, height );
			slot.setMargins(0, 2, 2, 2);
		}

	}
	
	@Override
	public void update() {
		
		//multiplayer fork (coop36, W1c): in a session, the heap under the
		//local player's own character, shown in every hero state (its
		//click only queues an order, see onClick)
		boolean coop = com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.active;
		if (Dungeon.hero.ready || coop) {
			int lootPos = coop ? com.shatteredpixel.shatteredpixeldungeon.coop.CoopSession.uiBody().pos : Dungeon.hero.pos;
			Heap heap = Dungeon.level.heaps.get( lootPos );
			if (heap != null) {
				
				Item item =
					heap.type == Heap.Type.CHEST ? ItemSlot.CHEST :
					heap.type == Heap.Type.LOCKED_CHEST ? ItemSlot.LOCKED_CHEST :
					heap.type == Heap.Type.CRYSTAL_CHEST ? ItemSlot.CRYSTAL_CHEST :
					heap.type == Heap.Type.TOMB ? ItemSlot.TOMB :
					heap.type == Heap.Type.SKELETON ? ItemSlot.SKELETON :
					heap.type == Heap.Type.REMAINS ? ItemSlot.REMAINS :
					heap.peek();
				if (item != lastItem || item.quantity() != lastQuantity) {
					lastItem = item;
					lastQuantity = item.quantity();
					
					slot.item( item );
					flash();
				}
				visible = true;
				
			} else {
				
				lastItem = null;
				visible = false;
				
			}
		}
		
		slot.enable( visible && (Dungeon.hero.ready || coop) );
		
		super.update();
	}
}
