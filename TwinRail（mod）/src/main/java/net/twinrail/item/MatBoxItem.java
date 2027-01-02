package net.twinrail.item;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.twinrail.network.MapStatePayload;
import net.twinrail.service.RailActions;

/**
 * Material-box marker. Right-click a chest / barrel / shulker box to register or unregister it as a
 * material box of the active line (the containers the survival build draws materials from).
 */
public final class MatBoxItem extends Item {
	public MatBoxItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		if (player == null) {
			return InteractionResult.PASS;
		}
		BlockPos clicked = context.getClickedPos();
		if (context.getLevel() instanceof ServerLevel level && player instanceof ServerPlayer serverPlayer) {
			RailActions.Result result;
			if (level.getBlockEntity(clicked) instanceof Container) {
				result = RailActions.toggleMaterialBox(level.getServer(), level, clicked.getX(), clicked.getY(),
						clicked.getZ());
			} else {
				result = RailActions.Result.fail("对着箱子 / 木桶 / 潜影盒右键，登记或取消为当前线路的材料箱");
			}
			PlannerItem.send(player, result);
			MapStatePayload.send(serverPlayer, result.message(), result.ok());
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (!level.isClientSide() && player instanceof ServerPlayer serverPlayer) {
			serverPlayer.sendOverlayMessage(Component.literal(
					"材料箱标记器：对着箱子 / 木桶 / 潜影盒右键，登记或取消当前线路的材料箱"));
		}
		return InteractionResult.SUCCESS;
	}
}
