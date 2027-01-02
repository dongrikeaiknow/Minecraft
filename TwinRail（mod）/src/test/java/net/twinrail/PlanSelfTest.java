package net.twinrail;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import net.twinrail.data.RailStore;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.plan.Column;
import net.twinrail.plan.ColumnSource;
import net.twinrail.plan.Geometry;
import net.twinrail.plan.HeightPlanner;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.Point;
import net.twinrail.service.RailActions;

/** Plain-Java checks for the pure planning code; no Minecraft needed. */
public final class PlanSelfTest {
	public static void main(String[] args) {
		flatTerrain();
		hillAndWater();
		pairedHeights();
		forbiddenDetour();
		rampRules();
		chainAndSplit();
		liftOverBuilt();
		mergeKeepsBuilt();
		connectAtJointTest();
		connectGapTest();
		connectOverlapTest();
		globalMarksTest();
		System.out.println("PlanSelfTest OK");
	}

	private static void flatTerrain() {
		ColumnSource flat = (x, z) -> new Column(64, Column.DRY);
		AStarPlanner.Result r = AStarPlanner.plan(0, 0, 8, 0, flat);
		assertTrue(r != null, "flat route found");
		assertTrue(r.corners().size() == 2, "straight route has 2 corners: " + r.corners());
		List<Point> blocks = Geometry.blocks(r.corners());
		assertTrue(blocks.size() == 129, "129 blocks for 8 cells inclusive, got " + blocks.size());
		List<Point> revCorners = Geometry.offsetLeft(r.corners(), 2);
		assertTrue(revCorners.size() == 2, "reverse corners " + revCorners);
		assertTrue(revCorners.getFirst().z() == blocks.getFirst().z() - 2, "left of east is north (z-2): " + revCorners);
		LinePlan plan = LinePlan.compute(r.corners(), flat);
		assertTrue(plan != null, "flat plan");
		assertTrue(plan.stats.bridge * 2 > plan.forward.size(),
				"most of the flat line is an elevated bridge: " + plan.stats.summary());
		int deck = 64 + HeightPlanner.CLEARANCE;
		assertTrue(plan.forward.getFirst().y == deck && plan.forward.getLast().y == deck,
				"line starts and ends on the viaduct, got " + plan.forward.getFirst().y + " / " + plan.forward.getLast().y);
		assertTrue(plan.reverse.getFirst().y == deck && plan.reverse.getLast().y == deck,
				"reverse also starts and ends on the viaduct");
		assertTrue(plan.stats.flat == 0 && plan.stats.fill == 0, "no ground section at all: " + plan.stats.summary());
		int maxY = 0;
		for (LinePlan.TrackBlock b : plan.forward) {
			maxY = Math.max(maxY, b.y);
		}
		assertTrue(maxY == 64 + HeightPlanner.CLEARANCE, "deck sits CLEARANCE above flat ground, got " + maxY);
		for (LinePlan.TrackBlock b : plan.reverse) {
			assertTrue(b.y <= 64 + HeightPlanner.CLEARANCE, "reverse never above the deck height");
		}
		System.out.println("flat: " + plan.stats.summary() + " revStart=" + plan.reverse.getFirst().x + "," + plan.reverse.getFirst().z);
	}

