package net.mintbound.block;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.mintbound.econ.Economy;

/** 重构台：手持铸币右键看价目表（购买走 /mint buy，货币自动找零）。 */
public final class ReconstructorBlock extends Block {
	public ReconstructorBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
			Player player, InteractionHand hand, BlockHitResult hit) {
		if (!(level instanceof ServerLevel)) {
			return InteractionResult.SUCCESS;
		}
		Economy.sendPriceList(player);
		return InteractionResult.SUCCESS;
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
			Player player, BlockHitResult hit) {
		if (level instanceof ServerLevel) {
			player.sendSystemMessage(Component.literal(Economy.balanceText(player)));
		}
		return InteractionResult.SUCCESS;
	}
}
