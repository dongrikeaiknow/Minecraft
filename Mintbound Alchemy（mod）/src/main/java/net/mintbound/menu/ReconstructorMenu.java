package net.mintbound.menu;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.mintbound.MintboundAlchemy;

/**
 * 重构台界面：没有专属容器格，玩家背包就是钱包；
 * 分类浏览/搜索/购买/收藏都在 Screen 里完成，购买与收藏经 payload 由服务端执行。
 */
public final class ReconstructorMenu extends AbstractContainerMenu {
	public ReconstructorMenu(int id, Inventory playerInv) {
		super(MintboundAlchemy.RECONSTRUCTOR_MENU.get(), id);
	}

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		return ItemStack.EMPTY;
	}

	@Override
	public boolean stillValid(Player player) {
		return true;
	}
}