	private static void hillAndWater() {
		ColumnSource terrain = (x, z) -> {
			if (x >= 40 && x <= 56) {
				return new Column(72, Column.DRY); // small hill
			}
			if (x >= 100 && x <= 120) {
				return new Column(56, 62); // water
			}
			return new Column(64, Column.DRY);
		};
		AStarPlanner.Result r = AStarPlanner.plan(0, 0, 10, 0, terrain);
		assertTrue(r != null, "terrain route found");
		LinePlan plan = LinePlan.compute(r.corners(), terrain);
		assertTrue(plan != null, "terrain plan");
		System.out.println("terrain: " + plan.stats.summary());
		// water columns must never have rail at or below water surface (62)
		for (LinePlan.TrackBlock b : plan.forward) {
			Column c = terrain.column(b.x, b.z);
			if (c.hasWater()) {
				assertTrue(b.y > c.water(), "rail above water at x=" + b.x + " y=" + b.y);
				assertTrue(b.section == net.twinrail.plan.Section.BRIDGE || b.section == net.twinrail.plan.Section.TUNNEL,
						"water is bridge/tunnel");
			}
		}
		// no ramp at corners
		for (int i = 1; i < plan.forward.size(); i++) {
			LinePlan.TrackBlock a = plan.forward.get(i - 1);
			LinePlan.TrackBlock b = plan.forward.get(i);
			assertTrue(Math.abs(b.y - a.y) <= 1, "height step <= 1 at " + i);
			if (b.y != a.y) {
				assertTrue(!a.nearCorner && !b.nearCorner, "ramp near corner at " + i);
			}
		}
		for (int i = 0; i < plan.forward.size(); i++) {
			assertTrue(plan.reverse.get(i).y == plan.forward.get(i).y,
					"both tracks share one height at index " + i + ": " + plan.forward.get(i).y + " vs "
							+ plan.reverse.get(i).y);
		}
		// reverse differs by offset 2
		List<Point> f = Geometry.blocks(plan.forwardCorners);
		List<Point> rev = Geometry.blocks(plan.reverseCorners);
		assertTrue(rev.size() == f.size(), "same length on straight route, f=" + f.size() + " rev=" + rev.size());
		for (int i = 0; i < f.size(); i++) {
			assertTrue(rev.get(i).z == f.get(i).z - 2, "reverse offset -2 in z at " + i);
		}
	}

	private static void pairedHeights() {
		// L-shaped route; a raised strip sits only under the forward line (z >= 7), the reverse line (z = 6)
		// runs on lower ground. Both lines must still share one profile.
		ColumnSource terrain = (x, z) -> {
			if (x >= 32 && x <= 44 && z >= 7 && z <= 10) {
				return new Column(69, Column.DRY);
			}
			return new Column(64, Column.DRY);
		};
		List<Point> corners = List.of(new Point(8, 8), new Point(48, 8), new Point(48, 24));
		LinePlan plan = LinePlan.compute(corners, terrain);
		assertTrue(plan != null, "L route plan");
		int lifted = 0;
		for (LinePlan.TrackBlock b : plan.forward) {
			if (b.x >= 32 && b.x <= 44) {
				assertTrue(b.y >= 69, "forward never cuts into the raised strip at x=" + b.x + " y=" + b.y);
				if (b.y >= 69 + HeightPlanner.CLEARANCE) {
					lifted++;
				}
			}
			assertTrue(b.y >= b.groundY, "forward never below ground at " + b.x + "," + b.z + " y=" + b.y);
		}
		assertTrue(lifted > 0, "forward climbs over the raised strip");
		for (LinePlan.TrackBlock r : plan.reverse) {
			int best = Integer.MAX_VALUE;
			int fy = Integer.MIN_VALUE;
			for (LinePlan.TrackBlock fb : plan.forward) {
				int d = Math.abs(fb.x - r.x) + Math.abs(fb.z - r.z);
				if (d < best) {
					best = d;
					fy = fb.y;
				}
			}
			assertTrue(best <= 4, "reverse block has a forward partner nearby at " + r.x + "," + r.z + " d=" + best);
			assertTrue(r.y == fy, "reverse matches its forward partner height at " + r.x + "," + r.z + " r=" + r.y
					+ " f=" + fy);
			assertTrue(r.y >= r.groundY, "reverse never below ground at " + r.x + "," + r.z + " y=" + r.y);
		}
		System.out.println("paired: " + plan.stats.summary() + " forward=" + plan.forward.size() + " reverse="
				+ plan.reverse.size());
	}

