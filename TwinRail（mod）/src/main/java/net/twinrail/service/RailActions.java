package net.twinrail.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.twinrail.TwinRail;
import net.twinrail.build.BuildService;
import net.twinrail.build.BuildStyle;
import net.twinrail.build.MaterialAudit;
import net.twinrail.build.Snapshot;
import net.twinrail.data.RailStore;
import net.twinrail.network.ProjectionPayload;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.plan.ColumnSource;
import net.twinrail.plan.Geometry;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.McTerrain;
import net.twinrail.plan.Point;
import net.twinrail.plan.Section;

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
		// A line that has never actually been built (built empty, e.g. a survival build attempt that failed
		// on missing materials) is still the same line: changing its start/end edits it in place.
		// A line that already has built chunks has its own data and stays untouched: changing its start/end
		// starts a fresh line (next auto number) and switches to it.
		String switchedTo = "";
		boolean builtLine = hasBuilt(line);
		boolean pointChanged = start ? (!line.hasStart || line.startX != sx || line.startZ != sz)
				: (!line.hasEnd || line.endX != sx || line.endZ != sz);
		if (builtLine && pointChanged) {
			String oldName = line.displayName();
			RailStore.LineData fresh = new RailStore.LineData();
			fresh.code = RailStore.nextCode(state);
			fresh.dimension = dimension;
			state.lines.add(fresh);
			state.active = state.lines.size() - 1;
			line = fresh;
			switchedTo = "「" + oldName + "」已经施工过，已建部分和起终点保持原样；新起终点放到新线路「"
					+ line.displayName() + "」并切过去；";
		}
		boolean pointWillChange = start ? (!line.hasStart || line.startX != sx || line.startZ != sz)
				: (!line.hasEnd || line.endX != sx || line.endZ != sz);
		if (pointWillChange) {
			pushMarks(state, line);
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
		boolean hadOld = line.corners != null && line.corners.size() >= 2;
		line.dimension = dimension;
		// Keep corners/summary/materials so the old line stays drawn until the next plan overwrites them.
		line.alternates = new ArrayList<>();
		line.buildIndex = 0;
		line.status = "IDLE";
		RailStore.save(server, state);
		String what = start ? "起点" : "终点";
		return Result.ok(switchedTo + "已设定" + what + "：(" + sx + ", " + sz + ")（落在 " + cx + "," + cz
				+ " 号 16×16 格子的中心）"
				+ (hadOld ? "；旧线路仍显示，重新规划后更新" : "")
				+ (!switchedTo.isEmpty() ? (start ? "；接着标终点再点「重新规划」" : "；接着标起点再点「重新规划」") : ""));
	}

	public static Result clearPos(MinecraftServer server) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (line.hasStart || line.hasEnd) {
			pushMarks(state, line);
		}
		line.hasStart = false;
		line.hasEnd = false;
		// Keep corners/summary so the drawn line stays on the map; replanning overwrites them anyway.
		line.buildIndex = 0;
		line.status = "IDLE";
		RailStore.save(server, state);
		return Result.ok("已清空起点和终点（旧线路仍显示，重设后重新规划即可覆盖）");
	}

	/** Plans the line (start -> waypoints -> end) avoiding forbidden cells; the corridor check adds cells and retries. */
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
		if (scx == ecx && scz == ecz && line.waypoints.isEmpty()) {
			return Result.fail("起点和终点在同一个 16×16 格子里，请隔远一些");
		}
		Set<Long> forbidden = forbiddenCells(state);
		Set<Long> soft = softCells(state);
		// Anchor cells: start, ordered waypoints, end. A* runs one segment per consecutive pair.
		List<int[]> anchors = new ArrayList<>();
		anchors.add(new int[] { scx, scz });
		for (String text : line.waypoints) {
			int[] cell = parseCell(text);
			if (cell != null) {
				anchors.add(cell);
			}
		}
		anchors.add(new int[] { ecx, ecz });
		if (anchors.size() > 18) {
			return Result.fail("途经点太多（最多 16 个），先清掉一些");
		}
		for (int[] cell : anchors) {
			if (forbidden.contains(RailStore.cellKey(cell[0], cell[1]))) {
				return Result.fail("起点/终点/途经点所在的格子被标成了硬禁行区，先把它擦掉");
			}
		}
		for (int i = 1; i < anchors.size(); i++) {
			if (anchors.get(i)[0] == anchors.get(i - 1)[0] && anchors.get(i)[1] == anchors.get(i - 1)[1]) {
				return Result.fail("有相邻两个锚点在同一个格子里（起点/途经点/终点重合）");
			}
		}
		McTerrain terrain = new McTerrain(level);
		Set<Long> autoSoft = autoWaterCells(line, anchors, forbidden, soft, terrain);
		// Water is priced by AStarPlanner's water penalty (~3x land), not as a soft-avoid cell: the automatic
		// water scan stays only as a map hint. Player-marked soft cells keep their heavy penalty.
		Set<Long> softAll = new HashSet<>(soft);
		Set<Long> extraBlocked = new HashSet<>();
		List<Point> corners = null;
		int explored = 0;
		for (int attempt = 0; attempt < 4 && corners == null; attempt++) {
			Set<Long> blocked = new HashSet<>(forbidden);
			blocked.addAll(extraBlocked);
			List<Point> joined = new ArrayList<>();
			java.util.function.BiPredicate<Integer, Integer> isBlocked =
					(cx, cz) -> blocked.contains(RailStore.cellKey(cx, cz));
			boolean failed = false;
			for (int i = 1; i < anchors.size() && !failed; i++) {
				int[] a = anchors.get(i - 1);
				int[] b = anchors.get(i);
				AStarPlanner.Result seg = AStarPlanner.plan(a[0], a[1], b[0], b[1], terrain, isBlocked, softAll,
						AStarPlanner.Params.STANDARD);
				if (seg == null) {
					failed = true;
					break;
				}
				explored += seg.explored();
				if (!joined.isEmpty()) {
					joined.remove(joined.size() - 1); // segment joints overlap on one corner
				}
				joined.addAll(seg.corners());
			}
			if (failed) {
				if (extraBlocked.isEmpty()) {
					return Result.fail("找不到可行的线路（搜索范围太大、地形太差或途经点把路堵住了），试试挪动锚点或放宽禁行区");
				}
				return Result.fail("禁行区把线路挡住了，擦掉一部分禁行区再试");
			}
			if (Geometry.selfOverlaps(joined)) {
				return Result.fail("线路会原路折返或与自己重叠（常见原因：起点和终点标在同一格，或途经点让线路折了回去），"
						+ "双线没法这样修；把起点、终点或途经点挪开一格再规划");
			}
			Set<Long> touches = corridorCells(joined);
			touches.retainAll(forbidden);
			touches.removeAll(extraBlocked);
			if (touches.isEmpty()) {
				corners = joined;
			} else {
				extraBlocked.addAll(touches);
			}
		}
		if (corners == null) {
			return Result.fail("线路总是贴着禁行区（走廊校验未通过），把禁行区往旁边挪一格再试");
		}
		// Neighbouring lines whose end coincides with either end of this route are really one line: chain
		// them together whatever their direction (an end may join another line's head or tail; a route may
		// also bridge two different lines). A junction (break mark) at the joint blocks the chain.
		Point routeStart = corners.get(0);
		Point routeEnd = corners.get(corners.size() - 1);
		// A line whose end meets another line's end (built or not) joins it into one line. The built part of
		// the other line stays untouched: its chunks are frozen on merge and its footprint is not an obstacle
		// for the joined route, so the new part meets it at the shared end without being lifted.
		RailStore.LineData linkBefore = hasBuilt(line) ? null : findEndLink(state, line, dimension, routeStart);
		RailStore.LineData linkAfter = hasBuilt(line) ? null : findEndLink(state, line, dimension, routeEnd);
		if (linkBefore == linkAfter) {
			linkBefore = null; // a loop closing on itself: keep it as its own line
			linkAfter = null;
		}
		List<Point> route = new ArrayList<>(corners);
		if (linkBefore != null) {
			List<Point> joined = concatRoutes(linkBefore.corners, route);
			if (joined == null) {
				linkBefore = null;
			} else {
				route = joined;
			}
		}
		if (linkAfter != null) {
			List<Point> joined = concatRoutes(route, linkAfter.corners);
			if (joined == null) {
				linkAfter = null;
			} else {
				route = joined;
			}
		}
		boolean refusedLink = false;
		if ((linkBefore != null || linkAfter != null) && Geometry.selfOverlaps(route)) {
			// Joining would make the line run back over itself (e.g. the other line doubles back along this
			// one): keep the lines apart instead of producing an untrackable doubled route.
			linkBefore = null;
			linkAfter = null;
			route = new ArrayList<>(corners);
			refusedLink = true;
		}
		final RailStore.LineData before = linkBefore;
		final RailStore.LineData after = linkAfter;
		List<RailStore.LineData> joining = new ArrayList<>();
		if (before != null) {
			joining.add(before);
		}
		if (after != null) {
			joining.add(after);
		}
		LinePlan plan = LinePlan.compute(route, terrain, builtObstacles(state, line, dimension, terrain, joining));
		if (plan == null) {
			return Result.fail("纵断面规划失败（地形起伏过大），试试把起终点挪一挪");
		}
		// Alternate candidates with different cost weights (single pass each, no corridor retry).
		List<List<Point>> alternates = new ArrayList<>();
		for (AStarPlanner.Params params : new AStarPlanner.Params[] { AStarPlanner.Params.STRAIGHT,
				AStarPlanner.Params.SHORT }) {
			java.util.function.BiPredicate<Integer, Integer> isBlocked =
					(cx, cz) -> forbidden.contains(RailStore.cellKey(cx, cz))
							|| extraBlocked.contains(RailStore.cellKey(cx, cz));
			List<Point> alt = segmentRoute(anchors, terrain, isBlocked, softAll, params);
			if (alt == null || alt.size() < 2) {
				continue;
			}
			if (before != null) {
				List<Point> joined = concatRoutes(before.corners, alt);
				if (joined == null) {
					continue;
				}
				alt = joined;
			}
			if (after != null) {
				List<Point> joined = concatRoutes(alt, after.corners);
				if (joined == null) {
					continue;
				}
				alt = joined;
			}
			if (Geometry.selfOverlaps(alt)) {
				continue;
			}
			if (!alt.equals(route) && !containsRoute(alternates, alt)) {
				alternates.add(alt);
			}
		}
		if (before != null || after != null) {
			List<RailStore.LineData> chain = new ArrayList<>();
			if (before != null) {
				chain.add(before);
			}
			chain.add(line);
			if (after != null) {
				chain.add(after);
			}
			return mergeChain(server, state, chain, dimension, route, plan, alternates);
		}
		int stale = pruneStaleSwitches(line, plan);
		List<Point> oldCorners = line.corners == null ? List.of() : new ArrayList<>(line.corners);
		line.corners = new ArrayList<>(corners);
		line.alternates = alternates;
		line.autoSoftCache = autoSoft;
		line.summary = plan.stats.summary();
		line.materials = plan.materials();
		line.status = "PLANNED";
		line.dimension = dimension;
		RailStore.save(server, state);
		String diff = oldCorners.size() < 2 ? "" : "；" + describeDiff(oldCorners, corners);
		String replaceNote = oldCorners.size() >= 2 && !oldCorners.equals(corners)
				? "；本线的旧路线已被新路线替换（想另起一条线保留旧线：先在目录点“＋ 新建线路”再规划；端点接上会自动合并成一条线，已建部分保持原样不动）"
				: "";
		String alt = alternates.isEmpty() ? "" : "；备选方案 " + alternates.size() + " 条：方案二 / 方案三（目录里切换）";
		String staleNote = stale > 0 ? "；有 " + stale + " 个道岔预留不在新线路上，已清除" : "";
		String linkNote = refusedLink ? "；端点虽然接着别的线，但接上会折返重叠，所以保持为两条线" : "";
		return Result.ok("规划完成：" + line.summary + "（搜索了 " + explored + " 个格子；拐点 "
				+ corners.size() + " 个）" + diff + replaceNote + alt + staleNote + linkNote + "。" + line.materials
				+ adjacentTailHint(state, line, dimension));
	}

	/** True when a junction/break mark sits at this block point in this dimension. */
	private static boolean isJunction(RailStore.State state, String dimension, int x, int z) {
		for (RailStore.Junction j : state.junctions) {
			if (j.x == x && j.z == z
					&& (j.dimension.isEmpty() || dimension.isEmpty() || j.dimension.equals(dimension))) {
				return true;
			}
		}
		return false;
	}

	private static boolean sameDimension(RailStore.LineData a, RailStore.LineData b) {
		return a.dimension == null || a.dimension.isEmpty() || b.dimension == null || b.dimension.isEmpty()
				|| a.dimension.equals(b.dimension);
	}

	/** True when the line has chunks it already laid (anything built must stay untouched by other lines). */
	public static boolean hasBuilt(RailStore.LineData line) {
		return line != null && line.built != null && !line.built.isEmpty();
	}

	/**
	 * Columns occupied by other already-built lines in this dimension: column key -> highest block of their
	 * structure. A new plan is raised above these tops instead of changing the built line. Lines that are
	 * joining this one (sharing an end) are excluded so the connection stays level.
	 */
	public static Map<Long, Integer> builtObstacles(RailStore.State state, RailStore.LineData exclude,
			String dimension, ColumnSource terrain) {
		return builtObstacles(state, exclude, dimension, terrain, List.of());
	}

	public static Map<Long, Integer> builtObstacles(RailStore.State state, RailStore.LineData exclude,
			String dimension, ColumnSource terrain, List<RailStore.LineData> alsoExclude) {
		Map<Long, Integer> tops = new HashMap<>();
		if (state == null) {
			return tops;
		}
		for (RailStore.LineData other : state.lines) {
			if (other == exclude || alsoExclude.contains(other) || !hasBuilt(other) || other.corners == null
					|| other.corners.size() < 2) {
				continue;
			}
			if (!other.dimension.isEmpty() && dimension != null && !dimension.isEmpty()
					&& !other.dimension.equals(dimension)) {
				continue;
			}
			try {
				LinePlan plan = LinePlan.compute(other.corners, terrain);
				if (plan != null) {
					LinePlan.accumulateFootprint(plan, tops);
				}
			} catch (RuntimeException e) {
				// A broken old route must not block planning a new one.
			}
		}
		return tops;
	}

	/** Computes a line's plan from its corners, raised above the other already-built lines of this dimension. */
	public static LinePlan planOf(RailStore.State state, RailStore.LineData line, ServerLevel level) {
		McTerrain terrain = new McTerrain(level);
		String dimension = level.dimension().identifier().toString();
		return LinePlan.compute(line.corners, terrain, builtObstacles(state, line, dimension, terrain));
	}

	/**
	 * Another line of the same dimension with an end (head or tail) exactly at {@code at}, not separated by
	 * a junction mark; null if there is none.
	 */
	private static RailStore.LineData findEndLink(RailStore.State state, RailStore.LineData self,
			String dimension, Point at) {
		if (isJunction(state, dimension, at.x, at.z)) {
			return null;
		}
		for (RailStore.LineData other : state.lines) {
			if (other == self || other.corners == null || other.corners.size() < 2) {
				continue;
			}
			if (!other.dimension.isEmpty() && !other.dimension.equals(dimension)) {
				continue;
			}
			Point head = other.corners.get(0);
			Point tail = other.corners.get(other.corners.size() - 1);
			if (samePoint(head, at) || samePoint(tail, at)) {
				return other;
			}
		}
		return null;
	}

	/** Hint shown after a normal plan when an end of this line touches an end of another line. */
	private static String adjacentTailHint(RailStore.State state, RailStore.LineData line, String dimension) {
		if (line.corners == null || line.corners.size() < 2) {
			return "";
		}
		Point[] ends = { line.corners.get(0), line.corners.get(line.corners.size() - 1) };
		for (RailStore.LineData other : state.lines) {
			if (other == line || other.corners == null || other.corners.size() < 2) {
				continue;
			}
			if (!other.dimension.isEmpty() && !other.dimension.equals(dimension)) {
				continue;
			}
			Point[] otherEnds = { other.corners.get(0), other.corners.get(other.corners.size() - 1) };
			for (Point e : ends) {
				for (Point oe : otherEnds) {
					if (samePoint(e, oe)) {
						if (isJunction(state, dimension, e.x, e.z)) {
							return "；提示：端点与「" + other.displayName()
									+ "」相接，但那里有断线标记（联络线），保持为两条线";
						}
						continue;
					}
					if (Math.abs(AStarPlanner.cell(oe.x) - AStarPlanner.cell(e.x)) <= 1
							&& Math.abs(AStarPlanner.cell(oe.z) - AStarPlanner.cell(e.z)) <= 1) {
						if (hasBuilt(other)) {
							return "；提示：端点紧挨着已建成的「" + other.displayName()
									+ "」的端点，把它标在它端点那一格再规划会接成一条线（已建部分保持原样不动）";
						}
						return "；提示：端点紧挨着「" + other.displayName()
								+ "」的端点，想接成一条线的话把端点标在它端点那一格再规划";
					}
				}
			}
		}
		return "";
	}

	/** Prefix route followed by a continuation whose first point is the prefix's tail point. */
	private static List<Point> joinRoute(List<Point> prefix, List<Point> tail) {
		List<Point> out = new ArrayList<>(prefix);
		for (int i = 0; i < tail.size(); i++) {
			Point p = tail.get(i);
			if (i == 0 && !out.isEmpty() && out.get(out.size() - 1).equals(p)) {
				continue;
			}
			out.add(p);
		}
		return out;
	}

	/**
	 * Joins route segments whose consecutive ends touch into one block-by-block path and cuts out every
	 * loop the walk makes. Two lines may overlap for a stretch near their ends (their tails run on top of
	 * each other); the overlap is then walked once instead of turning into a retraced fold, so connecting
	 * them yields a clean single route. Returns null when a segment is malformed or the result is shorter
	 * than two blocks.
	 */
	private static List<Point> trimmedRoute(List<List<Point>> segments) {
		List<Point> stack = new ArrayList<>();
		Map<Long, Integer> at = new HashMap<>();
		for (List<Point> seg : segments) {
			if (seg == null || seg.size() < 2) {
				return null;
			}
			List<Point> blocks;
			try {
				blocks = Geometry.blocks(seg);
			} catch (RuntimeException e) {
				return null;
			}
			if (blocks.isEmpty()) {
				return null;
			}
			if (!stack.isEmpty() && !samePoint(stack.get(stack.size() - 1), blocks.get(0))) {
				return null;
			}
			for (Point p : blocks) {
				long key = pointKey(p);
				Integer idx = at.get(key);
				if (idx == null) {
					at.put(key, stack.size());
					stack.add(p);
				} else {
					while (stack.size() - 1 > idx) {
						at.remove(pointKey(stack.remove(stack.size() - 1)));
					}
				}
			}
		}
		if (stack.size() < 2) {
			return null;
		}
		return Geometry.cornersFromBlocks(stack);
	}

	private static long pointKey(Point p) {
		return ((long) p.x << 32) ^ (p.z & 0xFFFFFFFFL);
	}

	private static boolean samePoint(Point a, Point b) {
		return a.x == b.x && a.z == b.z;
	}

	private static List<Point> reversedRoute(List<Point> route) {
		List<Point> out = new ArrayList<>(route);
		java.util.Collections.reverse(out);
		return out;
	}

	/**
	 * Concatenates two routes that share exactly one end, reversing either as needed so that the joint is
	 * continuous (route a's tail meets route b's head). Null when they share no end or both ends.
	 */
	private static List<Point> concatRoutes(List<Point> a, List<Point> b) {
		Point a0 = a.get(0);
		Point a1 = a.get(a.size() - 1);
		Point b0 = b.get(0);
		Point b1 = b.get(b.size() - 1);
		boolean shareA0 = samePoint(a0, b0) || samePoint(a0, b1);
		boolean shareA1 = samePoint(a1, b0) || samePoint(a1, b1);
		if (shareA0 == shareA1) {
			return null; // no shared end, or both ends touch (a loop / duplicate)
		}
		if (samePoint(a1, b0)) {
			return joinRoute(a, b);
		}
		if (samePoint(a1, b1)) {
			return joinRoute(a, reversedRoute(b));
		}
		if (samePoint(a0, b0)) {
			return joinRoute(reversedRoute(a), b);
		}
		return joinRoute(reversedRoute(a), reversedRoute(b));
	}

	/** Chains the planned route with the line(s) it attaches to: one full route, one surviving line. */
	private static Result mergeChain(MinecraftServer server, RailStore.State state, List<RailStore.LineData> chain,
			String dimension, List<Point> route, LinePlan plan, List<List<Point>> alternates) {
		RailStore.LineData keeper = combineLines(state, chain, route, dimension, plan);
		keeper.alternates = new ArrayList<>(alternates);
		int stale = pruneStaleSwitches(keeper, plan);
		RailStore.save(server, state);
		List<String> others = new ArrayList<>();
		for (RailStore.LineData member : chain) {
			if (member != keeper) {
				others.add(member.displayName());
			}
		}
		boolean keptBuilt = false;
		for (RailStore.LineData member : chain) {
			keptBuilt |= hasBuilt(member);
		}
		String alt = alternates.isEmpty() ? "" : "；备选方案 " + alternates.size() + " 条：方案二 / 方案三（目录里切换）";
		String staleNote = stale > 0 ? "；有 " + stale + " 个道岔预留不在新线路上，已清除" : "";
		return Result.ok("接上了：与「" + String.join("」「", others) + "」首尾相连，已合成一条线「"
				+ keeper.displayName() + "」。规划完成：" + keeper.summary + "（拐点 " + route.size() + " 个）" + alt
				+ staleNote + (keptBuilt ? "；已建好的部分保持原样不动，只补铺新接上的一段" : "") + "。" + keeper.materials);
	}

	/**
	 * Merges a head-to-tail chain (route order front..back) into one line: the surviving line gets the whole
	 * route and the union of all marks, while the chain member created first (smallest list index) keeps its
	 * default code and formal name; the other members are removed.
	 */
	private static RailStore.LineData combineLines(RailStore.State state, List<RailStore.LineData> chain,
			List<Point> route, String dimension, LinePlan plan) {
		RailStore.LineData keeper = chain.get(0);
		int keeperIndex = state.lines.indexOf(keeper);
		for (RailStore.LineData member : chain) {
			int idx = state.lines.indexOf(member);
			if (idx >= 0 && (keeperIndex < 0 || idx < keeperIndex)) {
				keeper = member;
				keeperIndex = idx;
			}
		}
		RailStore.LineData activeBefore = state.active >= 0 && state.active < state.lines.size()
				? state.lines.get(state.active)
				: null;
		// Already-built chunks of every member stay untouched after the merge (frozen); only chunks of
		// members that were never built may receive new blocks (fresh).
		List<String> preBuilt = new ArrayList<>();
		List<RailStore.Style> preStyles = new ArrayList<>();
		List<String> newChunks = new ArrayList<>();
		for (RailStore.LineData member : chain) {
			if (hasBuilt(member)) {
				addAllMissing(preBuilt, member.built);
				preStyles.add(copyStyle(member.style));
			} else {
				addAllMissing(newChunks, routeChunks(member.corners));
			}
		}
		boolean allDone = true;
		for (RailStore.LineData member : chain) {
			allDone &= "DONE".equals(member.status);
			if (member == keeper) {
				continue;
			}
			addAllMissing(keeper.waypoints, member.waypoints);
			addAllMissing(keeper.switches, member.switches);
			addAllMissing(keeper.built, member.built);
			addAllMissing(keeper.materialBoxes, member.materialBoxes);
		}
		if (keeper.frozen == null) {
			keeper.frozen = new ArrayList<>();
		}
		if (keeper.frozenStyles == null) {
			keeper.frozenStyles = new ArrayList<>();
		}
		addAllMissing(keeper.frozen, preBuilt);
		if (keeper.fresh != null) {
			addAllMissing(newChunks, keeper.fresh);
		}
		keeper.fresh = new ArrayList<>(newChunks);
		for (RailStore.Style s : preStyles) {
			addStyle(keeper.frozenStyles, s);
		}
		keeper.corners = new ArrayList<>(route);
		keeper.hasStart = true;
		keeper.hasEnd = true;
		keeper.startX = route.get(0).x;
		keeper.startZ = route.get(0).z;
		keeper.endX = route.get(route.size() - 1).x;
		keeper.endZ = route.get(route.size() - 1).z;
		keeper.dimension = dimension;
		keeper.alternates = new ArrayList<>();
		keeper.autoSoftCache = null;
		keeper.buildIndex = 0;
		if (plan != null) {
			keeper.summary = plan.stats.summary();
			keeper.materials = plan.materials();
		}
		keeper.status = allDone ? "DONE" : "PLANNED";
		for (RailStore.LineData member : chain) {
			if (member != keeper) {
				state.lines.remove(member);
			}
		}
		int activeIndex = activeBefore == null ? -1 : state.lines.indexOf(activeBefore);
		state.active = activeIndex >= 0 ? activeIndex : Math.max(0, state.lines.indexOf(keeper));
		return keeper;
	}

	private static void addAllMissing(List<String> target, List<String> source) {
		for (String s : source) {
			if (!target.contains(s)) {
				target.add(s);
			}
		}
	}

	/** Copy of a style record with non-null fields. */
	private static RailStore.Style copyStyle(RailStore.Style s) {
		RailStore.Style copy = new RailStore.Style();
		if (s != null) {
			copy.base = s.base == null ? "" : s.base;
			copy.fence = s.fence == null ? "" : s.fence;
			copy.lamp = s.lamp == null ? "" : s.lamp;
			copy.pillar = s.pillar == null ? "" : s.pillar;
		}
		return copy;
	}

	private static void addStyle(List<RailStore.Style> styles, RailStore.Style s) {
		for (RailStore.Style existing : styles) {
			if (java.util.Objects.equals(existing.base, s.base) && java.util.Objects.equals(existing.fence, s.fence)
					&& java.util.Objects.equals(existing.lamp, s.lamp)
					&& java.util.Objects.equals(existing.pillar, s.pillar)) {
				return;
			}
		}
		styles.add(s);
	}

	/** Chunk cells ("cx,cz") touched by a corner polyline, or an empty list for a malformed route. */
	private static List<String> routeChunks(List<Point> corners) {
		List<String> out = new ArrayList<>();
		if (corners == null || corners.size() < 2) {
			return out;
		}
		try {
			for (Point p : Geometry.blocks(corners)) {
				String cell = RailStore.cellText(p.x >> 4, p.z >> 4);
				if (!out.contains(cell)) {
					out.add(cell);
				}
			}
		} catch (RuntimeException e) {
			// A malformed old route contributes no fresh chunks.
		}
		return out;
	}

	/**
	 * Merges every chain of lines in the state whose ends touch (any end to any end, not separated by a
	 * junction mark). Runs when a world loads, so separately drawn (or older) pieces that meet end-to-end
	 * become one line, and a line drawn between two others joins all three.
	 */
	public static int autoChain(RailStore.State state) {
		int merged = 0;
		boolean changed = true;
		while (changed) {
			changed = false;
			for (RailStore.LineData a : new ArrayList<>(state.lines)) {
				if (a.corners == null || a.corners.size() < 2) {
					continue;
				}
				for (RailStore.LineData b : new ArrayList<>(state.lines)) {
					if (b == a || b.corners == null || b.corners.size() < 2 || !sameDimension(a, b)) {
						continue;
					}
					Point joint = sharedJoint(state, a, b);
					if (joint == null) {
						continue;
					}
					List<Point> route = concatRoutes(a.corners, b.corners);
					if (route == null || Geometry.selfOverlaps(route)) {
						continue;
					}
					String dim = a.dimension == null || a.dimension.isEmpty() ? b.dimension : a.dimension;
					combineLines(state, List.of(a, b), route, dim == null ? "" : dim, null);
					merged++;
					changed = true;
					break;
				}
				if (changed) {
					break;
				}
			}
		}
		return merged;
	}

	/**
	 * The single shared end point of two lines where they may join, or null when they share no end, share
	 * both ends (a loop or a duplicate), or have a junction (break) mark at the shared point.
	 */
	private static Point sharedJoint(RailStore.State state, RailStore.LineData a, RailStore.LineData b) {
		Point[] aEnds = { a.corners.get(0), a.corners.get(a.corners.size() - 1) };
		Point[] bEnds = { b.corners.get(0), b.corners.get(b.corners.size() - 1) };
		Point joint = null;
		int hits = 0;
		for (Point p : aEnds) {
			for (Point q : bEnds) {
				if (samePoint(p, q)) {
					if (joint == null) {
						joint = p;
					}
					hits++;
				}
			}
		}
		if (hits != 1 || joint == null) {
			return null;
		}
		String dim = a.dimension == null || a.dimension.isEmpty() ? b.dimension : a.dimension;
		return isJunction(state, dim == null ? "" : dim, joint.x, joint.z) ? null : joint;
	}

	/**
	 * Splits the line nearest the clicked 16x16 cell at that point and marks a junction there: the first half
	 * keeps the line's code and formal name, the second half becomes a new line with the next default code.
	 */
	public static Result splitAt(MinecraftServer server, ServerLevel level, int cx, int cz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再断线");
		}
		RailStore.State state = TwinRail.state(server);
		String dimension = level.dimension().identifier().toString();
		int targetX = AStarPlanner.center(cx);
		int targetZ = AStarPlanner.center(cz);
		RailStore.LineData target = null;
		List<Point> targetBlocks = null;
		int splitIndex = -1;
		long best = Long.MAX_VALUE;
		for (RailStore.LineData each : state.lines) {
			if (each.corners == null || each.corners.size() < 2) {
				continue;
			}
			if (!each.dimension.isEmpty() && !each.dimension.equals(dimension)) {
				continue;
			}
			List<Point> blocks = Geometry.blocks(each.corners);
			int idx = trackIndexAtCell(each.corners, blocks, cx, cz, targetX, targetZ);
			if (idx < 0) {
				continue;
			}
			long d = Math.abs((long) blocks.get(idx).x - targetX) + Math.abs((long) blocks.get(idx).z - targetZ);
			if (d < best) {
				best = d;
				target = each;
				targetBlocks = blocks;
				splitIndex = idx;
			}
		}
		if (target == null || targetBlocks == null || splitIndex < 0) {
			return Result.fail("这个格子上没有线路；断线请点在线路上");
		}
		if (splitIndex <= 0 || splitIndex >= targetBlocks.size() - 1) {
			return Result.fail("这个位置在线路端点，往里点一点再断开");
		}
		List<Point> frontBlocks = new ArrayList<>(targetBlocks.subList(0, splitIndex + 1));
		List<Point> backBlocks = new ArrayList<>(targetBlocks.subList(splitIndex, targetBlocks.size()));
		List<Point> frontCorners = Geometry.cornersFromBlocks(frontBlocks);
		List<Point> backCorners = Geometry.cornersFromBlocks(backBlocks);
		if (frontCorners.size() < 2 || backCorners.size() < 2) {
			return Result.fail("这个位置没法断开，换一格再点");
		}
		Point split = targetBlocks.get(splitIndex);
		Set<Long> frontCells = blockCells(frontBlocks);
		Set<Long> backCells = blockCells(backBlocks);
		Set<Long> frontKeys = blockKeys(frontBlocks);
		Set<Long> backKeys = blockKeys(backBlocks);
		// Marks sitting on one half follow that half; marks on both or neither stay on the front half.
		List<String> frontWay = new ArrayList<>();
		List<String> backWay = new ArrayList<>();
		for (String cell : target.waypoints) {
			int[] c = parseCell(cell);
			long key = c == null ? 0 : RailStore.cellKey(c[0], c[1]);
			if (c != null && backCells.contains(key) && !frontCells.contains(key)) {
				backWay.add(cell);
			} else {
				frontWay.add(cell);
			}
		}
		List<String> frontSw = new ArrayList<>();
		List<String> backSw = new ArrayList<>();
		for (String sw : target.switches) {
			String[] parts = sw.split(",");
			boolean ok = parts.length == 3;
			long key = 0;
			if (ok) {
				try {
					key = ((long) Integer.parseInt(parts[0].trim()) << 32)
							^ (Integer.parseInt(parts[1].trim()) & 0xFFFFFFFFL);
				} catch (NumberFormatException e) {
					ok = false;
				}
			}
			if (ok && backKeys.contains(key) && !frontKeys.contains(key)) {
				backSw.add(sw);
			} else {
				frontSw.add(sw);
			}
		}
		RailStore.LineData front = target;
		RailStore.LineData back = new RailStore.LineData();
		back.code = RailStore.nextCode(state);
		back.formalName = "";
		back.dimension = target.dimension;
		back.hasStart = true;
		back.hasEnd = true;
		back.startX = split.x;
		back.startZ = split.z;
		back.endX = backCorners.get(backCorners.size() - 1).x;
		back.endZ = backCorners.get(backCorners.size() - 1).z;
		back.corners = new ArrayList<>(backCorners);
		back.built = new ArrayList<>(target.built);
		back.materialBoxes = new ArrayList<>(target.materialBoxes);
		back.waypoints = backWay;
		back.switches = backSw;
		back.alternates = new ArrayList<>();
		front.corners = new ArrayList<>(frontCorners);
		front.startX = frontCorners.get(0).x;
		front.startZ = frontCorners.get(0).z;
		front.hasStart = true;
		front.endX = split.x;
		front.endZ = split.z;
		front.hasEnd = true;
		front.waypoints = frontWay;
		front.switches = frontSw;
		if (front.materialBoxes == null) {
			front.materialBoxes = new ArrayList<>();
		}
		front.alternates = new ArrayList<>();
		front.autoSoftCache = null;
		String status = "DONE".equals(target.status) ? "DONE" : "PLANNED";
		front.status = status;
		back.status = status;
		front.buildIndex = 0;
		back.buildIndex = 0;
		McTerrain terrain = new McTerrain(level);
		Map<Long, Integer> splitObstacles = builtObstacles(state, target, dimension, terrain);
		LinePlan fp = LinePlan.compute(frontCorners, terrain, splitObstacles);
		if (fp != null) {
			front.summary = fp.stats.summary();
			front.materials = fp.materials();
		}
		LinePlan bp = LinePlan.compute(backCorners, terrain, splitObstacles);
		if (bp != null) {
			back.summary = bp.stats.summary();
			back.materials = bp.materials();
		}
		int fi = state.lines.indexOf(front);
		state.lines.add(fi + 1, back);
		if (state.active > fi) {
			state.active++;
		}
		state.junctions.add(new RailStore.Junction(dimension, split.x, split.z));
		RailStore.save(server, state);
		return Result.ok("已断开并标出联络线（" + split.x + ", " + split.z + "）：「" + front.displayName()
				+ "」的后半段独立成「" + back.displayName() + "」（新自动编号）；地图上粉色菱形就是联络线位置");
	}

	/**
	 * Connects the two lines whose ends meet at the clicked point into one line — the counterpart of
	 * {@link #splitAt}. The junction (break) mark at the joint is removed, the joined route is re-planned
	 * with both lines excluded from obstacles (so the joint is not lifted) and the built parts of both
	 * lines stay frozen and untouched.
	 */
	public static Result connectAt(MinecraftServer server, ServerLevel level, int cx, int cz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再接线");
		}
		RailStore.State state = TwinRail.state(server);
		String dimension = level.dimension().identifier().toString();
		int targetX = AStarPlanner.center(cx);
		int targetZ = AStarPlanner.center(cz);
		// Nearest line end around the clicked cell; the two tracks are 2 blocks apart, so allow a margin.
		Point joint = null;
		long best = Long.MAX_VALUE;
		for (RailStore.LineData line : state.lines) {
			if (line.corners == null || line.corners.size() < 2) {
				continue;
			}
			if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
				continue;
			}
			for (Point end : new Point[] { line.corners.get(0), line.corners.get(line.corners.size() - 1) }) {
				long d = Math.abs((long) end.x - targetX) + Math.abs((long) end.z - targetZ);
				if (d <= 20 && d < best) {
					best = d;
					joint = end;
				}
			}
		}
		if (joint == null) {
			Result gap = tryGapConnect(server, state, dimension, level, targetX, targetZ);
			return gap != null ? gap
					: Result.fail("这附近没有线路端点；接线请点在两条线端点的接头处（同一或相邻区块内可自动补连接线）");
		}
		List<RailStore.LineData> ends = new ArrayList<>();
		for (RailStore.LineData line : state.lines) {
			if (line.corners == null || line.corners.size() < 2) {
				continue;
			}
			if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
				continue;
			}
			Point head = line.corners.get(0);
			Point tail = line.corners.get(line.corners.size() - 1);
			if (samePoint(head, joint) || samePoint(tail, joint)) {
				ends.add(line);
			}
		}
		if (ends.size() < 2) {
			Result gap = tryGapConnect(server, state, dimension, level, targetX, targetZ);
			return gap != null ? gap : Result.fail("接头（" + joint.x + ", " + joint.z
					+ "）只有一条线的端点；接线需要两条线的端点在同一位置或同一/相邻区块内");
		}
		if (ends.size() > 2) {
			return Result.fail("接头（" + joint.x + ", " + joint.z + "）连着 " + ends.size()
					+ " 条线的端点，先把多余的线挪开再接线");
		}
		RailStore.LineData first = ends.get(0);
		RailStore.LineData second = ends.get(1);
		List<Point> route = concatRoutes(first.corners, second.corners);
		if (route == null) {
			return Result.fail("这两条线在接头两端都接上了（成环或重合），不能接成一条线");
		}
		if (Geometry.selfOverlaps(route)) {
			List<Point> trimmed = trimmedRoute(List.of(route));
			if (trimmed == null || Geometry.selfOverlaps(trimmed)) {
				return Result.fail("两条线接起来会折返重叠，保持为两条线；请先断线或改道");
			}
			route = trimmed;
		}
		McTerrain terrain = new McTerrain(level);
		RailStore.LineData keeper = connectAtJoint(state, first, second, joint, dimension, terrain);
		if (keeper == null) {
			return Result.fail("纵断面规划失败（地形起伏过大），先调整端点再接线");
		}
		state.active = Math.max(0, state.lines.indexOf(keeper));
		RailStore.save(server, state);
		RailStore.LineData other = first == keeper ? second : first;
		boolean keptBuilt = hasBuilt(first) || hasBuilt(second);
		return Result.ok("已接线：与「" + other.displayName() + "」在（" + joint.x + ", " + joint.z + "）接成一条线「"
				+ keeper.displayName() + "」。规划完成：" + keeper.summary + "（拐点 " + route.size() + " 个）"
				+ (keptBuilt ? "；已建好的部分保持原样不动" : "") + "。" + keeper.materials);
	}

	/**
	 * Joins two lines whose ends meet at {@code joint}: removes a junction mark at the point, re-plans the
	 * combined route with both lines excluded from obstacles, and merges them (built parts frozen, newly
	 * covered chunks fresh). Returns the surviving line, or null when no plan is possible (same result as
	 * {@link #autoChain} for two ends; the lines and junction stay untouched on null).
	 */
	public static RailStore.LineData connectAtJoint(RailStore.State state, RailStore.LineData first,
			RailStore.LineData second, Point joint, String dimension, ColumnSource terrain) {
		if (state == null || first == null || second == null || first == second || joint == null) {
			return null;
		}
		if (first.corners == null || first.corners.size() < 2 || second.corners == null
				|| second.corners.size() < 2) {
			return null;
		}
		List<Point> route = concatRoutes(first.corners, second.corners);
		if (route == null) {
			return null;
		}
		if (Geometry.selfOverlaps(route)) {
			List<Point> trimmed = trimmedRoute(List.of(route));
			if (trimmed == null || Geometry.selfOverlaps(trimmed)) {
				return null;
			}
			route = trimmed;
		}
		String dim = dimension == null ? "" : dimension;
		LinePlan plan = LinePlan.compute(route, terrain,
				builtObstacles(state, first, dim, terrain, List.of(second)));
		if (plan == null) {
			return null;
		}
		state.junctions.removeIf(j -> j.x == joint.x && j.z == joint.z
				&& (j.dimension == null || j.dimension.isEmpty() || j.dimension.equals(dim)));
		RailStore.LineData keeper = combineLines(state, List.of(first, second), route, dim, plan);
		pruneStaleSwitches(keeper, plan);
		return keeper;
	}

	/** A line end near the clicked cell (for gap connects between two different lines). */
	private record EndRef(RailStore.LineData line, Point point) {
	}

	/**
	 * Connects two lines whose ends are not on the same block but lie in the same chunk or in two adjacent
	 * chunks: plans a short bridge between the two ends (A*, avoiding both lines' forbidden cells), joins
	 * the routes and merges them. The bridge chunks are added to fresh so a later build lays the bridge
	 * while the already built parts stay frozen. Returns the surviving line, or null when no bridge route
	 * works (nothing is modified in that case).
	 */
	public static RailStore.LineData connectGap(RailStore.State state, RailStore.LineData first,
			RailStore.LineData second, Point endA, Point endB, String dimension, ColumnSource terrain) {
		if (state == null || first == null || second == null || first == second || endA == null || endB == null) {
			return null;
		}
		if (first.corners == null || first.corners.size() < 2 || second.corners == null
				|| second.corners.size() < 2) {
			return null;
		}
		String dim = dimension == null ? "" : dimension;
		List<Point> aRoute = routeEndingAt(first.corners, endA);
		List<Point> bRoute = routeStartingAt(second.corners, endB);
		if (aRoute == null || bRoute == null) {
			return null;
		}
		List<Point> bridge = planBridge(endA, endB, terrain, forbiddenCells(state), forbiddenCells(state),
				softCells(state), softCells(state));
		if (bridge == null) {
			return null;
		}
		List<Point> route = trimmedRoute(List.of(aRoute, bridge, bRoute));
		if (route == null || Geometry.selfOverlaps(route)) {
			return null;
		}
		LinePlan plan = LinePlan.compute(route, terrain, builtObstacles(state, first, dim, terrain, List.of(second)));
		if (plan == null) {
			return null;
		}
		state.junctions.removeIf(j -> ((j.x == endA.x && j.z == endA.z) || (j.x == endB.x && j.z == endB.z))
				&& (j.dimension == null || j.dimension.isEmpty() || j.dimension.equals(dim)));
		RailStore.LineData keeper = combineLines(state, List.of(first, second), route, dim, plan);
		if (keeper.fresh == null) {
			keeper.fresh = new ArrayList<>();
		}
		addAllMissing(keeper.fresh, routeChunks(bridge));
		pruneStaleSwitches(keeper, plan);
		return keeper;
	}

	/** Picks the best pair of ends (different lines, same or adjacent chunk) near the clicked cell; null if none. */
	private static EndRef[] findGapPair(RailStore.State state, String dimension, int targetX, int targetZ) {
		int clickCx = AStarPlanner.cell(targetX);
		int clickCz = AStarPlanner.cell(targetZ);
		List<EndRef> near = new ArrayList<>();
		for (RailStore.LineData line : state.lines) {
			if (line.corners == null || line.corners.size() < 2) {
				continue;
			}
			if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
				continue;
			}
			for (Point end : new Point[] { line.corners.get(0), line.corners.get(line.corners.size() - 1) }) {
				int ecx = AStarPlanner.cell(end.x);
				int ecz = AStarPlanner.cell(end.z);
				int chunkDist = Math.max(Math.abs(ecx - clickCx), Math.abs(ecz - clickCz));
				long clickDist = Math.abs((long) end.x - targetX) + Math.abs((long) end.z - targetZ);
				if (chunkDist <= 1 || clickDist <= 24) {
					near.add(new EndRef(line, end));
				}
			}
		}
		EndRef bestA = null;
		EndRef bestB = null;
		long bestScore = Long.MAX_VALUE;
		for (int i = 0; i < near.size(); i++) {
			for (int j = i + 1; j < near.size(); j++) {
				EndRef a = near.get(i);
				EndRef b = near.get(j);
				if (a.line == b.line || samePoint(a.point, b.point)) {
					continue;
				}
				int acx = AStarPlanner.cell(a.point.x);
				int acz = AStarPlanner.cell(a.point.z);
				int bcx = AStarPlanner.cell(b.point.x);
				int bcz = AStarPlanner.cell(b.point.z);
				if (Math.max(Math.abs(acx - bcx), Math.abs(acz - bcz)) > 1) {
					continue;
				}
				long gap = Math.abs((long) a.point.x - b.point.x) + Math.abs((long) a.point.z - b.point.z);
				long score = Math.abs((long) a.point.x - targetX) + Math.abs((long) a.point.z - targetZ)
						+ Math.abs((long) b.point.x - targetX) + Math.abs((long) b.point.z - targetZ) + gap / 2;
				if (score < bestScore) {
					bestScore = score;
					bestA = a;
					bestB = b;
				}
			}
		}
		return bestA == null ? null : new EndRef[] { bestA, bestB };
	}

	/** The gap-connect entry used when the clicked point has no two lines sharing one exact end. */
	private static Result tryGapConnect(MinecraftServer server, RailStore.State state, String dimension,
			ServerLevel level, int targetX, int targetZ) {
		EndRef[] pair = findGapPair(state, dimension, targetX, targetZ);
		if (pair == null) {
			return null;
		}
		EndRef a = pair[0];
		EndRef b = pair[1];
		McTerrain terrain = new McTerrain(level);
		RailStore.LineData keeper = connectGap(state, a.line, b.line, a.point, b.point, dimension, terrain);
		if (keeper == null) {
			return Result.fail("（" + a.point.x + ", " + a.point.z + "）和（" + b.point.x + ", " + b.point.z
					+ "）之间找不到可行的连接线（地形起伏太大、禁行区挡住，或接起来会折返重叠）");
		}
		state.active = Math.max(0, state.lines.indexOf(keeper));
		RailStore.save(server, state);
		RailStore.LineData other = a.line == keeper ? b.line : a.line;
		boolean keptBuilt = hasBuilt(a.line) || hasBuilt(b.line);
		return Result.ok("已接线：自动补了一段连接线，把「" + other.displayName() + "」在（" + a.point.x + ", "
				+ a.point.z + "）与（" + b.point.x + ", " + b.point.z + "）附近接成一条线「" + keeper.displayName()
				+ "」。规划完成：" + keeper.summary + "（拐点 " + keeper.corners.size() + " 个）"
				+ (keptBuilt ? "；已建好的部分保持原样不动" : "") + "。" + keeper.materials);
	}

	/** The route oriented so that it ends at {@code end}; null when neither end matches. */
	private static List<Point> routeEndingAt(List<Point> route, Point end) {
		if (samePoint(route.get(route.size() - 1), end)) {
			return route;
		}
		if (samePoint(route.get(0), end)) {
			return reversedRoute(route);
		}
		return null;
	}

	/** The route oriented so that it starts at {@code end}; null when neither end matches. */
	private static List<Point> routeStartingAt(List<Point> route, Point end) {
		if (samePoint(route.get(0), end)) {
			return route;
		}
		if (samePoint(route.get(route.size() - 1), end)) {
			return reversedRoute(route);
		}
		return null;
	}

	/**
	 * Short bridge from endA to endB: A* between their chunks when they differ, then an axis-aligned corner
	 * list from the exact end blocks to the exact end blocks. Null when A* finds nothing.
	 */
	private static List<Point> planBridge(Point endA, Point endB, ColumnSource terrain, Set<Long> forbidA,
			Set<Long> forbidB, Set<Long> softA, Set<Long> softB) {
		Set<Long> blocked = new HashSet<>(forbidA);
		blocked.addAll(forbidB);
		int acx = AStarPlanner.cell(endA.x);
		int acz = AStarPlanner.cell(endA.z);
		int bcx = AStarPlanner.cell(endB.x);
		int bcz = AStarPlanner.cell(endB.z);
		long aCell = RailStore.cellKey(acx, acz);
		long bCell = RailStore.cellKey(bcx, bcz);
		List<Point> raw = new ArrayList<>();
		raw.add(new Point(endA.x, endA.z));
		if (acx != bcx || acz != bcz) {
			Set<Long> soft = new HashSet<>(softA);
			soft.addAll(softB);
			AStarPlanner.Result seg = AStarPlanner.plan(acx, acz, bcx, bcz, terrain,
					(cx, cz) -> {
						long key = RailStore.cellKey(cx, cz);
						return key != aCell && key != bCell && blocked.contains(key);
					}, soft, AStarPlanner.Params.STANDARD);
			if (seg == null) {
				return null;
			}
			List<Point> corners = seg.corners();
			for (int i = 1; i + 1 < corners.size(); i++) {
				raw.add(corners.get(i));
			}
		}
		raw.add(new Point(endB.x, endB.z));
		return orthogonalize(raw);
	}

	/** Inserts an elbow between any two consecutive points that differ in both x and z. */
	private static List<Point> orthogonalize(List<Point> points) {
		List<Point> out = new ArrayList<>();
		for (Point p : points) {
			if (!out.isEmpty()) {
				Point prev = out.get(out.size() - 1);
				if (prev.x != p.x && prev.z != p.z) {
					addIfNew(out, new Point(p.x, prev.z));
				}
			}
			addIfNew(out, p);
		}
		return out;
	}

	private static void addIfNew(List<Point> out, Point p) {
		if (out.isEmpty() || !out.get(out.size() - 1).equals(p)) {
			out.add(p);
		}
	}

	/**
	 * Index of the route block nearest the clicked cell center. Clicks on the reverse track (offset to the
	 * left) are mapped to the nearest forward block.
	 */
	private static int trackIndexAtCell(List<Point> corners, List<Point> blocks, int cx, int cz, int tx, int tz) {
		int best = -1;
		long bestDist = Long.MAX_VALUE;
		for (int i = 0; i < blocks.size(); i++) {
			Point p = blocks.get(i);
			if (AStarPlanner.cell(p.x) == cx && AStarPlanner.cell(p.z) == cz) {
				long d = Math.abs((long) p.x - tx) + Math.abs((long) p.z - tz);
				if (d < bestDist) {
					bestDist = d;
					best = i;
				}
			}
		}
		if (best >= 0) {
			return best;
		}
		List<Point> left = Geometry.offsetLeft(corners, LinePlan.TRACK_GAP);
		if (left.size() >= 2) {
			for (Point q : Geometry.blocks(left)) {
				if (AStarPlanner.cell(q.x) != cx || AStarPlanner.cell(q.z) != cz) {
					continue;
				}
				for (int i = 0; i < blocks.size(); i++) {
					Point p = blocks.get(i);
					long d = Math.abs((long) p.x - q.x) + Math.abs((long) p.z - q.z);
					if (d < bestDist) {
						bestDist = d;
						best = i;
					}
				}
			}
		}
		return best;
	}

	private static Set<Long> blockKeys(List<Point> blocks) {
		Set<Long> keys = new HashSet<>();
		for (Point p : blocks) {
			keys.add(((long) p.x << 32) ^ (p.z & 0xFFFFFFFFL));
		}
		return keys;
	}

	private static Set<Long> blockCells(List<Point> blocks) {
		Set<Long> cells = new HashSet<>();
		for (Point p : blocks) {
			cells.add(RailStore.cellKey(AStarPlanner.cell(p.x), AStarPlanner.cell(p.z)));
		}
		return cells;
	}

	/** Runs A* over every consecutive anchor pair and joins the corner lists. */
	private static List<Point> segmentRoute(List<int[]> anchors, McTerrain terrain,
			java.util.function.BiPredicate<Integer, Integer> isBlocked, Set<Long> softAll, AStarPlanner.Params params) {
		List<Point> joined = new ArrayList<>();
		for (int i = 1; i < anchors.size(); i++) {
			int[] a = anchors.get(i - 1);
			int[] b = anchors.get(i);
			AStarPlanner.Result seg = AStarPlanner.plan(a[0], a[1], b[0], b[1], terrain, isBlocked, softAll, params);
			if (seg == null) {
				return null;
			}
			if (!joined.isEmpty()) {
				joined.remove(joined.size() - 1);
			}
			joined.addAll(seg.corners());
		}
		return joined.size() >= 2 ? joined : null;
	}

	private static boolean containsRoute(List<List<Point>> routes, List<Point> candidate) {
		for (List<Point> route : routes) {
			if (route.equals(candidate)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Water cells inside the anchor bounding box as "suggested soft avoid" (not persisted). Only generated-terrain
	 * noise is queried, capped so planning stays fast.
	 */
	private static Set<Long> autoWaterCells(RailStore.LineData line, List<int[]> anchors, Set<Long> forbidden,
			Set<Long> soft, McTerrain terrain) {
		if (line.autoSoftCache != null) {
			return line.autoSoftCache;
		}
		int minCx = Integer.MAX_VALUE;
		int maxCx = Integer.MIN_VALUE;
		int minCz = Integer.MAX_VALUE;
		int maxCz = Integer.MIN_VALUE;
		for (int[] cell : anchors) {
			minCx = Math.min(minCx, cell[0]);
			maxCx = Math.max(maxCx, cell[0]);
			minCz = Math.min(minCz, cell[1]);
			maxCz = Math.max(maxCz, cell[1]);
		}
		minCx -= AStarPlanner.MARGIN_CELLS;
		maxCx += AStarPlanner.MARGIN_CELLS;
		minCz -= AStarPlanner.MARGIN_CELLS;
		maxCz += AStarPlanner.MARGIN_CELLS;
		Set<Long> out = new HashSet<>();
		int scanned = 0;
		for (int cx = minCx; cx <= maxCx && scanned < 40000; cx++) {
			for (int cz = minCz; cz <= maxCz && scanned < 40000; cz++) {
				scanned++;
				long key = RailStore.cellKey(cx, cz);
				if (forbidden.contains(key) || soft.contains(key)) {
					continue;
				}
				if (terrain.column(cx * 16 + 8, cz * 16 + 8).hasWater()) {
					out.add(key);
				}
			}
		}
		return out;
	}

	/** Drops switch reservations that are no longer on the forward line; returns how many were removed. */
	private static int pruneStaleSwitches(RailStore.LineData line, LinePlan plan) {
		if (line.switches.isEmpty()) {
			return 0;
		}
		Set<Long> forward = new HashSet<>();
		for (LinePlan.TrackBlock b : plan.forward) {
			forward.add(((long) b.x << 32) ^ (b.z & 0xFFFFFFFFL));
		}
		List<String> kept = new ArrayList<>();
		int removed = 0;
		for (String text : line.switches) {
			String[] parts = text.split(",");
			if (parts.length != 3) {
				removed++;
				continue;
			}
			try {
				long key = ((long) Long.parseLong(parts[0].trim()) << 32) ^ (Long.parseLong(parts[1].trim())
						& 0xFFFFFFFFL);
				if (forward.contains(key)) {
					kept.add(text);
				} else {
					removed++;
				}
			} catch (NumberFormatException e) {
				removed++;
			}
		}
		line.switches.clear();
		line.switches.addAll(kept);
		return removed;
	}

	/** Parses a "cx,cz" cell entry, or null. */
	private static int[] parseCell(String text) {
		int comma = text.indexOf(',');
		if (comma <= 0) {
			return null;
		}
		try {
			return new int[] { Integer.parseInt(text.substring(0, comma).trim()),
					Integer.parseInt(text.substring(comma + 1).trim()) };
		} catch (NumberFormatException e) {
			return null;
		}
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
		return build(server, level, null);
	}

	public static Result build(MinecraftServer server, ServerLevel level, ServerPlayer actor) {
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
		LinePlan plan = planOf(state, line, level);
		if (plan == null) {
			return Result.fail("按当前地形重新计算线路失败，请重新规划");
		}
		String error = BuildService.start(server, level, state, line, plan, actor);
		if (error != null) {
			return Result.fail(error);
		}
		return Result.ok("开始施工：" + line.displayName() + "，" + line.summary
				+ "。方块改动前会先备份，/rail stop 可中途停止，/rail undo 可撤销");
	}

	/** Continues a build that was stopped midway, keeping the backup from the first part. */
	public static Result resume(MinecraftServer server, ServerLevel level) {
		return resume(server, level, null);
	}

	public static Result resume(MinecraftServer server, ServerLevel level, ServerPlayer actor) {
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
		LinePlan plan = planOf(state, line, level);
		if (plan == null) {
			return Result.fail("按当前地形重新计算线路失败，请重新规划");
		}
		int from = line.buildIndex;
		String error = BuildService.resume(server, level, state, line, plan, actor);
		if (error != null) {
			return Result.fail(error);
		}
		return Result.ok("继续施工：" + line.displayName() + "（从第 " + from + " 个区块接着铺）");
	}

	public static Result stop(MinecraftServer server) {
		if (BuildService.stop(server, "手动停止")) {
			return Result.ok("已暂停施工，已铺部分保留；右键规划仪或 /rail resume 可继续，/rail undo 可撤销");
		}
		return Result.fail("当前没有在施工");
	}

	public static String status(MinecraftServer server) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		StringBuilder text = new StringBuilder();
		text.append("TwinRail [").append(line.displayName()).append("] 状态 ").append(line.status);
		if (line.hasStart) {
			text.append("；起点 (").append(line.startX).append(", ").append(line.startZ).append(")");
		}
		if (line.hasEnd) {
			text.append("；终点 (").append(line.endX).append(", ").append(line.endZ).append(")");
		}
		if (state.forbidden != null && !state.forbidden.isEmpty()) {
			text.append("；禁行 ").append(state.forbidden.size()).append(" 格");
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
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = undoLine(state, snapshot);
		line.status = "UNDONE";
		line.buildIndex = 0;
		// Chunks frozen before a merge were not part of this job and are still standing; only the freshly
		// laid part is gone, so the line falls back to its frozen chunks (empty when never merged). Once no
		// built chunks remain the line counts as never built and its start/end can be edited in place again.
		line.built = new ArrayList<>(line.frozen == null ? List.of() : line.frozen);
		if (line.fresh != null) {
			line.fresh.clear();
		}
		RailStore.save(server, state);
		return Result.ok("已撤销：" + snapshot.line + "，恢复 " + restored + " 格原方块");
	}

	/** Finds the line a build backup belongs to (by code, then name); falls back to the active line. */
	private static RailStore.LineData undoLine(RailStore.State state, Snapshot snapshot) {
		if (snapshot.lineCode != null && !snapshot.lineCode.isEmpty()) {
			for (RailStore.LineData line : state.lines) {
				if (snapshot.lineCode.equals(line.code) && hasBuilt(line)) {
					return line;
				}
			}
		}
		if (snapshot.line != null && !snapshot.line.isEmpty()) {
			for (RailStore.LineData line : state.lines) {
				if (snapshot.line.equals(line.displayName()) && hasBuilt(line)) {
					return line;
				}
			}
		}
		if (snapshot.lineCode != null && !snapshot.lineCode.isEmpty()) {
			for (RailStore.LineData line : state.lines) {
				if (snapshot.lineCode.equals(line.code)) {
					return line;
				}
			}
		}
		return state.activeLine();
	}

	// ---- Marker undo (separate from undoing a built line) ----

	/** How many marker states a line keeps for the "undo marks" button. */
	private static final int MARK_HISTORY_LIMIT = 40;

	/** Remembers the current markers of the line before an edit so "undo marks" can step back. */
	private static void pushMarks(RailStore.State state, RailStore.LineData line) {
		if (line == null) {
			return;
		}
		if (line.marksHistory == null) {
			line.marksHistory = new ArrayList<>();
		}
		RailStore.Marks snap = new RailStore.Marks();
		snap.hasStart = line.hasStart;
		snap.hasEnd = line.hasEnd;
		snap.startX = line.startX;
		snap.startZ = line.startZ;
		snap.endX = line.endX;
		snap.endZ = line.endZ;
		snap.forbidden = new ArrayList<>(state.forbidden == null ? List.of() : state.forbidden);
		snap.soft = new ArrayList<>(state.soft == null ? List.of() : state.soft);
		snap.waypoints = new ArrayList<>(line.waypoints == null ? List.of() : line.waypoints);
		snap.switches = new ArrayList<>(line.switches == null ? List.of() : line.switches);
		snap.materialBoxes = new ArrayList<>(line.materialBoxes == null ? List.of() : line.materialBoxes);
		line.marksHistory.add(snap);
		while (line.marksHistory.size() > MARK_HISTORY_LIMIT) {
			line.marksHistory.remove(0);
		}
	}

	/** Undoes the last marker edit (start/end, forbidden, soft, waypoint, switch, material box) of the active line. */
	public static Result undoMarks(MinecraftServer server, ServerLevel level) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再撤销标记");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (line.marksHistory == null || line.marksHistory.isEmpty()) {
			return Result.fail("没有可撤销的标记操作（起点终点、禁行、软避让、途经点、道岔、材料箱都算标记）");
		}
		RailStore.Marks old = line.marksHistory.remove(line.marksHistory.size() - 1);
		List<String> parts = new ArrayList<>();
		boolean routeChanged = false;
		if (line.hasStart != old.hasStart
				|| (line.hasStart && (line.startX != old.startX || line.startZ != old.startZ))) {
			parts.add(old.hasStart ? "起点" : "起点（清空）");
			routeChanged = true;
		}
		if (line.hasEnd != old.hasEnd || (line.hasEnd && (line.endX != old.endX || line.endZ != old.endZ))) {
			parts.add(old.hasEnd ? "终点" : "终点（清空）");
			routeChanged = true;
		}
		boolean forbiddenChanged = describeMarkDiff(parts, "禁行", old.forbidden, state.forbidden);
		forbiddenChanged |= describeMarkDiff(parts, "软避让", old.soft, state.soft);
		routeChanged |= forbiddenChanged;
		routeChanged |= describeMarkDiff(parts, "途经点", old.waypoints, line.waypoints);
		describeMarkDiff(parts, "道岔", old.switches, line.switches);
		describeMarkDiff(parts, "材料箱", old.materialBoxes, line.materialBoxes);
		line.hasStart = old.hasStart;
		line.hasEnd = old.hasEnd;
		line.startX = old.startX;
		line.startZ = old.startZ;
		line.endX = old.endX;
		line.endZ = old.endZ;
		state.forbidden = new ArrayList<>(old.forbidden);
		state.soft = new ArrayList<>(old.soft);
		line.waypoints = new ArrayList<>(old.waypoints);
		line.switches = new ArrayList<>(old.switches);
		line.materialBoxes = new ArrayList<>(old.materialBoxes);
		line.autoSoftCache = null;
		if (forbiddenChanged) {
			afterForbiddenChange(state);
		} else if (routeChanged) {
			afterForbiddenChange(line);
		}
		RailStore.save(server, state);
		return Result.ok("已撤销标记操作：" + String.join("、", parts) + "；现有禁行 " + state.forbidden.size() + " 格、软避让 "
				+ state.soft.size() + " 格、途经点 " + line.waypoints.size() + " 个、道岔 " + line.switches.size() + " 处"
				+ (routeChanged ? "，重新规划后生效" : ""));
	}

	/** Appends "撤销/恢复 X N 格" when two mark lists differ; true when they differ. */
	private static boolean describeMarkDiff(List<String> parts, String label, List<String> before, List<String> now) {
		List<String> a = before == null ? List.of() : before;
		List<String> b = now == null ? List.of() : now;
		int restored = 0;
		int removed = 0;
		for (String s : a) {
			if (!b.contains(s)) {
				restored++;
			}
		}
		for (String s : b) {
			if (!a.contains(s)) {
				removed++;
			}
		}
		if (restored > 0) {
			parts.add("恢复" + label + " " + restored + " 处");
		}
		if (removed > 0) {
			parts.add("撤销" + label + " " + removed + " 处");
		}
		return restored > 0 || removed > 0;
	}

	// ---- Forbidden cells ----

	/** Global forbidden cells shared by every line. */
	public static Set<Long> forbiddenCells(RailStore.State state) {
		return cellsOf(state == null ? null : state.forbidden);
	}

	/** Parses "cx,cz" entries into interned cell keys, skipping malformed text. */
	private static Set<Long> cellsOf(List<String> texts) {
		Set<Long> cells = new HashSet<>();
		if (texts == null) {
			return cells;
		}
		for (String text : texts) {
			int[] cell = parseCell(text);
			if (cell != null) {
				cells.add(RailStore.cellKey(cell[0], cell[1]));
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
		line.autoSoftCache = null;
	}

	/** A global forbidden / soft-avoid change can invalidate every line's planned route. */
	private static void afterForbiddenChange(RailStore.State state) {
		for (RailStore.LineData other : state.lines) {
			afterForbiddenChange(other);
		}
	}

	/** Reminder appended to global forbidden edits when some line is waiting for a replan. */
	private static String forbiddenHint(RailStore.State state) {
		for (RailStore.LineData other : state.lines) {
			if (other.readyToPlan() && "IDLE".equals(other.status)) {
				return "。禁行/软避让对所有线路生效，记得重新规划";
			}
		}
		return "";
	}

	/** Adds or removes one 16x16 cell. */
	public static Result setForbidden(MinecraftServer server, ServerLevel level, int cx, int cz, boolean forbid) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改禁行区");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String text = RailStore.cellText(cx, cz);
		boolean present = state.forbidden.contains(text);
		boolean softPresent = state.soft.contains(text);
		String message;
		if (forbid) {
			pushMarks(state, line);
			// 禁行/撤销 tool: clicking an empty cell forbids it, clicking a marked cell undoes that one mark.
			if (present) {
				state.forbidden.remove(text);
				message = "已撤销禁行格子 (" + cx + ", " + cz + ")";
			} else if (softPresent) {
				state.soft.remove(text);
				message = "已撤销软避让格子 (" + cx + ", " + cz + ")";
			} else {
				state.forbidden.add(text);
				message = "已标记禁行格子 (" + cx + ", " + cz + ")";
			}
		} else if (softPresent && !present) {
			pushMarks(state, line);
			state.soft.remove(text);
			message = "已撤销软避让格子 (" + cx + ", " + cz + ")";
		} else if (present) {
			pushMarks(state, line);
			state.forbidden.remove(text);
			message = "已撤销禁行格子 (" + cx + ", " + cz + ")";
		} else {
			return Result.ok("格子 (" + cx + ", " + cz + ") 本来就不是禁行区");
		}
		afterForbiddenChange(state);
		RailStore.save(server, state);
		message += "；现有禁行 " + state.forbidden.size() + " 格、软避让 " + state.soft.size() + " 格" + forbiddenHint(state);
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
		int count = state.forbidden.size();
		if (count > 0) {
			pushMarks(state, line);
		}
		state.forbidden.clear();
		afterForbiddenChange(state);
		RailStore.save(server, state);
		return Result.ok(count == 0 ? "本来就没有禁行区" : "已清空禁行区（" + count + " 格，对所有线路生效），记得重新规划");
	}

	/** Remember corner A of a rectangle for this player (map item or planner item). */
	public static Result rectCornerA(MinecraftServer server, ServerLevel level, Player player, int x, int z) {
		int cx = AStarPlanner.cell(x);
		int cz = AStarPlanner.cell(z);
		RECT_A.put(player.getUUID(), new int[] { cx, cz });
		return Result.ok("已记下矩形角 A：格子 (" + cx + ", " + cz + ") 即区域 x=" + cx * 16 + ".." + (cx * 16 + 15)
				+ ", z=" + cz * 16 + ".." + (cz * 16 + 15) + "。再选对角 B 完成圈选（潜行+右键可取消角 A）");
	}

	/** Forgets the pending corner A of this player. */
	public static void clearCornerA(Player player) {
		RECT_A.remove(player.getUUID());
	}

	/** Marks (or erases) every forbidden cell of the rectangle A..B. */
	public static Result rectCornerB(MinecraftServer server, ServerLevel level, Player player, int x, int z) {
		int[] a = RECT_A.get(player.getUUID());
		if (a == null) {
			return Result.fail("还没有选角 A：先点矩形的一个角");
		}
		Result result = toggleRect(server, level, a[0], a[1], AStarPlanner.cell(x), AStarPlanner.cell(z));
		if (result.ok()) {
			RECT_A.remove(player.getUUID());
		}
		return result;
	}

	/** Marks (or erases) every soft-avoid cell of the rectangle A..B. */
	public static Result rectSoftCornerB(MinecraftServer server, ServerLevel level, Player player, int x, int z) {
		int[] a = RECT_A.get(player.getUUID());
		if (a == null) {
			return Result.fail("还没有选角 A：先点矩形的一个角");
		}
		Result result = toggleRectSoft(server, level, a[0], a[1], AStarPlanner.cell(x), AStarPlanner.cell(z));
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
		int ccx = AStarPlanner.cell(player.getBlockX());
		int ccz = AStarPlanner.cell(player.getBlockZ());
		Set<String> current = new HashSet<>(state.forbidden);
		List<String> additions = new ArrayList<>();
		for (int cx = ccx - radius; cx <= ccx + radius; cx++) {
			for (int cz = ccz - radius; cz <= ccz + radius; cz++) {
				String text = RailStore.cellText(cx, cz);
				if (current.add(text)) {
					additions.add(text);
				}
			}
		}
		int added = additions.size();
		if (added > 0) {
			pushMarks(state, line);
			state.forbidden.addAll(additions);
		}
		afterForbiddenChange(state);
		RailStore.save(server, state);
		int side = radius * 2 + 1;
		if (added == 0) {
			return Result.ok("以你为中心的 " + side + "×" + side + " 禁行区已经标过了；现有禁行 " + state.forbidden.size()
					+ " 格");
		}
		return Result.ok("已标记以你为中心的 " + side + "×" + side + " 禁行区（新加 " + added + " 格，对所有线路生效）；现有禁行 "
				+ state.forbidden.size() + " 格" + forbiddenHint(state));
	}

	/** All cells between the two corner cells: marked forbidden, or erased if every one is already forbidden. */
	public static Result toggleRect(MinecraftServer server, ServerLevel level, int acx, int acz, int bcx, int bcz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改禁行区");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int x0 = Math.min(acx, bcx);
		int x1 = Math.max(acx, bcx);
		int z0 = Math.min(acz, bcz);
		int z1 = Math.max(acz, bcz);
		int total = (x1 - x0 + 1) * (z1 - z0 + 1);
		List<String> texts = new ArrayList<>();
		boolean allPresent = true;
		Set<String> current = new HashSet<>(state.forbidden);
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
		pushMarks(state, line);
		if (erase) {
			state.forbidden.removeAll(texts);
		} else {
			for (String text : texts) {
				if (!current.contains(text)) {
					state.forbidden.add(text);
				}
			}
		}
		afterForbiddenChange(state);
		RailStore.save(server, state);
		String area = "格子 (" + x0 + ".." + x1 + ", " + z0 + ".." + z1 + ") 共 " + total + " 格";
		String message = erase ? "已擦除矩形禁行区：" + area : "已标记矩形禁行区：" + area;
		return Result.ok(message + "（对所有线路生效）；现有禁行 " + state.forbidden.size() + " 格" + forbiddenHint(state));
	}

	/** All cells between the two corner cells as soft avoid: marked, or erased if every one is already soft. */
	public static Result toggleRectSoft(MinecraftServer server, ServerLevel level, int acx, int acz, int bcx, int bcz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改软避让");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int x0 = Math.min(acx, bcx);
		int x1 = Math.max(acx, bcx);
		int z0 = Math.min(acz, bcz);
		int z1 = Math.max(acz, bcz);
		int total = (x1 - x0 + 1) * (z1 - z0 + 1);
		List<String> texts = new ArrayList<>();
		boolean allPresent = true;
		Set<String> current = new HashSet<>(state.soft);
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
		pushMarks(state, line);
		if (erase) {
			state.soft.removeAll(texts);
		} else {
			for (String text : texts) {
				if (!current.contains(text)) {
					state.forbidden.remove(text); // soft wins over hard on the same cell
					state.soft.add(text);
				}
			}
		}
		afterForbiddenChange(state);
		RailStore.save(server, state);
		String area = "格子 (" + x0 + ".." + x1 + ", " + z0 + ".." + z1 + ") 共 " + total + " 格";
		String message = erase ? "已擦除矩形软避让：" + area : "已标记矩形软避让（黄色，可穿但代价高）：" + area;
		return Result.ok(message + "（对所有线路生效）；现有软避让 " + state.soft.size() + " 格" + forbiddenHint(state));
	}

	// ---- Soft avoid cells ----

	/** Global soft-avoid cells shared by every line. */
	public static Set<Long> softCells(RailStore.State state) {
		return cellsOf(state == null ? null : state.soft);
	}

	/** Toggles one soft-avoid cell: passable but expensive for the planner. */
	public static Result setSoft(MinecraftServer server, ServerLevel level, int cx, int cz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改软避让");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		pushMarks(state, line);
		String text = RailStore.cellText(cx, cz);
		boolean removed = state.soft.remove(text);
		String message;
		if (removed) {
			message = "已取消软避让格子 (" + cx + ", " + cz + ")";
		} else {
			state.forbidden.remove(text); // soft wins over hard on the same cell
			state.soft.add(text);
			message = "已标记软避让格子 (" + cx + ", " + cz + ")（黄色，可穿但代价高）";
		}
		afterForbiddenChange(state);
		RailStore.save(server, state);
		return Result.ok(message + "；现有软避让 " + state.soft.size() + " 格" + forbiddenHint(state));
	}

	public static Result clearSoft(MinecraftServer server) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int count = state.soft.size();
		if (count > 0) {
			pushMarks(state, line);
		}
		state.soft.clear();
		afterForbiddenChange(state);
		RailStore.save(server, state);
		return Result.ok(count == 0 ? "本来就没有软避让" : "已清空软避让（" + count + " 格，对所有线路生效），记得重新规划");
	}

	/** Persists the auto-detected water cells of the current route bbox as player-marked soft avoid. */
	public static Result markWaterSoft(MinecraftServer server, ServerLevel level) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (line.corners.size() < 2) {
			return Result.fail("先规划一次线路，才有范围可扫水面");
		}
		Set<Long> auto = ensureAutoSoftCache(server, level, line);
		Set<Long> hard = forbiddenCells(state);
		List<String> additions = new ArrayList<>();
		int room = Math.max(0, 5000 - state.soft.size());
		for (long key : auto) {
			if (additions.size() >= room) {
				break;
			}
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (hard.contains(key)) {
				continue;
			}
			String text = RailStore.cellText(cx, cz);
			if (!state.soft.contains(text) && !additions.contains(text)) {
				additions.add(text);
			}
		}
		int added = additions.size();
		if (added > 0) {
			pushMarks(state, line);
			state.soft.addAll(additions);
		}
		afterForbiddenChange(state);
		RailStore.save(server, state);
		return Result.ok(added == 0 ? "范围内没有新的水面格需要标（或已标满）"
				: "已把范围内 " + added + " 个水面格标为软避让（共 " + state.soft.size() + " 格，对所有线路生效），记得重新规划");
	}

	/** Returns the cached water suggestions, scanning the current route bbox once when needed. */
	public static Set<Long> ensureAutoSoftCache(MinecraftServer server, ServerLevel level, RailStore.LineData line) {
		if (line.autoSoftCache != null) {
			return line.autoSoftCache;
		}
		List<int[]> anchors = new ArrayList<>();
		anchors.add(new int[] { AStarPlanner.cell(line.startX), AStarPlanner.cell(line.startZ) });
		for (String text : line.waypoints) {
			int[] cell = parseCell(text);
			if (cell != null) {
				anchors.add(cell);
			}
		}
		anchors.add(new int[] { AStarPlanner.cell(line.endX), AStarPlanner.cell(line.endZ) });
		RailStore.State state = TwinRail.state(server);
		Set<Long> auto = autoWaterCells(line, anchors, forbiddenCells(state), softCells(state),
				new McTerrain(level));
		line.autoSoftCache = auto;
		return auto;
	}

	// ---- Waypoints ----

	/** Toggles one waypoint cell the route must pass through, keeping its order of insertion. */
	public static Result toggleWaypoint(MinecraftServer server, ServerLevel level, int cx, int cz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改途经点");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("这条线在另一个维度，请到那个维度里标途经点");
		}
		line.dimension = dimension;
		String text = RailStore.cellText(cx, cz);
		if (!line.waypoints.contains(text) && line.waypoints.size() >= 16) {
			return Result.fail("途经点最多 16 个，先清掉一些");
		}
		pushMarks(state, line);
		boolean removed = line.waypoints.remove(text);
		String message;
		if (removed) {
			message = "已移除途经点 (" + cx + ", " + cz + ")";
		} else {
			line.waypoints.add(text);
			message = "已加入途经点第 " + line.waypoints.size() + " 个：(" + cx + ", " + cz + ")";
		}
		afterForbiddenChange(line);
		RailStore.save(server, state);
		return Result.ok(message + "；现有途经点 " + line.waypoints.size() + " 个" + replanHint(line));
	}

	public static Result clearWaypoints(MinecraftServer server) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int count = line.waypoints.size();
		if (count > 0) {
			pushMarks(state, line);
		}
		line.waypoints.clear();
		afterForbiddenChange(line);
		RailStore.save(server, state);
		return Result.ok(count == 0 ? "本来就没有途经点" : "已清空途经点（" + count + " 个），记得重新规划");
	}

	// ---- Reserved switches (v3) ----

	/**
	 * Cycles a reserved junction at the forward-line block nearest the clicked cell:
	 * none -> right-side opening -> left-side opening -> none.
	 */
	public static Result toggleSwitch(MinecraftServer server, ServerLevel level, int cx, int cz) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再管道岔预留");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (line.corners.size() < 2) {
			return Result.fail("先规划一次线路，再选道岔位置");
		}
		LinePlan plan = planOf(state, line, level);
		if (plan == null) {
			return Result.fail("按当前地形重算线路失败，请重新规划");
		}
		int centerX = cx * 16 + 8;
		int centerZ = cz * 16 + 8;
		int best = -1;
		int bestDist = Integer.MAX_VALUE;
		for (int i = 0; i < plan.forward.size(); i++) {
			LinePlan.TrackBlock b = plan.forward.get(i);
			if ((b.x >> 4) != cx || (b.z >> 4) != cz) {
				continue;
			}
			int d = Math.abs(b.x - centerX) + Math.abs(b.z - centerZ);
			if (d < bestDist) {
				bestDist = d;
				best = i;
			}
		}
		if (best < 0) {
			return Result.fail("这一格里没有正向线的轨道，选一个亮绿段或线路经过的格子");
		}
		LinePlan.TrackBlock b = plan.forward.get(best);
		if (b.corner) {
			return Result.fail("弯道及弯道附近不适合设道岔，选一段直线");
		}
		// Cycle: remove existing at this block, else add right (+1), else flip to left (-1).
		int found = -1;
		for (int i = 0; i < line.switches.size(); i++) {
			int[] parts = parseSwitch(line.switches.get(i));
			if (parts != null && parts[0] == b.x && parts[1] == b.z) {
				found = i;
				break;
			}
		}
		pushMarks(state, line);
		String message;
		if (found >= 0) {
			int[] parts = parseSwitch(line.switches.get(found));
			if (parts[2] > 0) {
				line.switches.set(found, b.x + "," + b.z + ",-1");
				message = "道岔预留改为左侧开口 (" + b.x + ", " + b.z + ")";
			} else {
				line.switches.remove(found);
				message = "已取消道岔预留 (" + b.x + ", " + b.z + ")";
			}
		} else {
			line.switches.add(b.x + "," + b.z + ",1");
			message = "已预留道岔 (" + b.x + ", " + b.z + ")，右侧开口（远离反向线一侧）；再点一次换左侧，第三次取消";
		}
		RailStore.save(server, state);
		return Result.ok(message + "；现有道岔预留 " + line.switches.size() + " 处。已铺好的部分要撤销重铺才会生效");
	}

	private static int[] parseSwitch(String text) {
		String[] parts = text.split(",");
		if (parts.length != 3) {
			return null;
		}
		try {
			return new int[] { Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
					Integer.parseInt(parts[2].trim()) };
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Switch reservations of the active line as {@code [x, z, side]} triples. */
	public static List<int[]> switchList(RailStore.LineData line) {
		List<int[]> out = new ArrayList<>();
		for (String text : line.switches) {
			int[] parts = parseSwitch(text);
			if (parts != null) {
				out.add(parts);
			}
		}
		return out;
	}

	// ---- Material boxes & audit (v6) ----

	/** Human name of a plan index: 0 = 方案一, 1 = 方案二, ... */
	public static String planName(int index) {
		return "方案" + (char) ('一' + index);
	}

	/** Toggles one container (chest / barrel / shulker box) as a material source of the active line. */
	public static Result toggleMaterialBox(MinecraftServer server, ServerLevel level, int x, int y, int z) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("这条线在另一个维度，请到那个维度里登记材料箱");
		}
		BlockPos pos = new BlockPos(x, y, z);
		if (!(level.getBlockEntity(pos) instanceof Container)) {
			return Result.fail("(" + x + ", " + y + ", " + z + ") 不是箱子 / 木桶 / 潜影盒，不能登记为材料箱");
		}
		if (line.materialBoxes == null) {
			line.materialBoxes = new ArrayList<>();
		}
		String text = MaterialAudit.posText(pos);
		pushMarks(state, line);
		boolean removed = line.materialBoxes.remove(text);
		if (!removed) {
			line.materialBoxes.add(text);
		}
		if (line.dimension.isEmpty()) {
			line.dimension = dimension;
		}
		RailStore.save(server, state);
		return Result.ok((removed ? "已取消材料箱 " : "已登记材料箱 ") + "(" + x + ", " + y + ", " + z + ")；本线现有材料箱 "
				+ line.materialBoxes.size() + " 个");
	}

	/** Registers every container within {@code radius} blocks (horizontal) of the line's start (or the player). */
	public static Result addNearbyMaterialBoxes(MinecraftServer server, ServerLevel level, ServerPlayer player,
			int radius) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("这条线在另一个维度，请到那个维度里登记材料箱");
		}
		if (line.materialBoxes == null) {
			line.materialBoxes = new ArrayList<>();
		}
		int centreX = line.hasStart ? line.startX : player.getBlockX();
		int centreZ = line.hasStart ? line.startZ : player.getBlockZ();
		int minCx = (centreX - radius) >> 4;
		int maxCx = (centreX + radius) >> 4;
		int minCz = (centreZ - radius) >> 4;
		int maxCz = (centreZ + radius) >> 4;
		int added = 0;
		List<String> additions = new ArrayList<>();
		for (int cx = minCx; cx <= maxCx; cx++) {
			for (int cz = minCz; cz <= maxCz; cz++) {
				if (!level.hasChunk(cx, cz)) {
					continue;
				}
				for (BlockEntity be : level.getChunk(cx, cz).getBlockEntities().values()) {
					if (!(be instanceof Container)) {
						continue;
					}
					BlockPos pos = be.getBlockPos();
					long dx = pos.getX() - centreX;
					long dz = pos.getZ() - centreZ;
					if (dx * dx + dz * dz > (long) radius * radius) {
						continue;
					}
					String text = MaterialAudit.posText(pos);
					if (!line.materialBoxes.contains(text) && !additions.contains(text)) {
						additions.add(text);
						added++;
					}
				}
			}
		}
		if (added > 0) {
			pushMarks(state, line);
			line.materialBoxes.addAll(additions);
		}
		if (added > 0 && line.dimension.isEmpty()) {
			line.dimension = dimension;
		}
		RailStore.save(server, state);
		String where = line.hasStart ? "起点" : "你身边";
		if (line.materialBoxes.isEmpty()) {
			return Result.ok(where + " " + radius + " 格内没有找到未登记的箱子 / 木桶 / 潜影盒");
		}
		return Result.ok((added > 0 ? "已登记" + where + " " + radius + " 格内的 " + added + " 个容器"
				: where + " " + radius + " 格内的容器都已经登记过了") + "；本线现有材料箱 " + line.materialBoxes.size() + " 个");
	}

	/** Clears all registered material boxes of the active line (only the registration, never the blocks). */
	public static Result clearMaterialBoxes(MinecraftServer server) {
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		int count = line.materialBoxes == null ? 0 : line.materialBoxes.size();
		if (line.materialBoxes == null) {
			line.materialBoxes = new ArrayList<>();
		}
		if (count > 0) {
			pushMarks(state, line);
		}
		line.materialBoxes.clear();
		RailStore.save(server, state);
		return Result.ok(count == 0 ? "本来就没有登记材料箱" : "已清除全部材料箱登记（" + count + " 个，箱子本身没动）");
	}

	/** Exact material list of the active line vs material boxes and the player's backpack. */
	public static Result materialReport(MinecraftServer server, ServerLevel level, ServerPlayer player) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先等施工结束（或暂停）再看材料清单");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (line.corners == null || line.corners.size() < 2) {
			return Result.fail("先规划一次线路，才有材料清单");
		}
		String dimension = level.dimension().identifier().toString();
		if (!line.dimension.isEmpty() && !line.dimension.equals(dimension)) {
			return Result.fail("这条线在另一个维度，请到那个维度里查看材料");
		}
		LinePlan plan = planOf(state, line, level);
		if (plan == null) {
			return Result.fail("按当前地形重新计算线路失败");
		}
		List<int[]> chunks = MaterialAudit.chunksOf(plan);
		Map<Item, Integer> need = MaterialAudit.count(level, plan, line.displayName(), switchList(line), chunks, 0,
				line.style);
		Map<Item, Integer> boxes = MaterialAudit.countBoxes(level, line.materialBoxes);
		Map<Item, Integer> inventory = MaterialAudit.countInventory(player);
		String report = MaterialAudit.reportText(need, boxes, inventory);
		String missing = MaterialAudit.missingText(need, boxes, inventory);
		String tail = missing.isEmpty() ? "。材料够了，可以开工" : "。还缺：" + missing;
		return Result.ok(report + "；材料箱 " + (line.materialBoxes == null ? 0 : line.materialBoxes.size()) + " 个"
				+ tail);
	}

	// ---- Build projection (client ghost blocks) ----

	/**
	 * Collects the planned track blocks (kind 0) and bridge guardrail fence cells (kind 1) within 48 blocks of the
	 * player, capped, so the client can draw them as translucent ghost blocks without loading anything else.
	 */
	public static ProjectionPayload project(ServerLevel level, ServerPlayer player) {
		String dim = level.dimension().identifier().toString();
		RailStore.State state = TwinRail.state(level.getServer());
		RailStore.LineData line = state.activeLine();
		if (line.corners == null || line.corners.size() < 2
				|| (!line.dimension.isEmpty() && !line.dimension.equals(dim))) {
			return ProjectionPayload.empty(dim);
		}
		LinePlan plan;
		try {
			plan = planOf(state, line, level);
		} catch (RuntimeException e) {
			plan = null;
		}
		if (plan == null) {
			return ProjectionPayload.empty(dim);
		}
		int px = player.getBlockX();
		int pz = player.getBlockZ();
		int radius = 48;
		int cap = 1800;
		List<int[]> out = new ArrayList<>();
		Set<Long> seen = new HashSet<>();
		for (List<LinePlan.TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (LinePlan.TrackBlock b : track) {
				if (withinRadius(b.x, b.z, px, pz, radius)) {
					addProjection(out, seen, b.x, b.y, b.z, 0, cap);
				}
			}
		}
		for (List<LinePlan.TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (int i = 0; i < track.size(); i++) {
				LinePlan.TrackBlock b = track.get(i);
				if (b.section != Section.BRIDGE) {
					continue;
				}
				Direction left = projectAlong(track, i).getCounterClockWise();
				for (int lat : new int[] { -2, 2 }) {
					int x = b.x + left.getStepX() * lat;
					int z = b.z + left.getStepZ() * lat;
					if (withinRadius(x, z, px, pz, radius)) {
						addProjection(out, seen, x, b.y, z, 1, cap);
					}
				}
			}
		}
		int n = out.size();
		int[] x = new int[n];
		int[] y = new int[n];
		int[] z = new int[n];
		int[] kind = new int[n];
		for (int i = 0; i < n; i++) {
			x[i] = out.get(i)[0];
			y[i] = out.get(i)[1];
			z[i] = out.get(i)[2];
			kind[i] = out.get(i)[3];
		}
		return new ProjectionPayload(x, y, z, kind, dim);
	}

	private static boolean withinRadius(int x, int z, int px, int pz, int radius) {
		long dx = x - px;
		long dz = z - pz;
		return dx * dx + dz * dz <= (long) radius * radius;
	}

	private static void addProjection(List<int[]> out, Set<Long> seen, int x, int y, int z, int kind, int cap) {
		if (out.size() >= cap || !seen.add(LinePlan.key(x, y, z))) {
			return;
		}
		out.add(new int[] { x, y, z, kind });
	}

	private static Direction projectAlong(List<LinePlan.TrackBlock> track, int i) {
		LinePlan.TrackBlock cur = track.get(i);
		LinePlan.TrackBlock other = i > 0 ? track.get(i - 1) : track.get(i + 1);
		int dx = Integer.signum(cur.x - other.x);
		int dz = Integer.signum(cur.z - other.z);
		if (i == 0) {
			LinePlan.TrackBlock next = track.get(1);
			dx = Integer.signum(next.x - cur.x);
			dz = Integer.signum(next.z - cur.z);
		}
		if (dx > 0) {
			return Direction.EAST;
		}
		if (dx < 0) {
			return Direction.WEST;
		}
		return dz > 0 ? Direction.SOUTH : Direction.NORTH;
	}

	// ---- Custom bridge components (v7) ----

	/** Sets one component block (base / fence / lamp / pillar) of the active line; blank resets it to the default. */
	public static Result setStyle(MinecraftServer server, String key, String rawId) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改构件方块");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (line.style == null) {
			line.style = new RailStore.Style();
		}
		String id = BuildStyle.normalizeId(rawId);
		if (id == null) {
			return Result.fail("不认识这个方块：" + rawId + "（要写方块 id，如 minecraft:stone_bricks）");
		}
		String label;
		switch (key == null ? "" : key) {
			case "base" -> {
				line.style.base = id;
				label = "轨下地基";
			}
			case "fence" -> {
				line.style.fence = id;
				label = "两侧护栏";
			}
			case "lamp" -> {
				line.style.lamp = id;
				label = "上方灯";
			}
			case "pillar" -> {
				line.style.pillar = id;
				label = "下方柱子";
			}
			default -> {
				return Result.fail("构件名只能是 base / fence / lamp / pillar");
			}
		}
		RailStore.save(server, state);
		return Result.ok(label + (id.isEmpty() ? " 已恢复默认方块" : " 已改为 " + id));
	}

	/** Sets all four component blocks at once (from the map's style panel); invalid ids are rejected as a whole. */
	public static Result setStyles(MinecraftServer server, String base, String fence, String lamp, String pillar) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再改构件方块");
		}
		String[] ids = new String[4];
		String[] raws = { base, fence, lamp, pillar };
		String[] labels = { "轨下地基", "两侧护栏", "上方灯", "下方柱子" };
		for (int i = 0; i < 4; i++) {
			ids[i] = BuildStyle.normalizeId(raws[i]);
			if (ids[i] == null) {
				return Result.fail(labels[i] + " 的方块 id 不认识：" + raws[i]);
			}
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if (line.style == null) {
			line.style = new RailStore.Style();
		}
		line.style.base = ids[0];
		line.style.fence = ids[1];
		line.style.lamp = ids[2];
		line.style.pillar = ids[3];
		RailStore.save(server, state);
		return Result.ok("构件方块已保存：" + labels[0] + "=" + orDefault(ids[0]) + "，" + labels[1] + "="
				+ orDefault(ids[1]) + "，" + labels[2] + "=" + orDefault(ids[2]) + "，" + labels[3] + "="
				+ orDefault(ids[3]) + "；重新施工后生效");
	}

	private static String orDefault(String id) {
		return id == null || id.isEmpty() ? "默认" : id;
	}

	// ---- Candidate routes (v4) ----

	/** Makes candidate {@code idx} (0 = current, 1..n = alternates) the line's primary route. */
	public static Result selectRoute(MinecraftServer server, ServerLevel level, int idx) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工再切换方案");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		if ("IDLE".equals(line.status)) {
			return Result.fail("起终点或禁行区改过了，先重新规划再选方案");
		}
		if (idx == 0) {
			return Result.ok("当前显示的就是方案一");
		}
		if (line.alternates == null || line.alternates.size() < idx) {
			return Result.fail("没有" + planName(idx) + "：先重新规划一次，会给出更直 / 更短两条备选");
		}
		List<List<Point>> all = new ArrayList<>();
		all.add(line.corners);
		all.addAll(line.alternates);
		if (idx >= all.size()) {
			return Result.fail("没有" + planName(idx) + "（共 " + all.size() + " 个方案）");
		}
		List<Point> chosen = all.get(idx);
		List<List<Point>> others = new ArrayList<>();
		for (int i = 0; i < all.size(); i++) {
			if (i != idx) {
				others.add(all.get(i));
			}
		}
		McTerrain terrain = new McTerrain(level);
		LinePlan plan = LinePlan.compute(chosen, terrain,
				builtObstacles(state, line, level.dimension().identifier().toString(), terrain));
		if (plan == null) {
			return Result.fail("该方案纵断面计算失败，换一个方案试试");
		}
		int stale = pruneStaleSwitches(line, plan);
		line.corners = new ArrayList<>(chosen);
		line.alternates = others.size() > 2 ? new ArrayList<>(others.subList(0, 2)) : others;
		line.summary = plan.stats.summary();
		line.materials = plan.materials();
		line.status = "PLANNED";
		line.buildIndex = 0;
		RailStore.save(server, state);
		String staleNote = stale > 0 ? "；有 " + stale + " 个道岔预留不在新线路上，已清除" : "";
		return Result.ok("已切换到" + planName(idx) + "：" + line.summary + staleNote);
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
			text.append(i + 1).append(". ").append(line.displayName());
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
		line.code = RailStore.nextCode(state);
		line.formalName = name == null || name.isBlank() ? "" : name.trim();
		state.lines.add(line);
		state.active = state.lines.size() - 1;
		RailStore.save(server, state);
		return Result.ok("已新建并切换到线路：" + line.displayName() + "（第 " + state.lines.size() + " 条，自动编号 "
				+ line.code + "）");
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
		return Result.ok("已切换到线路：" + state.activeLine().displayName());
	}

	/** Switches to the line at the given index (0-based); the map directory calls this with the clicked row. */
	public static Result selectLine(MinecraftServer server, int index) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		if (index < 0 || index >= state.lines.size()) {
			return Result.fail("没有这条线路");
		}
		state.active = index;
		RailStore.save(server, state);
		return Result.ok("已切换到线路：" + state.activeLine().displayName() + "（之后施工修的就是这条）");
	}

	/** Switches to the previous (-1) or next (+1) line, wrapping around. */
	public static Result lineStep(MinecraftServer server, int delta) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		int count = state.lines.size();
		if (count <= 1) {
			return Result.ok("现在只有一条线路：" + state.activeLine().displayName() + "（用 /rail line new 新建）");
		}
		state.active = Math.floorMod(state.active + delta, count);
		RailStore.save(server, state);
		return Result.ok("已切换到线路：" + state.activeLine().displayName() + "（第 " + (state.active + 1) + "/" + count
				+ " 条）");
	}

	/** Switches to the previous (-1) or next (+1) line that has a planned route, wrapping around. */
	public static Result plannedStep(MinecraftServer server, int delta) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		List<Integer> planned = new ArrayList<>();
		for (int i = 0; i < state.lines.size(); i++) {
			RailStore.LineData line = state.lines.get(i);
			if (line.corners != null && line.corners.size() >= 2) {
				planned.add(i);
			}
		}
		if (planned.isEmpty()) {
			return Result.ok("还没有规划好的线路，先标起终点并点“重新规划”");
		}
		if (planned.size() == 1) {
			int only = planned.get(0);
			if (state.active != only) {
				state.active = only;
				RailStore.save(server, state);
			}
			return Result.ok("只有一条规划好的线路：" + state.lines.get(only).displayName());
		}
		int pos = planned.indexOf(state.active);
		int next;
		if (pos < 0) {
			next = delta > 0 ? planned.get(0) : planned.get(planned.size() - 1);
		} else {
			next = planned.get(Math.floorMod(pos + delta, planned.size()));
		}
		state.active = next;
		RailStore.save(server, state);
		return Result.ok("已切换到规划好的线路：" + state.activeLine().displayName() + "（第 "
				+ (planned.indexOf(next) + 1) + "/" + planned.size() + " 条已规划）");
	}

	/** Sets or clears the formal name/code of the active line (blank input clears it). */
	public static Result lineRename(MinecraftServer server, String name) {
		if (BuildService.isRunning()) {
			return Result.fail("正在施工中，先停止施工");
		}
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		String old = line.displayName();
		line.formalName = name == null ? "" : name.trim();
		RailStore.save(server, state);
		if (line.formalName.isEmpty()) {
			return Result.ok("已清除正式名，现在只显示自动编号：" + line.displayName());
		}
		return Result.ok("线路正式名已改：" + old + " → " + line.displayName());
	}

}
