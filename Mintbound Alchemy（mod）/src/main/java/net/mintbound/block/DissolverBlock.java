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
import net.mintbound.menu.DissolverMenu;
import net.mintbound.net.PriceListPayload;

/** 钱庄（方块 id 仍为 dissolver）：右键打开界面，做货币互换（8:1 / 9:1 双向平价）。 */
public final class DissolverBlock extends Block {
	public DissolverBlock(Properties properties) {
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
						new DissolverMenu(id, inv),
				Component.translatable("block.mintbound.dissolver")));
		PriceListPayload.send((net.minecraft.server.level.ServerPlayer) player, Economy.priceList());
	}
}