	private static void forbiddenDetour() {
		// A single forbidden cell sits right on the straight line; the route must go around it and never enter it.
		ColumnSource terrain = (x, z) -> new Column(64, Column.DRY);
		Set<Long> forbidden = Set.of(((long) 5 << 32) ^ 0L);
		AStarPlanner.Result route = AStarPlanner.plan(0, 0, 10, 0, terrain,
				(cx, cz) -> forbidden.contains(((long) cx << 32) ^ (cz & 0xFFFFFFFFL)));
		assertTrue(route != null, "route around a forbidden cell");
		int visits = 0;
		for (Point p : Geometry.blocks(route.corners())) {
			int cx = AStarPlanner.cell(p.x);
			int cz = AStarPlanner.cell(p.z);
			assertTrue(!(cx == 5 && cz == 0), "route avoids the forbidden cell at " + p);
			if (cx == 5) {
				visits++;
			}
		}
		assertTrue(visits > 0, "route passes next to the forbidden cell");
		// With the whole middle column forbidden there is no path inside the search bounds.
		AStarPlanner.Result blocked = AStarPlanner.plan(0, 0, 10, 0, terrain, (cx, cz) -> cx == 5);
		assertTrue(blocked == null, "a full forbidden column blocks the route");
		System.out.println("forbidden: detour corners=" + route.corners().size());
	}

	private static void rampRules() {
		// gentle slope: ground rises 1 block every 2 blocks over 20 blocks, then flat
		int n = 60;
		int[] g = new int[n];
		int[] w = new int[n];
		boolean[] c = new boolean[n];
		for (int i = 0; i < n; i++) {
			g[i] = 64 + Math.max(0, Math.min(10, (i - 15)));
			w[i] = Column.DRY;
		}
		int[] y = HeightPlanner.plan(g, w, c, g[0], g[n - 1], 5);
		assertTrue(y != null, "ramp plan");
		int ramps = 0;
		int run = 0;
		for (int i = 1; i < n; i++) {
			int d = y[i] - y[i - 1];
			assertTrue(Math.abs(d) <= 1, "step <=1");
			if (d != 0) {
				run++;
				ramps++;
				assertTrue(run <= HeightPlanner.MAX_RAMP, "ramp <=8");
			} else {
				run = 0;
			}
		}
		assertTrue(ramps > 0, "climbed the slope");
		assertTrue(y[0] == g[0] && y[n - 1] == g[n - 1], "ends on ground");
		System.out.println("ramps: track from y=" + y[0] + " to " + y[n - 1] + " ramps=" + ramps);
	}

