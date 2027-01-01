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

/** 溶解器：手持白名单物品右键溶解 1 个（潜行 = 整组），按价值换铜币并扣损耗。 */
public final class DissolverBlock extends Block {
	public DissolverBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
			Player player, InteractionHand hand, BlockHitResult hit) {
		if (!(level instanceof ServerLevel)) {
			return InteractionResult.SUCCESS;
		}
		Economy.TradeResult result = Economy.dissolve(player, stack, player.isCrouching());
		player.sendOverlayMessage(Component.literal(result.message()));
		return InteractionResult.SUCCESS;
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
			Player player, BlockHitResult hit) {
		if (level instanceof ServerLevel) {
			player.sendSystemMessage(Component.literal(
					"溶解器：手持白名单物品右键溶解 1 个（潜行 = 整组），换成铜锭/铁锭/钻石（扣 " + Economy.lossPercent() + " 损耗）；白名单用 /mint list 查看"));
		}
		return InteractionResult.SUCCESS;
	}
}
