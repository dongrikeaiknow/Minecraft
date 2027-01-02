package net.mintbound.menu;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.mintbound.MintboundAlchemy;

/**
 * 钱庄界面（方块 id 仍为 dissolver）：不设容器格，玩家背包即钱包；
 * 货币互换按钮在 Screen 里，点击经 ExchangePayload 由服务端执行。
 */
public final class DissolverMenu extends AbstractContainerMenu {
	public DissolverMenu(int id, Inventory playerInv) {
		super(MintboundAlchemy.DISSOLVER_MENU.get(), id);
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
