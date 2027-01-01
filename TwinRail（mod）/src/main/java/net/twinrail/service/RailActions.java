package net.twinrail.service;

import java.util.ArrayList;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.twinrail.TwinRail;
import net.twinrail.build.BuildService;
import net.twinrail.build.Snapshot;
import net.twinrail.data.RailStore;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.McTerrain;

/** The planning and building operations behind both the /rail commands and the planner item. */
public final class RailActions {
	public record Result(boolean ok, String message) {
	}

	private RailActions() {
	}

	private static Result fail(String message) {
		return new Result(false, message);
	}

	private static Result ok(String message) {
		return new Result(true, message);
	}

	/** Sets start or end, snapping to the center of the 16x16 cell containing (x, z). */
	public static Result setPos(MinecraftServer server, ServerLevel level, boolean start, int x, int z) {
		if (BuildService.isRunning()) {
			return fail("正在施工中，先停止施工后再改起终点");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int cx = AStarPlanner.cell(x);
		int cz = AStarPlanner.cell(z);
		int sx = AStarPlanner.center(cx);
		int sz = AStarPlanner.center(cz);
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension) && (line.hasStart || line.hasEnd)) {
			return fail("这条线的另一个端点标在别的维度，先清空起终点");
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
		RailStore.save(server, state);
		String what = start ? "起点" : "终点";
		return ok("已设定" + what + "：(" + sx + ", " + sz + ")（落在 " + cx + "," + cz + " 号 16×16 格子的中心）");
	}

	public static Result clearPos(MinecraftServer server) {
		if (BuildService.isRunning()) {
			return fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		line.hasStart = false;
		line.hasEnd = false;
		line.corners = new ArrayList<>();
		line.summary = "";
		line.status = "IDLE";
		line.dimension = "";
		RailStore.save(server, state);
		return ok("已清空起点和终点");
	}

	public static Result plan(MinecraftServer server, ServerLevel level) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (BuildService.isRunning()) {
			return fail("正在施工中，先停止施工");
		}
		if (!line.readyToPlan()) {
			return fail("还没有标好起点和终点");
		}
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return fail("起点和终点标在另一个维度，请到那个维度里再规划");
		}
		int scx = AStarPlanner.cell(line.startX);
		int scz = AStarPlanner.cell(line.startZ);
		int ecx = AStarPlanner.cell(line.endX);
		int ecz = AStarPlanner.cell(line.endZ);
		if (scx == ecx && scz == ecz) {
			return fail("起点和终点在同一个 16×16 格子里，请隔远一些");
		}
		McTerrain terrain = new McTerrain(level);
		AStarPlanner.Result route = AStarPlanner.plan(scx, scz, ecx, ecz, terrain);
		if (route == null) {
			return fail("找不到可行的线路（搜索范围太大或地形太差），试试把起终点挪一挪");
		}
		LinePlan plan = LinePlan.compute(route.corners(), terrain);
		if (plan == null) {
			return fail("纵断面规划失败（地形起伏过大），试试把起终点挪一挪");
		}
		line.corners = new ArrayList<>(route.corners());
		line.summary = plan.stats.summary();
		line.status = "PLANNED";
		line.dimension = dimension;
		RailStore.save(server, state);
		return ok("规划完成：" + plan.stats.summary() + "（搜索了 " + route.explored() + " 个格子；拐点 "
				+ route.corners().size() + " 个）");
	}

	public static Result build(MinecraftServer server, ServerLevel level) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (BuildService.isRunning()) {
			return fail("已经在施工了（/rail status 查看进度，/rail stop 停止）");
		}
		if (line.corners == null || line.corners.size() < 2) {
			return fail("还没有规划，先规划一次");
		}
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return fail("线路规划在另一个维度，请到那个维度里再施工");
		}
		LinePlan plan = LinePlan.compute(line.corners, new McTerrain(level));
		if (plan == null) {
			return fail("按当前地形重新计算线路失败，请重新规划");
		}
		String error = BuildService.start(server, level, state, line, plan);
		if (error != null) {
			return fail(error);
		}
		return ok("开始施工：" + line.name + "，" + plan.stats.summary()
				+ "。方块改动前会先备份，/rail stop 可中途停止，/rail undo 可撤销");
	}

	public static Result stop(MinecraftServer server) {
		if (BuildService.stop(server, "手动停止")) {
			return ok("已停止施工，已铺部分保留");
		}
		return fail("当前没有在施工");
	}

	public static String status(MinecraftServer server) {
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
		return text.toString();
	}

	public static Result undo(MinecraftServer server, ServerLevel fallback) {
		if (BuildService.isRunning()) {
			return fail("正在施工中，先停止施工再撤销");
		}
		Snapshot snapshot = Snapshot.load(server);
		if (snapshot == null || snapshot.size() == 0) {
			return fail("没有可撤销的施工备份");
		}
		ServerLevel level = fallback;
		if (!snapshot.dimension.isEmpty()) {
			ServerLevel found = null;
			for (ServerLevel candidate : server.getAllLevels()) {
				if (candidate.dimension().identifier().toString().equals(snapshot.dimension)) {
					found = candidate;
					break;
				}
			}
			if (found == null) {
				return fail("备份所在维度不存在，无法撤销");
			}
			level = found;
		}
		int restored = snapshot.restore(level);
		Snapshot.delete(server);
		RailStore.LineData line = TwinRail.state(server).activeLine();
		line.status = "UNDONE";
		RailStore.save(server, TwinRail.state(server));
		return ok("已撤销：" + snapshot.line + "，恢复 " + restored + " 格原方块");
	}
}
