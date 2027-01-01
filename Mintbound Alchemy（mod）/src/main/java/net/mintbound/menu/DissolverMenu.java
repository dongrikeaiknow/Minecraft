package net.mintbound.menu;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.SimpleContainer;
import net.minecraft.util.Prediction;
import net.mintbound.MintboundAlchemy;

/** 溶解器界面：1 个输入格 + 玩家背包。溶解动作由客户端按钮经 payload 触发，服务端执行。 */
public final class DissolverMenu extends AbstractContainerMenu {
	private final SimpleContainer input = new SimpleContainer(1);

	public DissolverMenu(int id, Inventory playerInv) {
		super(MintboundAlchemy.DISSOLVER_MENU.get(), id);
		addSlot(new Slot(input, 0, 79, 26, Slot.Section.INPUT));
		// 玩家背包：主背包 9..35，快捷栏 0..8
		for (int row = 0; row < 3; row++) {
			for (int col = 0; col < 9; col++) {
				addSlot(new Slot(playerInv, 9 + row * 9 + col, 8 + col * 18, 94 + row * 18, Slot.Section.INVENTORY));
			}
		}
		for (int col = 0; col < 9; col++) {
			addSlot(new Slot(playerInv, col, 8 + col * 18, 152, Slot.Section.HOTBAR));
		}
	}

	public ItemStack inputStack() {
		return input.getItem(0);
	}

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		Slot slot = slots.get(index);
		if (slot == null || !slot.hasItem()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slot.getItem();
		if (index == 0) {
			if (!moveItemStackTo(stack, 1, slots.size(), true)) {
				return ItemStack.EMPTY;
			}
		} else {
			if (!moveItemStackTo(stack, 0, 1, false)) {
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
		ItemStack left = input.getItem(0);
		if (!left.isEmpty()) {
			if (!player.addItem(left)) {
				player.drop(left, false, Prediction.SERVER_ONLY);
			}
			input.setItem(0, ItemStack.EMPTY);
		}
	}
}
