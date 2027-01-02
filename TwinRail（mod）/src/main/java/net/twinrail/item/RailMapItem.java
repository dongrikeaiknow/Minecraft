package net.twinrail.item;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.twinrail.network.MapStatePayload;
import net.twinrail.service.RailActions;

/**
 * The map item. Right-click opens the planning map. Sneak+left-click marks corner A of a forbidden rectangle,
 * sneak+right-click marks corner B and toggles all cells inside it.
 */
public final class RailMapItem extends Item {
	public RailMapItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (level.isClientSide()) {
			net.twinrail.client.ClientHooks.openMap();
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		if (player == null) {
			return InteractionResult.PASS;
		}
		BlockPos clicked = context.getClickedPos();
		if (!context.isSecondaryUseActive() && context.getLevel().getBlockEntity(clicked) instanceof Container) {
			// Right-clicking a chest / barrel / shulker box with the map (unshifted) toggles it as a material box.
			if (context.getLevel() instanceof ServerLevel level && player instanceof ServerPlayer serverPlayer) {
				RailActions.Result result = RailActions.toggleMaterialBox(level.getServer(), level, clicked.getX(),
						clicked.getY(), clicked.getZ());
				net.twinrail.item.PlannerItem.send(player, result);
				MapStatePayload.send(serverPlayer, result.message(), result.ok());
			}
			return InteractionResult.SUCCESS;
		}
		if (context.isSecondaryUseActive()) {
			if (context.getLevel() instanceof ServerLevel level && player instanceof ServerPlayer serverPlayer) {
				BlockPos pos = clicked;
				MinecraftServer server = level.getServer();
				RailActions.Result result = RailActions.rectCornerB(server, level, serverPlayer, pos.getX(), pos.getZ());
				player.sendSystemMessage(Component.literal(result.message())
						.withStyle(result.ok() ? ChatFormatting.GRAY : ChatFormatting.RED));
				MapStatePayload.send(serverPlayer, result.message(), result.ok());
			}
			return InteractionResult.SUCCESS;
		}
		if (context.getLevel().isClientSide()) {
			net.twinrail.client.ClientHooks.openMap();
		}
		return InteractionResult.SUCCESS;
	}
}