	/** Head-to-tail chaining of lines, junction blocking, and splitting blocks back into corners. */
	private static void chainAndSplit() {
		List<Point> path = List.of(new Point(8, 8), new Point(40, 8), new Point(40, 24));
		List<Point> blocks = Geometry.blocks(path);
		assertTrue(Geometry.cornersFromBlocks(blocks).equals(path), "corners from blocks: "
				+ Geometry.cornersFromBlocks(blocks));
		int cut = 20;
		List<Point> front = Geometry.cornersFromBlocks(blocks.subList(0, cut + 1));
		List<Point> back = Geometry.cornersFromBlocks(blocks.subList(cut, blocks.size()));
		List<Point> backBlocks = Geometry.blocks(back);
		List<Point> rejoined = new ArrayList<>(Geometry.blocks(front));
		rejoined.addAll(backBlocks.subList(1, backBlocks.size()));
		assertTrue(rejoined.equals(blocks), "split halves rebuild the original path");
		RailStore.State st = new RailStore.State();
		RailStore.LineData a = new RailStore.LineData();
		a.code = "1 号线";
		a.corners = new ArrayList<>(List.of(new Point(8, 8), new Point(40, 8)));
		a.dimension = "minecraft:overworld";
		a.status = "PLANNED";
		RailStore.LineData b = new RailStore.LineData();
		b.code = "2 号线";
		b.corners = new ArrayList<>(List.of(new Point(40, 8), new Point(40, 40)));
		b.dimension = "minecraft:overworld";
		b.status = "PLANNED";
		st.lines.add(a);
		st.lines.add(b);
		assertTrue(RailActions.autoChain(st) == 1 && st.lines.size() == 1, "two touching lines chain into one");
		assertTrue(st.lines.getFirst().corners.getLast().equals(new Point(40, 40)), "merged route reaches the end");
		assertTrue("1 号线".equals(st.lines.getFirst().code), "merged line keeps the first code");
		RailStore.State st2 = new RailStore.State();
		RailStore.LineData c = new RailStore.LineData();
		c.code = "1 号线";
		c.corners = new ArrayList<>(List.of(new Point(8, 8), new Point(40, 8)));
		c.dimension = "minecraft:overworld";
		c.status = "PLANNED";
		RailStore.LineData d = new RailStore.LineData();
		d.code = "2 号线";
		d.corners = new ArrayList<>(List.of(new Point(40, 8), new Point(40, 40)));
		d.dimension = "minecraft:overworld";
		d.status = "PLANNED";
		st2.lines.add(c);
		st2.lines.add(d);
		st2.junctions.add(new RailStore.Junction("minecraft:overworld", 40, 8));
		assertTrue(RailActions.autoChain(st2) == 0 && st2.lines.size() == 2, "junction blocks auto chaining");
		assertTrue("3".equals(RailStore.nextCode(st2)), "next auto number is 3 (also across legacy codes)");
		RailStore.LineData plain = new RailStore.LineData();
		plain.code = "4";
		assertTrue("4".equals(plain.displayName()), "a line without a formal name shows only its auto number");
		RailStore.LineData named = new RailStore.LineData();
		named.code = "4";
		named.formalName = "4 号线";
		assertTrue("4 号线".equals(named.displayName()), "a formal name replaces the auto number");

		// Any end may join any end: tail-to-tail (line b drawn in reverse direction) still chains.
		RailStore.State st3 = new RailStore.State();
		st3.lines.add(line("1 号线", new Point(8, 8), new Point(40, 8)));
		st3.lines.add(line("2 号线", new Point(40, 40), new Point(40, 8)));
		assertTrue(RailActions.autoChain(st3) == 1 && st3.lines.size() == 1, "tail-to-tail lines chain");
		assertTrue(continuous(st3.lines.getFirst().corners), "tail-to-tail route is continuous: "
				+ st3.lines.getFirst().corners);
		assertTrue(st3.lines.getFirst().corners.get(0).equals(new Point(8, 8))
				&& st3.lines.getFirst().corners.get(2).equals(new Point(40, 40)), "tail-to-tail route spans both ends");

		// A line inserted between two others (bridging them) merges all three into one line.
		RailStore.State st4 = new RailStore.State();
		st4.lines.add(line("1 号线", new Point(8, 8), new Point(40, 8)));
		st4.lines.add(line("2 号线", new Point(40, 8), new Point(120, 8)));
		st4.lines.add(line("3 号线", new Point(200, 8), new Point(120, 8)));
		assertTrue(RailActions.autoChain(st4) == 2 && st4.lines.size() == 1, "bridge line merges three lines");
		List<Point> bridged = st4.lines.getFirst().corners;
		assertTrue(continuous(bridged) && bridged.size() == 4, "bridged route has 4 corners: " + bridged);
		assertTrue(endsAre(bridged, new Point(8, 8), new Point(200, 8)), "bridged route spans outer ends: " + bridged);

		// Two lines sharing both ends are not chained into a back-and-forth route.
		RailStore.State st5 = new RailStore.State();
		st5.lines.add(line("1 号线", new Point(8, 8), new Point(40, 8)));
		st5.lines.add(line("2 号线", new Point(40, 8), new Point(8, 8)));
		assertTrue(RailActions.autoChain(st5) == 0 && st5.lines.size() == 2, "both ends shared: no merge");
		// Out-and-back (U-turn) route: flagged as self-overlapping, and its offset stays axis-aligned.
		List<Point> uturn = List.of(new Point(8, 8), new Point(8, 40), new Point(8, 8));
		assertTrue(Geometry.selfOverlaps(uturn), "out-and-back route detected as self overlap");
		assertTrue(!Geometry.selfOverlaps(path), "normal route is not self overlapping");
		List<Point> uturnLeft = Geometry.offsetLeft(uturn, 2);
		assertTrue(uturnLeft.size() >= 2 && !Geometry.blocks(uturnLeft).isEmpty(),
				"offset of a U-turn stays orthogonal: " + uturnLeft);
		System.out.println("chain/split ok");
	}

