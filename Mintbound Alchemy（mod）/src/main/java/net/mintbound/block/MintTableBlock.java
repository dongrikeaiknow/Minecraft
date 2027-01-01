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

/** 铸币台：手持铜锭/铁锭/钻石右键，按面值铸成对应货币（无损耗）。 */
public final class MintTableBlock extends Block {
	public MintTableBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
			Player player, InteractionHand hand, BlockHitResult hit) {
		if (!(level instanceof ServerLevel)) {
			return InteractionResult.SUCCESS;
		}
		Economy.TradeResult result = Economy.mintOne(player, stack);
		player.sendOverlayMessage(Component.literal(result.message()));
		return InteractionResult.SUCCESS;
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
			Player player, BlockHitResult hit) {
		if (level instanceof ServerLevel) {
			player.sendSystemMessage(Component.literal(
					"铸币台：手持铜锭/铁锭/钻石右键铸币（面值兑换，无损耗）；汇率与可铸物品见 <存档>/mintbound/config.json"));
		}
		return InteractionResult.SUCCESS;
	}
}
