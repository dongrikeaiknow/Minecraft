package net.twinrail.item;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.twinrail.TwinRail;
import net.twinrail.build.BuildService;
import net.twinrail.data.RailStore;
import net.twinrail.service.RailActions;

/**
 * The planner item. Right-click a block: set start, set end (plans at once), then build. Sneak+right-click stops a
 * build or clears the points; sneak+left-click undoes the last build.
 */
public final class PlannerItem extends Item {
	public PlannerItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		if (player == null) {
			return InteractionResult.PASS;
		}
		if (!(context.getLevel() instanceof ServerLevel level)) {
			return InteractionResult.SUCCESS;
		}
		RailActions.Result result;
		if (context.isSecondaryUseActive()) {
			result = BuildService.isRunning() ? RailActions.stop(level.getServer())
					: RailActions.clearPos(level.getServer());
		} else {
			result = act(level, context.getClickedPos(), player);
		}
		send(player, result);
		return InteractionResult.SUCCESS;
	}

	private static RailActions.Result act(ServerLevel level, BlockPos pos, Player actor) {
		ServerPlayer serverActor = actor instanceof ServerPlayer sp ? sp : null;
		MinecraftServer server = level.getServer();
		RailStore.LineData line = TwinRail.state(server).activeLine();
		if (BuildService.isRunning()) {
			return new RailActions.Result(true, "正在施工：" + BuildService.progress() + "。潜行+右键可停止");
		}
		if (!line.hasStart) {
			return RailActions.setPos(server, level, true, pos.getX(), pos.getZ());
		}
		if (!line.hasEnd) {
			RailActions.Result set = RailActions.setPos(server, level, false, pos.getX(), pos.getZ());
			if (!set.ok()) {
				return set;
			}
			RailActions.Result planned = RailActions.plan(server, level);
			if (!planned.ok()) {
				return new RailActions.Result(true, set.message() + "；" + planned.message());
			}
			return new RailActions.Result(true,
					set.message() + "；" + planned.message() + "。再右键一次开始施工，潜行+右键重来");
		}
		if (line.corners == null || line.corners.size() < 2) {
			return RailActions.plan(server, level);
		}
		switch (line.status) {
			case "PLANNED", "UNDONE":
				return RailActions.build(server, level, serverActor);
			case "DONE":
				return new RailActions.Result(true,
						"这条线已经铺完了。潜行+右键清空起终点重新标；潜行+左键可撤销刚才的施工");
			case "STOPPED":
				return RailActions.resume(server, level, serverActor);
			case "BLOCKED":
				return new RailActions.Result(true, "上次施工被玩家方块挡住了：移开后先潜行+左键撤销，再右键重新铺");
			default:
				return RailActions.plan(server, level);
		}
	}

	public static void send(Player player, RailActions.Result result) {
		player.sendSystemMessage(Component.literal(result.message())
				.withStyle(result.ok() ? ChatFormatting.GRAY : ChatFormatting.RED));
	}
}
