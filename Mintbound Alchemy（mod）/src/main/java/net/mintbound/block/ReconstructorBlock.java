package net.mintbound.block;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.mintbound.econ.Economy;
import net.mintbound.menu.ReconstructorMenu;
import net.mintbound.net.PriceListPayload;

/** 重构台：右键打开界面，搜索并购买可定价物品（背包即钱包）。 */
public final class ReconstructorBlock extends Block {
	public ReconstructorBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
			Player player, InteractionHand hand, BlockHitResult hit) {
		if (level instanceof ServerLevel) {
			open(player);
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
			Player player, BlockHitResult hit) {
		if (level instanceof ServerLevel) {
			open(player);
		}
		return InteractionResult.SUCCESS;
	}

	private static void open(Player player) {
		player.openMenu(new SimpleMenuProvider(
				(int id, net.minecraft.world.entity.player.Inventory inv, net.minecraft.world.entity.player.Player p) ->
						new ReconstructorMenu(id, inv),
				Component.translatable("block.mintbound.reconstructor")));
		PriceListPayload.send((net.minecraft.server.level.ServerPlayer) player, Economy.priceList());
	}
}
