package net.twinrail.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.twinrail.TwinRail;
import net.twinrail.build.BuildService;
import net.twinrail.build.Snapshot;
import net.twinrail.data.RailStore;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.plan.Geometry;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.McTerrain;
import net.twinrail.plan.Point;

/** The planning and building operations behind the items, the map screen and the /rail commands. */
public final class RailActions {
	/** Rectangle corner A chosen with sneak+left-click with the map item, per player. */
	private static final Map<UUID, int[]> RECT_A = new HashMap<>();

	public record Result(boolean ok, String message) {
		public static Result fail(String message) {
			return new Result(false, message);
		}

		public static Result ok(String message) {
			return new Result(true, message);
		}
	}

	private RailActions() {
	}

	/** Drops per-session state (rectangle corner A) when a server starts. */
	public static void resetSession() {
		RECT_A.clear();
	}

	public static Result setPos(MinecraftServer server, ServerLevel level, boolean start, int x, int z) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工后再改起终点");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int cx = AStarPlanner.cell(x);
		int cz = AStarPlanner.cell(z);
		int sx = AStarPlanner.center(cx);
		int sz = AStarPlanner.center(cz);
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension) && (line.hasStart || line.hasEnd)) {
			return Result.fail("这条线的另一个端点标在别的维度，先清空起终点");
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
		line.materials = "";
		line.buildIndex = 0;
		line.status = "IDLE";
		RailStore.save(server, state);
		String what = start ? "起点" : "终点";
		return Result.ok("已设定" + what + "：(" + sx + ", " + sz + ")（落在 " + cx + "," + cz + " 号 16×16 格子的中心）");
	}

	public static Result clearPos(MinecraftServer server) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		line.hasStart = false;
		line.hasEnd = false;
		line.corners = new ArrayList<>();
		line.summary = "";
		line.materials = "";
		line.buildIndex = 0;
		line.status = "IDLE";
		line.dimension = "";
		RailStore.save(server, state);
		return Result.ok("已清空起点和终点");
	}

	/** Plans the line while avoiding the forbidden cells; the corridor check adds cells and retries. */
	public static Result plan(MinecraftServer server, ServerLevel level) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		if (!line.readyToPlan()) {
			return Result.fail("还没有标好起点和终点");
		}
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("起点和终点标在另一个维度，请到那个维度里再规划");
		}
		int scx = AStarPlanner.cell(line.startX);
		int scz = AStarPlanner.cell(line.startZ);
		int ecx = AStarPlanner.cell(line.endX);
		int ecz = AStarPlanner.cell(line.endZ);
		if (scx == ecx && scz == ecz) {
			return Result.fail("起点和终点在同一个 16×16 格子里，请隔远一些");
		}
		Set<Long> forbidden = forbiddenCells(line);
		if (forbidden.contains(RailStore.cellKey(scx, scz)) || forbidden.contains(RailStore.cellKey(ecx, ecz))) {
			return Result.fail("起点或终点所在的格子被标成了禁行区，先把它擦掉");
		}
		McTerrain terrain = new McTerrain(level);
		Set<Long> extraBlocked = new HashSet<>();
		List<Point> corners = null;
		AStarPlanner.Result route = null;
		for (int attempt = 0; attempt < 4 && corners == null; attempt++) {
			Set<Long> blocked = new HashSet<>(forbidden);
			blocked.addAll(extraBlocked);
			route = AStarPlanner.plan(scx, scz, ecx, ecz, terrain,
					(cx, cz) -> blocked.contains(RailStore.cellKey(cx, cz)));
			if (route == null) {
				if (extraBlocked.isEmpty()) {
					return Result.fail("找不到可行的线路（搜索范围太大或地形太差），试试把起终点挪一挪或放宽禁行区");
				}
				return Result.fail("禁行区把线路挡住了，擦掉一部分禁行区再试");
			}
			Set<Long> touches = corridorCells(route.corners());
			touches.retainAll(forbidden);
			touches.removeAll(extraBlocked);
			if (touches.isEmpty()) {
				corners = route.corners();
			} else {
				extraBlocked.addAll(touches);
			}
		}
		if (corners == null) {
			return Result.fail("线路总是贴着禁行区（走廊校验未通过），把禁行区往旁边挪一格再试");
		}
		LinePlan plan = LinePlan.compute(corners, terrain);
		if (plan == null) {
			return Result.fail("纵断面规划失败（地形起伏过大），试试把起终点挪一挪");
		}
		List<Point> oldCorners = line.corners == null ? List.of() : new ArrayList<>(line.corners);
		line.corners = new ArrayList<>(corners);
		line.summary = plan.stats.summary();
		line.materials = plan.materials();
		line.status = "PLANNED";
		line.dimension = dimension;
		RailStore.save(server, state);
		String diff = oldCorners.size() < 2 ? "" : "；" + describeDiff(oldCorners, corners);
		return Result.ok("规划完成：" + line.summary + "（搜索了 " + route.explored() + " 个格子；拐点 "
				+ corners.size() + " 个）" + diff + "。" + line.materials);
	}

	/** Counts how many 16x16 cells the new route uses differently from the old one. */
	private static String describeDiff(List<Point> oldCorners, List<Point> newCorners) {
		Set<Long> before = routeCells(oldCorners);
		Set<Long> after = routeCells(newCorners);
		Set<Long> diff = new HashSet<>(before);
		diff.removeAll(after);
		Set<Long> added = new HashSet<>(after);
		added.removeAll(before);
		int changed = diff.size() + added.size();
		if (changed == 0) {
			return "路线与上次一致";
		}
		return "路线有变化：另有 " + added.size() + " 格，弃用 " + diff.size() + " 格（与旧线不同）";
	}

	private static Set<Long> routeCells(List<Point> corners) {
		Set<Long> cells = new HashSet<>();
		if (corners.size() < 2) {
			return cells;
		}
		addCells(cells, corners, 0);
		return cells;
	}

	/** All cells touched by both tracks plus a 1-block corridor around them. */
	private static Set<Long> corridorCells(List<Point> corners) {
		Set<Long> cells = new HashSet<>();
		addCells(cells, corners, 1);
		return cells;
	}

	private static void addCells(Set<Long> cells, List<Point> corners, int margin) {
		for (Point p : Geometry.blocks(corners)) {
			addAround(cells, p, margin);
		}
		List<Point> left = Geometry.offsetLeft(corners, LinePlan.TRACK_GAP);
		if (left.size() >= 2) {
			for (Point p : Geometry.blocks(left)) {
				addAround(cells, p, margin);
			}
		}
	}

	private static void addAround(Set<Long> cells, Point p, int margin) {
		int x0 = AStarPlanner.cell(p.x - margin);
		int x1 = AStarPlanner.cell(p.x + margin);
		int z0 = AStarPlanner.cell(p.z - margin);
		int z1 = AStarPlanner.cell(p.z + margin);
		for (int cx = x0; cx <= x1; cx++) {
			for (int cz = z0; cz <= z1; cz++) {
				cells.add(RailStore.cellKey(cx, cz));
			}
		}
	}

	public static Result build(MinecraftServer server, ServerLevel level) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (BuildService.isRunning()) {
			return Result.fail("已经在施工了（/rail status 查看进度，/rail stop 停止）");
		}
		if (line.corners == null || line.corners.size() < 2) {
			return Result.fail("还没有规划，先规划一次");
		}
		if ("IDLE".equals(line.status)) {
			return Result.fail("起终点或禁行区改过了，先重新规划再施工");
		}
		if ("STOPPED".equals(line.status)) {
			return Result.fail("上次施工暂停了：用续建（/rail resume 或规划仪右键 / 地图“暂停/继续”）接着铺，或先 /rail undo 撤销");
		}
		if ("BLOCKED".equals(line.status)) {
			return Result.fail("上次施工被玩家方块挡住而暂停：移开后先 /rail undo 撤销，再重新施工");
		}
		if ("STOPPED".equals(line.status)) {
			return Result.fail("上次施工暂停了：用续建（/rail resume 或规划仪右键 / 地图“暂停/继续”）接着铺，或先 /rail undo 撤销");
		}
		if ("BLOCKED".equals(line.status)) {
			return Result.fail("上次施工被玩家方块挡住而暂停：移开后先 /rail undo 撤销，再重新施工");
		}
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("线路规划在另一个维度，请到那个维度里再施工");
		}
		LinePlan plan = LinePlan.compute(line.corners, new McTerrain(level));
		if (plan == null) {
			return Result.fail("按当前地形重新计算线路失败，请重新规划");
		}
		String error = BuildService.start(server, level, state, line, plan);
		if (error != null) {
			return Result.fail(error);
		}
		return Result.ok("开始施工：" + line.name + "，" + line.summary
				+ "。方块改动前会先备份，/rail stop 可中途停止，/rail undo 可撤销");
	}

	/** Continues a build that was stopped midway, keeping the backup from the first part. */
	public static Result resume(MinecraftServer server, ServerLevel level) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (BuildService.isRunning()) {
			return Result.fail("已经在施工了（/rail status 查看进度，/rail stop 停止）");
		}
		if (!"STOPPED".equals(line.status)) {
			return Result.fail("现在没有暂停的施工可以继续");
		}
		if (line.corners == null || line.corners.size() < 2) {
			return Result.fail("还没有规划，先规划一次");
		}
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("线路规划在另一个维度，请到那个维度里再继续施工");
		}
		LinePlan plan = LinePlan.compute(line.corners, new McTerrain(level));
		if (plan == null) {
			return Result.fail("按当前地形重新计算线路失败，请重新规划");
		}
		int from = line.buildIndex;
		String error = BuildService.resume(server, level, state, line, plan);
		if (error != null) {
			return Result.fail(error);
		}
		return Result.ok("继续施工：" + line.name + "（从第 " + from + " 个区块接着铺）");
	}

	public static Result stop(MinecraftServer server) {
		if (BuildService.stop(server, "手动停止")) {
			return Result.ok("已暂停施工，已铺部分保留；右键规划仪或 /rail resume 可继续，/rail undo 可撤销");
		}
		return Result.fail("当前没有在施工");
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
		if (line.forbidden != null && !line.forbidden.isEmpty()) {
			text.append("；禁行 ").append(line.forbidden.size()).append(" 格");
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
			return Result.fail("正在施工中，先停止施工再撤销");
		}
		Snapshot snapshot = Snapshot.load(server);
		if (snapshot == null || snapshot.size() == 0) {
			return Result.fail("没有可撤销的施工备份");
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
				return Result.fail("备份所在维度不存在，无法撤销");
			}
			level = found;
		}
		int restored = snapshot.restore(level);
		Snapshot.delete(server);
		RailStore.LineData line = TwinRail.state(server).activeLine();
		line.status = "UNDONE";
		line.buildIndex = 0;
		if (line.built != null) {
			line.built.clear();
		}
		RailStore.save(server, TwinRail.state(server));
		return Result.ok("已撤销：" + snapshot.line + "，恢复 " + restored + " 格原方块");
	}

	// ---- Forbidden cells ----

	public static Set<Long> forbiddenCells(RailStore.LineData line) {
		Set<Long> cells = new HashSet<>();
		if (line.forbidden == null) {
			return cells;
		}
		for (String text : line.forbidden) {
			int comma = text.indexOf(',');
			if (comma <= 0) {
				continue;
			}
			try {
				int cx = Integer.parseInt(text.substring(0, comma).trim());
				int cz = Integer.parseInt(text.substring(comma + 1).trim());
				cells.add(RailStore.cellKey(cx, cz));
			} catch (NumberFormatException ignored) {
				// Skip a malformed entry instead of breaking planning.
			}
		}
		return cells;
	}

	private static void afterForbiddenChange(RailStore.LineData line) {
		if ("PLANNED".equals(line.status) || "UNDONE".equals(line.status)) {
			line.status = "IDLE";
			line.summary = "";
			line.materials = "";
		}
	}

	/** Adds or removes one 16x16 cell. */
	public static Result setForbidden(MinecraftServer server, ServerLevel level, int cx, int cz, boolean forbid) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改禁行区");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("这条线在另一个维度，请到那个维度里标禁行区");
		}
		line.dimension = dimension;
		String text = RailStore.cellText(cx, cz);
		boolean present = line.forbidden.remove(text);
		String message;
		if (forbid) {
			if (!present) {
				line.forbidden.add(text);
			}
			message = "已标记禁行格子 (" + cx + ", " + cz + ")";
		} else {
			if (!present) {
				return Result.ok("格子 (" + cx + ", " + cz + ") 本来就不是禁行区");
			}
			message = "已擦除禁行格子 (" + cx + ", " + cz + ")";
		}
		afterForbiddenChange(line);
		RailStore.save(server, state);
		message += "；现有禁行 " + line.forbidden.size() + " 格" + replanHint(line);
		return Result.ok(message);
	}

	/** Reminder appended to forbidden edits when the planned route is now out of date. */
	private static String replanHint(RailStore.LineData line) {
		if (line.readyToPlan() && "IDLE".equals(line.status)) {
			return "。禁行区变了，记得重新规划";
		}
		return "";
	}

	public static Result clearForbidden(MinecraftServer server) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int count = line.forbidden.size();
		line.forbidden.clear();
		afterForbiddenChange(line);
		RailStore.save(server, state);
		return Result.ok(count == 0 ? "本来就没有禁行区" : "已清空禁行区（" + count + " 格），记得重新规划");
	}

	/** Sneak+left-click with the map item: rememember corner A of a rectangle. */
	public static Result rectCornerA(MinecraftServer server, ServerLevel level, Player player, int x, int z) {
		int cx = AStarPlanner.cell(x);
		int cz = AStarPlanner.cell(z);
		RECT_A.put(player.getUUID(), new int[] { cx, cz });
		return Result.ok("已记下矩形角 A：格子 (" + cx + ", " + cz + ") 即区域 x=" + cx * 16 + ".." + (cx * 16 + 15)
				+ ", z=" + cz * 16 + ".." + (cz * 16 + 15) + "。潜行+右键点对角 B 完成圈选");
	}

	/** Sneak+right-click with the map item: marks (or erases) every cell of the rectangle A..B. */
	public static Result rectCornerB(MinecraftServer server, ServerLevel level, Player player, int x, int z) {
		int[] a = RECT_A.get(player.getUUID());
		if (a == null) {
			return Result.fail("还没有选角 A：先潜行+左键点矩形的一个角");
		}
		Result result = toggleRect(server, level, a[0], a[1], AStarPlanner.cell(x), AStarPlanner.cell(z));
		if (result.ok()) {
			RECT_A.remove(player.getUUID());
		}
		return result;
	}

	/** Corner A of the rectangle this player is picking with the map item, or null. */
	public static int[] cornerA(Player player) {
		return RECT_A.get(player.getUUID());
	}

	/** Marks every cell in a square around the player's own cell as forbidden (radius 1 = 3x3, 2 = 5x5). */
	public static Result forbidAround(MinecraftServer server, ServerLevel level, Player player, int radius) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改禁行区");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("这条线在另一个维度，请到那个维度里标禁行区");
		}
		line.dimension = dimension;
		int ccx = AStarPlanner.cell(player.getBlockX());
		int ccz = AStarPlanner.cell(player.getBlockZ());
		Set<String> current = new HashSet<>(line.forbidden);
		int added = 0;
		for (int cx = ccx - radius; cx <= ccx + radius; cx++) {
			for (int cz = ccz - radius; cz <= ccz + radius; cz++) {
				String text = RailStore.cellText(cx, cz);
				if (current.add(text)) {
					line.forbidden.add(text);
					added++;
				}
			}
		}
		afterForbiddenChange(line);
		RailStore.save(server, state);
		int side = radius * 2 + 1;
		if (added == 0) {
			return Result.ok("以你为中心的 " + side + "×" + side + " 禁行区已经标过了；现有禁行 " + line.forbidden.size()
					+ " 格");
		}
		return Result.ok("已标记以你为中心的 " + side + "×" + side + " 禁行区（新加 " + added + " 格）；现有禁行 "
				+ line.forbidden.size() + " 格" + replanHint(line));
	}

	/** All cells between the two corner cells: marked forbidden, or erased if every one is already forbidden. */
	public static Result toggleRect(MinecraftServer server, ServerLevel level, int acx, int acz, int bcx, int bcz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改禁行区");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("这条线在另一个维度，请到那个维度里标禁行区");
		}
		line.dimension = dimension;
		int x0 = Math.min(acx, bcx);
		int x1 = Math.max(acx, bcx);
		int z0 = Math.min(acz, bcz);
		int z1 = Math.max(acz, bcz);
		int total = (x1 - x0 + 1) * (z1 - z0 + 1);
		List<String> texts = new ArrayList<>();
		boolean allPresent = true;
		Set<String> current = new HashSet<>(line.forbidden);
		for (int cx = x0; cx <= x1; cx++) {
			for (int cz = z0; cz <= z1; cz++) {
				String text = RailStore.cellText(cx, cz);
				texts.add(text);
				if (!current.contains(text)) {
					allPresent = false;
				}
			}
		}
		boolean erase = allPresent;
		if (erase) {
			line.forbidden.removeAll(texts);
		} else {
			for (String text : texts) {
				if (!current.contains(text)) {
					line.forbidden.add(text);
				}
			}
		}
		afterForbiddenChange(line);
		RailStore.save(server, state);
		String area = "格子 (" + x0 + ".." + x1 + ", " + z0 + ".." + z1 + ") 共 " + total + " 格";
		String message = erase ? "已擦除矩形禁行区：" + area : "已标记矩形禁行区：" + area;
		return Result.ok(message + "；现有禁行 " + line.forbidden.size() + " 格" + replanHint(line));
	}

	// ---- Multiple lines ----

	public static Result lineList(MinecraftServer server) {
		RailStore.State state = TwinRail.state(server);
		StringBuilder text = new StringBuilder("线路列表：");
		for (int i = 0; i < state.lines.size(); i++) {
			RailStore.LineData line = state.lines.get(i);
			if (i > 0) {
				text.append("；");
			}
			text.append(i + 1).append(". ").append(line.name);
			if (i == state.active) {
				text.append("（当前）");
			}
			text.append(" [").append(line.status).append("]");
		}
		return Result.ok(text.toString());
	}

	public static Result lineNew(MinecraftServer server, String name) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = new RailStore.LineData();
		line.name = name == null || name.isBlank() ? (state.lines.size() + 1) + " 号线" : name.trim();
		state.lines.add(line);
		state.active = state.lines.size() - 1;
		RailStore.save(server, state);
		return Result.ok("已新建并切换到线路：" + line.name + "（第 " + state.lines.size() + " 条）");
	}

	public static Result lineUse(MinecraftServer server, int number) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		if (number < 1 || number > state.lines.size()) {
			return Result.fail("没有第 " + number + " 条线路（/rail line list 查看）");
		}
		state.active = number - 1;
		RailStore.save(server, state);
		return Result.ok("已切换到线路：" + state.activeLine().name);
	}

	/** Switches to the previous (-1) or next (+1) line, wrapping around. */
	public static Result lineStep(MinecraftServer server, int delta) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		int count = state.lines.size();
		if (count <= 1) {
			return Result.ok("现在只有一条线路：" + state.activeLine().name + "（用 /rail line new 新建）");
		}
		state.active = Math.floorMod(state.active + delta, count);
		RailStore.save(server, state);
		return Result.ok("已切换到线路：" + state.activeLine().name + "（第 " + (state.active + 1) + "/" + count + " 条）");
	}

	public static Result lineRename(MinecraftServer server, String name) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		if (name == null || name.isBlank()) {
			return Result.fail("名字不能为空");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String old = line.name;
		line.name = name.trim();
		RailStore.save(server, state);
		return Result.ok("线路已改名：" + old + " → " + line.name);
	}

}
