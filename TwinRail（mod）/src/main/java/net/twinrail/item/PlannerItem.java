package net.twinrail.item;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.twinrail.TwinRail;
import net.twinrail.build.BuildService;
import net.twinrail.data.RailStore;
import net.twinrail.service.RailActions;

/**
 * The planner tool, with switchable modes (right-click air cycles them):
 * - 起终点: right-click a block to set start / end (plans at once), then build; sneak+right-click stops a
 * build or clears the points;
 * - 框选禁行区: right-click corner A, then corner B, to add (or erase) a forbidden rectangle in one go;
 * - 框选软避让: same two clicks, marking (or erasing) a soft-avoid rectangle.
 * Sneak+right-click cancels a pending corner A in the rectangle modes. Sneak+left-click still undoes the
 * last build (handled in the mod event listener).
 */
public final class PlannerItem extends Item {
	public static final int MODE_POINTS = 0;
	public static final int MODE_FORBID = 1;
	public static final int MODE_SOFT = 2;
	public static final String[] MODE_NAMES = { "起终点", "框选禁行区", "框选软避让" };
	private static final Map<UUID, Integer> MODES = new HashMap<>();

	public PlannerItem(Properties properties) {
		super(properties);
	}

	/** Current mode of this player; defaults to 起终点. */
	public static int modeOf(Player player) {
		return MODES.getOrDefault(player.getUUID(), MODE_POINTS);
	}

	private static void setMode(Player player, int mode) {
		MODES.put(player.getUUID(), mode);
		RailActions.clearCornerA(player);
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (!level.isClientSide() && player instanceof ServerPlayer serverPlayer) {
			int next = (modeOf(player) + 1) % MODE_NAMES.length;
			setMode(player, next);
			serverPlayer.sendOverlayMessage(Component.literal(
					"规划仪模式：" + MODE_NAMES[next] + "（右键空气换模式；潜行+右键取消角 A / 停止 / 清空起终点）"));
		}
		return InteractionResult.SUCCESS;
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
		BlockPos clicked = context.getClickedPos();
		int mode = modeOf(player);
		RailActions.Result result;
		if (mode == MODE_POINTS) {
			if (context.isSecondaryUseActive()) {
				result = BuildService.isRunning() ? RailActions.stop(level.getServer())
						: RailActions.clearPos(level.getServer());
			} else {
				result = act(level, clicked, player);
			}
		} else if (context.isSecondaryUseActive()) {
			RailActions.clearCornerA(player);
			result = new RailActions.Result(true,
					"已取消矩形角 A（当前模式：" + MODE_NAMES[mode] + "，右键空气换模式）");
		} else {
			int[] a = RailActions.cornerA(player);
			if (a == null) {
				result = RailActions.rectCornerA(level.getServer(), level, player, clicked.getX(), clicked.getZ());
				if (result.ok()) {
					result = new RailActions.Result(true, "[" + MODE_NAMES[mode] + "] " + result.message());
				}
			} else {
				result = mode == MODE_FORBID
						? RailActions.rectCornerB(level.getServer(), level, player, clicked.getX(), clicked.getZ())
						: RailActions.rectSoftCornerB(level.getServer(), level, player, clicked.getX(),
								clicked.getZ());
			}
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
