package net.mintbound.menu;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.mintbound.MintboundAlchemy;

/**
 * 重构台界面：没有专属容器格，玩家整个背包就是钱包；
 * 价目表/搜索/购买都在 Screen 里完成，购买经 payload 由服务端执行。
 */
public final class ReconstructorMenu extends AbstractContainerMenu {
	public ReconstructorMenu(int id, Inventory playerInv) {
		super(MintboundAlchemy.RECONSTRUCTOR_MENU.get(), id);
		// 玩家背包：主背包 9..35，快捷栏 0..8
		for (int row = 0; row < 3; row++) {
			for (int col = 0; col < 9; col++) {
				addSlot(new Slot(playerInv, 9 + row * 9 + col, 8 + col * 18, 166 + row * 18, Slot.Section.INVENTORY));
			}
		}
		for (int col = 0; col < 9; col++) {
			addSlot(new Slot(playerInv, col, 8 + col * 18, 224, Slot.Section.HOTBAR));
		}
	}

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		Slot slot = slots.get(index);
		if (slot == null || !slot.hasItem()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slot.getItem();
		// 主背包 ↔ 快捷栏
		if (index < 27) {
			if (!moveItemStackTo(stack, 27, 36, false)) {
				return ItemStack.EMPTY;
			}
		} else {
			if (!moveItemStackTo(stack, 0, 27, false)) {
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
}