	private static RailStore.LineData line(String code, Point from, Point to) {
		RailStore.LineData l = new RailStore.LineData();
		l.code = code;
		l.corners = new ArrayList<>(List.of(from, to));
		l.dimension = "minecraft:overworld";
		l.status = "PLANNED";
		return l;
	}

	private static boolean continuous(List<Point> corners) {
		for (int i = 1; i < corners.size(); i++) {
			if (corners.get(i - 1).equals(corners.get(i))) {
				return false;
			}
		}
		return true;
	}

	private static boolean endsAre(List<Point> corners, Point a, Point b) {
		Point first = corners.get(0);
		Point last = corners.get(corners.size() - 1);
		return (first.equals(a) && last.equals(b)) || (first.equals(b) && last.equals(a));
	}

	private static void assertTrue(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError(msg);
		}
	}

	/** A new line meeting an already-built line is raised above it instead of sharing its blocks. */
	private static void liftOverBuilt() {
		ColumnSource flat = (x, z) -> new Column(64, Column.DRY);
		List<Point> aCorners = List.of(new Point(16, 16), new Point(112, 16));
		LinePlan a = LinePlan.compute(aCorners, flat);
		assertTrue(a != null && !a.lifted, "base line is not lifted");
		java.util.Map<Long, Integer> tops = new java.util.HashMap<>();
		LinePlan.accumulateFootprint(a, tops);
		List<Point> bCorners = List.of(new Point(16, 16), new Point(16, 112));
		LinePlan b = LinePlan.compute(bCorners, flat, tops);
		assertTrue(b != null && b.lifted, "second line is lifted over the built one");
		int overlaps = 0;
		for (List<LinePlan.TrackBlock> line : List.of(b.forward, b.reverse)) {
			for (int i = 0; i < line.size(); i++) {
				LinePlan.TrackBlock cur = line.get(i);
				LinePlan.TrackBlock other = i > 0 ? line.get(i - 1) : line.get(1);
				int dx = Integer.signum(cur.x - other.x);
				int dz = Integer.signum(cur.z - other.z);
				if (i == 0) {
					LinePlan.TrackBlock next = line.get(1);
					dx = Integer.signum(next.x - cur.x);
					dz = Integer.signum(next.z - cur.z);
				}
				int lx = dz;
				int lz = -dx;
				for (int lat = -2; lat <= 2; lat++) {
					Integer top = tops.get(LinePlan.columnKey(cur.x + lx * lat, cur.z + lz * lat));
					if (top != null) {
						overlaps++;
						assertTrue(cur.y - 1 > top, "lifted deck clears built top at " + cur.x + "," + cur.z
								+ " y=" + cur.y + " top=" + top);
					}
				}
			}
		}
		assertTrue(overlaps > 0, "routes do overlap near the shared corner");
		for (int i = 1; i < b.forward.size(); i++) {
			assertTrue(Math.abs(b.forward.get(i).y - b.forward.get(i - 1).y) <= 1, "lifted rails stay connected at " + i);
		}
		// A line planned along the exact built route is lifted cleanly above it too.
		LinePlan stacked = LinePlan.compute(aCorners, flat, tops);
		assertTrue(stacked != null && stacked.lifted, "same-route plan lifted");
		for (LinePlan.TrackBlock tb : stacked.forward) {
			assertTrue(tb.y - 1 > 70, "same-route deck clears built bridge at " + tb.x + "," + tb.z + " y=" + tb.y);
		}
		// Without obstacles the same route stays at the plain height.
		LinePlan plain = LinePlan.compute(bCorners, flat);
		assertTrue(plain.forward.getFirst().y < b.forward.getFirst().y || b.forward.getFirst().y > plain.forward.getFirst().y,
				"lifted plan differs from the plain plan");
		System.out.println("lift: base start=" + a.forward.getFirst().y + " lifted start=" + b.forward.getFirst().y
				+ " max=" + b.forward.stream().mapToInt(t -> t.y).max().orElse(0) + " overlaps=" + overlaps);
	}

	/** A new line joining the end of a built line merges into it, stays level at the joint, and freezes old chunks. */
	private static void mergeKeepsBuilt() {
		ColumnSource flat = (x, z) -> new Column(64, Column.DRY);
		RailStore.State st = new RailStore.State();
		RailStore.LineData old = line("1", new Point(16, 16), new Point(112, 16));
		old.built = new ArrayList<>(List.of("0,0", "1,0"));
		old.frozen = new ArrayList<>();
		old.fresh = new ArrayList<>();
		old.frozenStyles = new ArrayList<>();
		RailStore.LineData fresh = line("2", new Point(112, 16), new Point(112, 112));
		st.lines.add(old);
		st.lines.add(fresh);
		java.util.Map<Long, Integer> withOld = RailActions.builtObstacles(st, fresh, "minecraft:overworld", flat);
		assertTrue(!withOld.isEmpty(), "built line is an obstacle for an unconnected line");
		java.util.Map<Long, Integer> joined = RailActions.builtObstacles(st, fresh, "minecraft:overworld", flat,
				List.of(old));
		assertTrue(joined.isEmpty(), "a line being joined is not an obstacle");
		List<Point> full = List.of(new Point(16, 16), new Point(112, 16), new Point(112, 112));
		LinePlan plan = LinePlan.compute(full, flat, joined);
		assertTrue(plan != null && !plan.lifted, "joined route is not lifted at the shared end");
		int jointY = plan.forward.get(96).y;
		RailStore.LineData before = old;
		assertTrue(RailActions.autoChain(st) == 1 && st.lines.size() == 1, "built line and new line merge into one");
		RailStore.LineData merged = st.lines.getFirst();
		assertTrue(merged == before && "1".equals(merged.code), "built line keeps its identity/code");
		assertTrue(merged.built.contains("0,0") && merged.built.contains("1,0"), "built chunks are kept");
		assertTrue(merged.frozen.contains("0,0") && merged.frozen.contains("1,0"), "old chunks are frozen");
		assertTrue(!merged.fresh.contains("0,0"), "old chunks are not fresh");
		assertTrue(!merged.fresh.isEmpty(), "newly joined part has fresh chunks to build");
		LinePlan mergedPlan = LinePlan.compute(merged.corners, flat,
				RailActions.builtObstacles(st, merged, "minecraft:overworld", flat));
		assertTrue(mergedPlan != null && !mergedPlan.lifted, "merged line plans level over its own built part");
		assertTrue(mergedPlan.forward.get(96).y == jointY, "joint height stays unchanged after merge");
		System.out.println("merge: frozen=" + merged.frozen.size() + " fresh=" + merged.fresh.size() + " jointY=" + jointY);
	}

	/** Connecting two end-to-end lines (the 接线 button) merges them, clears the junction and keeps built chunks frozen. */
	private static void connectAtJointTest() {
		ColumnSource flat = (x, z) -> new Column(64, Column.DRY);
		RailStore.State st = new RailStore.State();
		RailStore.LineData built = line("1", new Point(16, 16), new Point(112, 16));
		built.built = new ArrayList<>(List.of("0,0", "1,0"));
		built.frozen = new ArrayList<>();
		built.fresh = new ArrayList<>();
		built.frozenStyles = new ArrayList<>();
		RailStore.LineData other = line("2", new Point(112, 16), new Point(112, 112));
		st.lines.add(built);
		st.lines.add(other);
		st.junctions.add(new RailStore.Junction("minecraft:overworld", 112, 16));
		assertTrue(RailActions.autoChain(st) == 0 && st.lines.size() == 2, "junction keeps split lines apart");
		RailStore.LineData keeper = RailActions.connectAtJoint(st, built, other, new Point(112, 16),
				"minecraft:overworld", flat);
		assertTrue(keeper != null && keeper == built && st.lines.size() == 1, "connect merges into the older line");
		assertTrue(st.junctions.isEmpty(), "connect removes the junction mark at the joint");
		assertTrue(keeper.corners.size() == 3 && keeper.corners.get(0).equals(new Point(16, 16))
				&& keeper.corners.get(2).equals(new Point(112, 112)), "connected route spans both lines: "
						+ keeper.corners);
		assertTrue(keeper.frozen.contains("0,0") && keeper.frozen.contains("1,0"), "old chunks stay frozen");
		assertTrue(!keeper.fresh.contains("0,0") && !keeper.fresh.isEmpty(), "only the new part is fresh");
		LinePlan mergedPlan = LinePlan.compute(keeper.corners, flat,
				RailActions.builtObstacles(st, keeper, "minecraft:overworld", flat));
		assertTrue(mergedPlan != null && !mergedPlan.lifted, "connected route is not lifted at the joint");
		// Sharing both ends (loop / duplicate) is refused without touching the junction mark.
		RailStore.State loop = new RailStore.State();
		loop.lines.add(line("1", new Point(8, 8), new Point(40, 8)));
		loop.lines.add(line("2", new Point(40, 8), new Point(8, 8)));
		loop.junctions.add(new RailStore.Junction("minecraft:overworld", 40, 8));
		assertTrue(RailActions.connectAtJoint(loop, loop.lines.get(0), loop.lines.get(1), new Point(40, 8),
				"minecraft:overworld", flat) == null, "both ends shared: refused");
		assertTrue(loop.lines.size() == 2 && loop.junctions.size() == 1, "refused connect leaves lines and junction");
		System.out.println("connect: frozen=" + keeper.frozen.size() + " fresh=" + keeper.fresh.size());
	}

	/** Ends that are not on one block but in adjacent chunks: a bridge is planned between them and merged. */
	private static void connectGapTest() {
		ColumnSource flat = (x, z) -> new Column(64, Column.DRY);
		RailStore.State st = new RailStore.State();
		RailStore.LineData first = line("1", new Point(8, 8), new Point(112, 8));
		first.built = new ArrayList<>(List.of("0,0", "7,0"));
		first.frozen = new ArrayList<>();
		first.fresh = new ArrayList<>();
		first.frozenStyles = new ArrayList<>();
		RailStore.LineData second = line("2", new Point(136, 24), new Point(200, 24));
		second.built = new ArrayList<>(List.of("8,1"));
		second.frozen = new ArrayList<>();
		second.fresh = new ArrayList<>();
		second.frozenStyles = new ArrayList<>();
		st.lines.add(first);
		st.lines.add(second);
		st.junctions.add(new RailStore.Junction("minecraft:overworld", 112, 8));
		RailStore.LineData keeper = RailActions.connectGap(st, first, second, new Point(112, 8),
				new Point(136, 24), "minecraft:overworld", flat);
		assertTrue(keeper != null && keeper == first && st.lines.size() == 1,
				"gap connect merges into the older line");
		assertTrue(st.junctions.isEmpty(), "gap connect clears junctions at both ends");
		List<Point> blocks = Geometry.blocks(keeper.corners);
		assertTrue(endsAre(keeper.corners, new Point(8, 8), new Point(200, 24)),
				"joined route spans both lines: " + keeper.corners);
		assertTrue(keeper.frozen.contains("0,0") && keeper.frozen.contains("7,0") && keeper.frozen.contains("8,1"),
				"old chunks stay frozen: " + keeper.frozen);
		LinePlan plan = LinePlan.compute(keeper.corners, flat,
				RailActions.builtObstacles(st, keeper, "minecraft:overworld", flat));
		assertTrue(plan != null && !plan.lifted, "gap-connected route is planned and not lifted");
		boolean bridgeFresh = keeper.fresh.contains("7,0") || keeper.fresh.contains("7,1")
				|| keeper.fresh.contains("8,0") || keeper.fresh.contains("8,1");
		assertTrue(bridgeFresh, "bridge chunks are added to fresh: " + keeper.fresh);
		System.out.println("connect gap: frozen=" + keeper.frozen.size() + " fresh=" + keeper.fresh.size() + " blocks="
				+ blocks.size());
	}

	/**
	 * Two lines whose tails overlap for a stretch (one end overshoots past the other's): connecting them
	 * trims the retraced overlap instead of refusing as a folding route.
	 */
	private static void connectOverlapTest() {
		ColumnSource flat = (x, z) -> new Column(64, Column.DRY);
		RailStore.State st = new RailStore.State();
		RailStore.LineData first = line("1", new Point(0, -40), new Point(20, -40));
		first.corners.add(new Point(20, -80));
		first.built = new ArrayList<>(List.of("0,-3"));
		first.frozen = new ArrayList<>();
		first.fresh = new ArrayList<>();
		first.frozenStyles = new ArrayList<>();
		RailStore.LineData second = line("2", new Point(80, -96), new Point(20, -96));
		second.corners.add(new Point(20, -64));
		second.built = new ArrayList<>(List.of("1,-5"));
		second.frozen = new ArrayList<>();
		second.fresh = new ArrayList<>();
		second.frozenStyles = new ArrayList<>();
		st.lines.add(first);
		st.lines.add(second);
		RailStore.LineData keeper = RailActions.connectGap(st, first, second, new Point(20, -80), new Point(20, -64),
				"minecraft:overworld", flat);
		assertTrue(keeper != null && st.lines.size() == 1, "overlapping tails connect into one line");
		assertTrue(!Geometry.selfOverlaps(keeper.corners), "trimmed route does not retrace: " + keeper.corners);
		assertTrue(endsAre(keeper.corners, new Point(0, -40), new Point(80, -96)),
				"joined route spans both lines: " + keeper.corners);
		List<Point> blocks = Geometry.blocks(keeper.corners);
		assertTrue(new java.util.HashSet<>(blocks).size() == blocks.size(), "every block is walked once");
		LinePlan plan = LinePlan.compute(keeper.corners, flat,
				RailActions.builtObstacles(st, keeper, "minecraft:overworld", flat));
		assertTrue(plan != null && !plan.lifted, "trimmed route is planned and not lifted");
		System.out.println("connect overlap: corners=" + keeper.corners + " blocks=" + blocks.size());
	}

	/** Forbidden / soft-avoid marks are global: old per-line lists fold into State and every helper reads them. */
	private static void globalMarksTest() {
		RailStore.State st = new RailStore.State();
		RailStore.LineData a = line("1", new Point(0, 0), new Point(16, 0));
		a.forbidden = new ArrayList<>(List.of("2,2", "3,3"));
		a.soft = new ArrayList<>(List.of("4,4", "2,2")); // "2,2" is hard too: hard wins
		RailStore.Marks old = new RailStore.Marks();
		old.forbidden = new ArrayList<>(List.of("9,9"));
		old.soft = new ArrayList<>();
		a.marksHistory.add(old);
		RailStore.LineData b = line("2", new Point(64, 0), new Point(80, 0));
		b.forbidden = new ArrayList<>(List.of("3,3", "5,5"));
		b.soft = new ArrayList<>(List.of("6,6"));
		st.lines.add(a);
		st.lines.add(b);
		RailStore.mergeLegacyMarks(st);
		assertTrue(st.forbidden.size() == 3 && st.forbidden.containsAll(List.of("2,2", "3,3", "5,5")),
				"global forbidden is the deduped union: " + st.forbidden);
		assertTrue(st.soft.size() == 2 && st.soft.containsAll(List.of("4,4", "6,6")),
				"global soft drops cells that are hard forbidden: " + st.soft);
		assertTrue(a.forbidden.isEmpty() && a.soft.isEmpty() && b.forbidden.isEmpty() && b.soft.isEmpty(),
				"legacy per-line lists are emptied");
		assertTrue(RailActions.forbiddenCells(st).contains(RailStore.cellKey(5, 5)), "forbiddenCells reads State");
		assertTrue(RailActions.softCells(st).contains(RailStore.cellKey(6, 6)), "softCells reads State");
		assertTrue(old.forbidden.equals(st.forbidden) && old.soft.equals(st.soft),
				"old mark-undo snapshots are refreshed to the merged global marks");
		RailStore.mergeLegacyMarks(st);
		assertTrue(st.forbidden.size() == 3 && st.soft.size() == 2, "mergeLegacyMarks is idempotent");
		System.out.println("global marks: forbidden=" + st.forbidden + " soft=" + st.soft);
	}
}
