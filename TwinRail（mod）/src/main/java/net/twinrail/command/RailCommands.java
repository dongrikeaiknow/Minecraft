package net.twinrail.command;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import java.util.ArrayList;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.twinrail.TwinRail;
import net.twinrail.build.BuildService;
import net.twinrail.build.Snapshot;
import net.twinrail.data.RailStore;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.McTerrain;
import net.twinrail.plan.Point;

/** /rail commands: mark start and end, plan, build, stop, status, undo. */
public final class RailCommands {
	private static final int MIN_COORD = -30000000;
	private static final int MAX_COORD = 30000000;

	private RailCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(literal("rail")
				.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
				.then(literal("pos")
						.then(literal("start")
								.executes(context -> setPos(context, true))
								.then(argument("x", IntegerArgument.integer(MIN_COORD, MAX_COORD))
										.then(argument("z", IntegerArgument.integer(MIN_COORD, MAX_COORD))
												.executes(context -> setPosAt(context, true)))))
						.then(literal("end")
								.executes(context -> setPos(context, false))
								.then(argument("x", IntegerArgument.integer(MIN_COORD, MAX_COORD))
										.then(argument("z", IntegerArgument.integer(MIN_COORD, MAX_COORD))
												.executes(context -> setPosAt(context, false)))))
						.then(literal("clear").executes(RailCommands::clearPos)))
				.then(literal("plan").executes(RailCommands::plan))
				.then(literal("build").executes(RailCommands::build))
				.then(literal("stop").executes(RailCommands::stop))
				.then(literal("status").executes(RailCommands::status))
				.then(literal("undo").executes(RailCommands::undo)));
	}

	private static int setPos(CommandContext<CommandSourceStack> context, boolean start)
			throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		BlockPos pos = player.blockPosition();
		return applyPos(context.getSource(), start, pos.getX(), pos.getZ());
	}

	private static int setPosAt(CommandContext<CommandSourceStack> context, boolean start) {
		int x = IntegerArgument.getInteger(context, "x");
		int z = IntegerArgument.getInteger(context, "z");
		return applyPos(context.getSource(), start, x, z);
	}

	private static int applyPos(CommandSourceStack source, boolean start, int x, int z) {
		if (BuildService.isRunning()) {
			source.sendFailure(Component.literal("正在施工中，先用 /rail stop 停止后再改起终点"));
			return 0;
		}
		RailStore.LineData line = TwinRail.state(source.getServer()).activeLine();
		int cx = AStarPlanner.cell(x);
		int cz = AStarPlanner.cell(z);
		int sx = AStarPlanner.center(cx);
		int sz = AStarPlanner.center(cz);
		String dimension = source.getLevel().dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension) && (line.hasStart || line.hasEnd)) {
			source.sendFailure(Component.literal("这条线的另一个端点标在别的维度，先 /rail pos clear"));
			return 0;
		}
		if (start) {
			line.startX = sx;
			line.startZ = sz;
			line.hasStart = true;
		} else {
			line.endX = sx;
			line.endZ = sz;
			line.hasEnd = true;
		}
		line.dimension = dimension;
		line.corners = new ArrayList<>();
		line.summary = "";
		line.status = "IDLE";
		RailStore.save(source.getServer(), TwinRail.state(source.getServer()));
		String what = start ? "起点" : "终点";
		source.sendSuccess(() -> Component.literal("已设定" + what + "：(" + sx + ", " + sz + ")（落在 " + cx + "," + cz
				+ " 号 16×16 格子的中心），需要时可用 /rail pos " + (start ? "start" : "end") + " x z 精确指定"), true);
		return 1;
	}

	private static int clearPos(CommandContext<CommandSourceStack> context) {
		if (BuildService.isRunning()) {
			context.getSource().sendFailure(Component.literal("正在施工中，先用 /rail stop 停止"));
			return 0;
		}
		RailStore.LineData line = TwinRail.state(context.getSource().getServer()).activeLine();
		line.hasStart = false;
		line.hasEnd = false;
		line.corners = new ArrayList<>();
		line.summary = "";
		line.status = "IDLE";
		line.dimension = "";
		RailStore.save(context.getSource().getServer(), TwinRail.state(context.getSource().getServer()));
		context.getSource().sendSuccess(() -> Component.literal("已清空起点和终点"), true);
		return 1;
	}

	private static int plan(CommandContext<CommandSourceStack> context) {
		CommandSourceStack source = context.getSource();
		MinecraftServer server = source.getServer();
		RailStore.LineData line = TwinRail.state(server).activeLine();
		if (BuildService.isRunning()) {
			source.sendFailure(Component.literal("正在施工中，先用 /rail stop 停止"));
			return 0;
		}
		if (!line.readyToPlan()) {
			source.sendFailure(Component.literal("先用 /rail pos start 和 /rail pos end 标出起点和终点"));
			return 0;
		}
		ServerLevel level = source.getLevel();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			source.sendFailure(Component.literal("起点和终点标在另一个维度，请在那个维度里执行 /rail plan"));
			return 0;
		}
		int scx = AStarPlanner.cell(line.startX);
		int scz = AStarPlanner.cell(line.startZ);
		int ecx = AStarPlanner.cell(line.endX);
		int ecz = AStarPlanner.cell(line.endZ);
		if (scx == ecx && scz == ecz) {
			source.sendFailure(Component.literal("起点和终点在同一个 16×16 格子里，请隔远一些"));
			return 0;
		}
		McTerrain terrain = new McTerrain(level);
		AStarPlanner.Result route = AStarPlanner.plan(scx, scz, ecx, ecz, terrain);
		if (route == null) {
			source.sendFailure(Component.literal("找不到可行的线路（搜索范围太大或地形太差），试试把起终点挪一挪"));
			return 0;
		}
		LinePlan plan = LinePlan.compute(route.corners(), terrain);
		if (plan == null) {
			source.sendFailure(Component.literal("纵断面规划失败（地形起伏过大），试试把起终点挪一挪"));
			return 0;
		}
		line.corners = new ArrayList<>(route.corners());
		line.summary = plan.stats.summary();
		line.status = "PLANNED";
		line.dimension = dimension;
		RailStore.save(server, TwinRail.state(server));
		source.sendSuccess(() -> Component.literal("规划完成：" + plan.stats.summary() + "（搜索了 " + route.explored()
				+ " 个格子；拐点 " + route.corners().size() + " 个）。确认后 /rail build 开始铺设"), true);
		return 1;
	}

	private static int build(CommandContext<CommandSourceStack> context) {
		CommandSourceStack source = context.getSource();
		MinecraftServer server = source.getServer();
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (BuildService.isRunning()) {
			source.sendFailure(Component.literal("已经在施工了（/rail status 查看进度，/rail stop 停止）"));
			return 0;
		}
		if (line.corners == null || line.corners.size() < 2) {
			source.sendFailure(Component.literal("还没有规划，先 /rail plan"));
			return 0;
		}
		ServerLevel level = source.getLevel();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			source.sendFailure(Component.literal("线路规划在另一个维度，请在那个维度里执行 /rail build"));
			return 0;
		}
		LinePlan plan = LinePlan.compute(line.corners, new McTerrain(level));
		if (plan == null) {
			source.sendFailure(Component.literal("按当前地形重新计算线路失败，请重新 /rail plan"));
			return 0;
		}
		String error = BuildService.start(server, level, state, line, plan);
		if (error != null) {
			source.sendFailure(Component.literal(error));
			return 0;
		}
		source.sendSuccess(() -> Component.literal("开始施工：" + line.name + "，" + plan.stats.summary()
				+ "。方块改动前会先备份，/rail stop 可中途停止，/rail undo 可撤销"), true);
		return 1;
	}

	private static int stop(CommandContext<CommandSourceStack> context) {
		if (BuildService.stop(context.getSource().getServer(), "手动停止")) {
			context.getSource().sendSuccess(() -> Component.literal("已停止施工，已铺部分保留"), true);
			return 1;
		}
		context.getSource().sendFailure(Component.literal("当前没有在施工"));
		return 0;
	}

	private static int status(CommandContext<CommandSourceStack> context) {
		CommandSourceStack source = context.getSource();
		MinecraftServer server = source.getServer();
		RailStore.LineData line = TwinRail.state(server).activeLine();
		StringBuilder text = new StringBuilder();
		text.append("TwinRail [").append(line.name).append("] 状态 ").append(line.status);
		if (line.hasStart) {
			text.append("；起点 (").append(line.startX).append(", ").append(line.startZ).append(")");
		}
		if (line.hasEnd) {
			text.append("；终点 (").append(line.endX).append(", ").append(line.endZ).append(")");
		}
		if (!line.summary.isEmpty()) {
			text.append("；").append(line.summary);
		}
		String progress = BuildService.progress();
		if (progress != null) {
			text.append("；").append(progress);
		}
		Component message = Component.literal(text.toString());
		source.sendSuccess(() -> message, false);
		return 1;
	}

	private static int undo(CommandContext<CommandSourceStack> context) {
		CommandSourceStack source = context.getSource();
		MinecraftServer server = source.getServer();
		if (BuildService.isRunning()) {
			source.sendFailure(Component.literal("正在施工中，先 /rail stop 再 /rail undo"));
			return 0;
		}
		Snapshot snapshot = Snapshot.load(server);
		if (snapshot == null || snapshot.size() == 0) {
			source.sendFailure(Component.literal("没有可撤销的施工备份"));
			return 0;
		}
		ServerLevel level = source.getLevel();
		if (!snapshot.dimension.isEmpty()) {
			ServerLevel found = null;
			for (ServerLevel candidate : server.getAllLevels()) {
				if (candidate.dimension().identifier().toString().equals(snapshot.dimension)) {
					found = candidate;
					break;
				}
			}
			if (found == null) {
				source.sendFailure(Component.literal("备份所在维度不存在，无法撤销"));
				return 0;
			}
			level = found;
		}
		int restored = snapshot.restore(level);
		Snapshot.delete(server);
		RailStore.LineData line = TwinRail.state(server).activeLine();
		line.status = "UNDONE";
		RailStore.save(server, TwinRail.state(server));
		source.sendSuccess(() -> Component.literal("已撤销：" + snapshot.line + "，恢复 " + restored + " 格原方块"), true);
		return 1;
	}
}
