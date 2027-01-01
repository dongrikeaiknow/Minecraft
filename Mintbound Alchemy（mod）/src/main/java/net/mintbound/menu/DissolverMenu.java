package net.mintbound.menu;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.SimpleContainer;
import net.minecraft.util.Prediction;
import net.mintbound.MintboundAlchemy;

import java.util.ArrayList;
import java.util.List;

/** 溶解器界面：3×3 输入格（可多格批量回收）+ 玩家背包。溶解动作由客户端按钮经 payload 触发，服务端执行。 */
public final class DissolverMenu extends AbstractContainerMenu {
	public static final int INPUT_COUNT = 9;
	public static final int INPUT_X = 61;
	public static final int INPUT_Y = 24;

	private final SimpleContainer input = new SimpleContainer(INPUT_COUNT);

	public DissolverMenu(int id, Inventory playerInv) {
		super(MintboundAlchemy.DISSOLVER_MENU.get(), id);
		for (int i = 0; i < INPUT_COUNT; i++) {
			addSlot(new Slot(input, i, INPUT_X + (i % 3) * 18, INPUT_Y + (i / 3) * 18, Slot.Section.INPUT));
		}
		// 玩家背包：主背包 9..35，快捷栏 0..8
		for (int row = 0; row < 3; row++) {
			for (int col = 0; col < 9; col++) {
				addSlot(new Slot(playerInv, 9 + row * 9 + col, 8 + col * 18, 122 + row * 18, Slot.Section.INVENTORY));
			}
		}
		for (int col = 0; col < 9; col++) {
			addSlot(new Slot(playerInv, col, 8 + col * 18, 180, Slot.Section.HOTBAR));
		}
	}

	/** 九个输入格当前的内容（含空格），供溶解结算与界面预览用。 */
	public List<ItemStack> inputStacks() {
		List<ItemStack> out = new ArrayList<>(INPUT_COUNT);
		for (int i = 0; i < INPUT_COUNT; i++) {
			out.add(input.getItem(i));
		}
		return out;
	}

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		Slot slot = slots.get(index);
		if (slot == null || !slot.hasItem()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slot.getItem();
		if (index < INPUT_COUNT) {
			if (!moveItemStackTo(stack, INPUT_COUNT, slots.size(), true)) {
				return ItemStack.EMPTY;
			}
		} else {
			if (!moveItemStackTo(stack, 0, INPUT_COUNT, false)) {
				return ItemStack.EMPTY;
			}
		}
		if (stack.isEmpty()) {
			slot.setByPlayer(ItemStack.EMPTY);
		} else {
			slot.setChanged();
		}
		return ItemStack.EMPTY;
	}

	@Override
	public boolean stillValid(Player player) {
		return true;
	}

	@Override
	public void removed(Player player) {
		super.removed(player);
		for (int i = 0; i < INPUT_COUNT; i++) {
			ItemStack left = input.getItem(i);
			if (!left.isEmpty()) {
				if (!player.addItem(left)) {
					player.drop(left, false, Prediction.SERVER_ONLY);
				}
				input.setItem(i, ItemStack.EMPTY);
			}
		}
	}
}
