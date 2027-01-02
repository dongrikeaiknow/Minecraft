package net.twinrail.plan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A complete plan: forward line on the centerline and reverse line offset 2 blocks to its left. */
public final class LinePlan {
	public static final int TRACK_GAP = 2;

	public enum Kind {
		FLAT, FILL, BRIDGE, TRENCH, TUNNEL
	}

	public static final class TrackBlock {
		public final int x;
		public final int z;
		public final int y;
		public final int groundY;
		public final int waterY;
		public final Section section;
		/** True where this block is the turning block of the line. */
		public final boolean corner;
		/** True where the path turns within one block of this block. */
		public final boolean nearCorner;

		TrackBlock(int x, int z, int y, int groundY, int waterY, Section section, boolean corner,
				boolean nearCorner) {
			this.x = x;
			this.z = z;
			this.y = y;
			this.groundY = groundY;
			this.waterY = waterY;
			this.section = section;
			this.corner = corner;
			this.nearCorner = nearCorner;
		}
	}

	public static final class Stats {
		public int length;
		public int curves;
		public int flat;
		public int fill;
		public int bridge;
		public int trench;
		public int tunnel;

		public String summary() {
			return "双线共 " + (length * 2) + " 格（单线 " + length + " 格），弯道 " + curves
					+ "，平地 " + flat + "，填方 " + fill + "，桥 " + bridge + "，路堑 " + trench + "，隧道 " + tunnel;
		}
	}

	public final List<Point> corners;
	public final List<Point> forwardCorners;
	public final List<Point> reverseCorners;
	public final List<TrackBlock> forward;
	public final List<TrackBlock> reverse;
	public final Stats stats;
	/** True when part of the line was raised to pass above already-built lines. */
	public final boolean lifted;

	private LinePlan(List<Point> corners, List<Point> forwardCorners, List<Point> reverseCorners,
			List<TrackBlock> forward, List<TrackBlock> reverse, Stats stats, boolean lifted) {
		this.corners = corners;
		this.forwardCorners = forwardCorners;
		this.reverseCorners = reverseCorners;
		this.forward = forward;
		this.reverse = reverse;
		this.stats = stats;
		this.lifted = lifted;
	}

	public static LinePlan compute(List<Point> corners, ColumnSource terrain) {
		return compute(corners, terrain, Map.of());
	}

	/**
	 * Plans the line; {@code obstacleTops} maps a column (see {@link #columnKey}) to the highest block of another
	 * already-built line there. Blocks are never touched: where the new line meets a built line it is raised above
	 * it, with steep 1:1 ramps when the room to climb gradually is not there.
	 */
	public static LinePlan compute(List<Point> corners, ColumnSource terrain, Map<Long, Integer> obstacleTops) {
		if (corners == null || corners.size() < 2) {
			return null;
		}
		List<Point> reverseCorners = Geometry.offsetLeft(corners, TRACK_GAP);
		if (reverseCorners.size() < 2) {
			return null;
		}
		List<Point> fBlocks = Geometry.blocks(corners);
		List<Point> rBlocks = Geometry.blocks(reverseCorners);
		if (fBlocks.size() < 2 || rBlocks.size() < 2) {
			return null;
		}
		Cols f = columns(fBlocks, terrain);
		Cols r = columns(rBlocks, terrain);
		int n = fBlocks.size();

		// Pair the reverse line with the forward line by proximity. Offsetting shifts blocks around corners,
		// so indices do not line up everywhere, but within PAIR blocks every block finds its partner.
		Map<Long, Integer> rAt = new HashMap<>();
		for (int i = 0; i < rBlocks.size(); i++) {
			Point p = rBlocks.get(i);
			rAt.put(gridKey(p.x, p.z), i);
		}
		Map<Long, Integer> fAt = new HashMap<>();
		for (int j = 0; j < n; j++) {
			Point p = fBlocks.get(j);
			fAt.put(gridKey(p.x, p.z), j);
		}
		int[] pg = f.ground.clone();
		int[] pw = f.water.clone();
		boolean[] pc = f.corner.clone();
		for (int j = 0; j < n; j++) {
			Point p = fBlocks.get(j);
			for (int dx = -PAIR; dx <= PAIR; dx++) {
				for (int dz = -PAIR; dz <= PAIR; dz++) {
					Integer i = rAt.get(gridKey(p.x + dx, p.z + dz));
					if (i == null) {
						continue;
					}
					pg[j] = Math.max(pg[j], r.ground[i]);
					pw[j] = Math.max(pw[j], r.water[i]);
					if (r.corner[i]) {
						pc[j] = true;
					}
				}
			}
		}

		// One shared height profile for both lines so the two tracks always stay level with each other.
		int startY = (pw[0] != Column.DRY ? pw[0] : pg[0]) + HeightPlanner.CLEARANCE;
		int last = n - 1;
		int endY = (pw[last] != Column.DRY ? pw[last] : pg[last]) + HeightPlanner.CLEARANCE;
		int[] yF = HeightPlanner.plan(pg, pw, pc, startY, endY, Section.MAX_TRENCH);
		if (yF == null) {
			return null;
		}
		int[] yR = new int[rBlocks.size()];
		int[] pairR = new int[rBlocks.size()];
		for (int i = 0; i < yR.length; i++) {
			Point p = rBlocks.get(i);
			int best = -1;
			int bestDist = Integer.MAX_VALUE;
			for (int dx = -PAIR; dx <= PAIR; dx++) {
				for (int dz = -PAIR; dz <= PAIR; dz++) {
					Integer j = fAt.get(gridKey(p.x + dx, p.z + dz));
					if (j == null) {
						continue;
					}
					int d = Math.abs(dx) + Math.abs(dz);
					if (d < bestDist) {
						bestDist = d;
						best = j;
					}
				}
			}
			if (best < 0) {
				return null;
			}
			pairR[i] = best;
			yR[i] = yF[best];
		}
		boolean lifted = false;
		if (obstacleTops != null && !obstacleTops.isEmpty()) {
			// Raise the shared profile over built lines. The smallest 1-Lipschitz profile above the requirements
			// (max of req[j] - |i-j|) keeps both rails connected; iterations handle the wider bridge deck.
			int lowReq = Integer.MIN_VALUE / 4;
			for (int pass = 0; pass < 4; pass++) {
				int[] lift = new int[n];
				java.util.Arrays.fill(lift, lowReq);
				for (int j = 0; j < n; j++) {
					int[] left = leftOf(fBlocks, j);
					Section sec = Section.of(yF[j], f.ground[j], f.water[j], Section.MAX_TRENCH);
					int range = sec == Section.BRIDGE || sec == Section.TUNNEL ? 2 : 1;
					Point p = fBlocks.get(j);
					for (int lat = -range; lat <= range; lat++) {
						Integer top = obstacleTops.get(gridKey(p.x + left[0] * lat, p.z + left[1] * lat));
						if (top != null) {
							lift[j] = Math.max(lift[j], top + 2);
						}
					}
				}
				for (int i = 0; i < rBlocks.size(); i++) {
					int[] left = leftOf(rBlocks, i);
					Section sec = Section.of(yR[i], r.ground[i], r.water[i], Section.MAX_TRENCH);
					int range = sec == Section.BRIDGE || sec == Section.TUNNEL ? 2 : 1;
					Point p = rBlocks.get(i);
					int need = lowReq;
					for (int lat = -range; lat <= range; lat++) {
						Integer top = obstacleTops.get(gridKey(p.x + left[0] * lat, p.z + left[1] * lat));
						if (top != null) {
							need = Math.max(need, top + 2);
						}
					}
					lift[pairR[i]] = Math.max(lift[pairR[i]], need);
				}
				for (int j = 1; j < n; j++) {
					lift[j] = Math.max(lift[j], lift[j - 1] - 1);
				}
				for (int j = n - 2; j >= 0; j--) {
					lift[j] = Math.max(lift[j], lift[j + 1] - 1);
				}
				boolean changed = false;
				for (int j = 0; j < n; j++) {
					if (lift[j] > yF[j]) {
						yF[j] = lift[j];
						changed = true;
						lifted = true;
					}
				}
				for (int i = 0; i < yR.length; i++) {
					int ny = yF[pairR[i]];
					if (ny != yR[i]) {
						yR[i] = ny;
						changed = true;
					}
				}
				if (!changed) {
					break;
				}
			}
		}
		List<TrackBlock> forward = trackBlocks(fBlocks, f, yF);
		List<TrackBlock> reverse = trackBlocks(rBlocks, r, yR);

		Stats stats = new Stats();
		stats.length = forward.size();
		for (TrackBlock b : forward) {
			if (b.corner) {
				stats.curves++;
			}
			switch (b.section) {
				case FLAT -> stats.flat++;
				case FILL -> stats.fill++;
				case BRIDGE -> stats.bridge++;
				case TRENCH -> stats.trench++;
				case TUNNEL -> stats.tunnel++;
			}
		}
		return new LinePlan(corners, corners, reverseCorners, forward, reverse, stats, lifted);
	}

	/** How far around a block the other line is searched for terrain and height pairing. */
	private static final int PAIR = 4;

	private static final class Cols {
		int[] ground;
		int[] water;
		boolean[] turn;
		boolean[] corner;
	}

	private static Cols columns(List<Point> blocks, ColumnSource terrain) {
		int n = blocks.size();
		Cols c = new Cols();
		c.ground = new int[n];
		c.water = new int[n];
		for (int i = 0; i < n; i++) {
			Point p = blocks.get(i);
			Column col = terrain.column(p.x, p.z);
			c.ground[i] = col.ground();
			c.water[i] = col.water();
		}
		c.turn = new boolean[n];
		for (int i = 1; i < n - 1; i++) {
			Point a = blocks.get(i - 1);
			Point b = blocks.get(i);
			Point d = blocks.get(i + 1);
			int dx1 = Integer.signum(b.x - a.x);
			int dz1 = Integer.signum(b.z - a.z);
			int dx2 = Integer.signum(d.x - b.x);
			int dz2 = Integer.signum(d.z - b.z);
			if (dx1 != dx2 || dz1 != dz2) {
				c.turn[i] = true;
			}
		}
		c.corner = new boolean[n];
		for (int i = 0; i < n; i++) {
			boolean near = false;
			for (int d = -HeightPlanner.CORNER_CLEARANCE; d <= HeightPlanner.CORNER_CLEARANCE; d++) {
				int j = i + d;
				if (j >= 0 && j < n && c.turn[j]) {
					near = true;
					break;
				}
			}
			c.corner[i] = near;
		}
		return c;
	}

	private static List<TrackBlock> trackBlocks(List<Point> blocks, Cols c, int[] y) {
		List<TrackBlock> out = new ArrayList<>(blocks.size());
		for (int i = 0; i < blocks.size(); i++) {
			Point p = blocks.get(i);
			Section section = Section.of(y[i], c.ground[i], c.water[i], Section.MAX_TRENCH);
			out.add(new TrackBlock(p.x, p.z, y[i], c.ground[i], c.water[i], section, c.turn[i], c.corner[i]));
		}
		return out;
	}

	private static long gridKey(int x, int z) {
		return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
	}

	/** Column key shared by obstacle maps: (x, z) packed into one long. */
	public static long columnKey(int x, int z) {
		return gridKey(x, z);
	}

	/** Left vector (dx, dz) of the track at block i, matching the Builder's lateral offsets. */
	private static int[] leftOf(List<Point> blocks, int i) {
		Point cur = blocks.get(i);
		int dx;
		int dz;
		if (i > 0) {
			Point prev = blocks.get(i - 1);
			dx = Integer.signum(cur.x - prev.x);
			dz = Integer.signum(cur.z - prev.z);
		} else {
			Point next = blocks.get(1);
			dx = Integer.signum(next.x - cur.x);
			dz = Integer.signum(next.z - cur.z);
		}
		return new int[] { dz, -dx };
	}

	private static int[] leftOfTrack(List<TrackBlock> track, int i) {
		TrackBlock cur = track.get(i);
		int dx;
		int dz;
		if (i > 0) {
			TrackBlock prev = track.get(i - 1);
			dx = Integer.signum(cur.x - prev.x);
			dz = Integer.signum(cur.z - prev.z);
		} else {
			TrackBlock next = track.get(1);
			dx = Integer.signum(next.x - cur.x);
			dz = Integer.signum(next.z - cur.z);
		}
		return new int[] { dz, -dx };
	}

	/**
	 * Records the structure footprint of a built plan into {@code tops}: per column, the highest block this plan
	 * occupies (bridge decks are 5 wide, ground sections 3 wide).
	 */
	public static void accumulateFootprint(LinePlan plan, Map<Long, Integer> tops) {
		addFootprint(tops, plan.forward);
		addFootprint(tops, plan.reverse);
	}

	private static void addFootprint(Map<Long, Integer> tops, List<TrackBlock> track) {
		for (int i = 0; i < track.size(); i++) {
			TrackBlock b = track.get(i);
			int[] left = leftOfTrack(track, i);
			int range = b.section == Section.BRIDGE || b.section == Section.TUNNEL ? 2 : 1;
			int top = b.section == Section.BRIDGE ? b.y + 1 : (b.section == Section.TUNNEL ? b.y + 2 : b.y);
			for (int lat = -range; lat <= range; lat++) {
				long key = gridKey(b.x + left[0] * lat, b.z + left[1] * lat);
				Integer old = tops.get(key);
				if (old == null || old < top) {
					tops.put(key, top);
				}
			}
		}
	}

	/** Rough material estimate for the whole double line, for the plan message and the map screen. */
	public String materials() {
		int powered = Math.max(0, stats.length - stats.curves) * 2;
		int plain = stats.curves * 2;
		int torches = Math.max(0, stats.length - stats.curves + stats.bridge / 8 + stats.tunnel / 8) * 2;
		int fences = stats.bridge * 2;
		int lanterns = stats.bridge / 5;
		int bricks = stats.bridge * 8 + stats.tunnel * 9 + stats.trench * 8 + (stats.flat + stats.fill) * 3;
		return "材料估算：动力轨 " + powered + "，普通轨 " + plain + "，红石火把 " + torches + "，云杉栅栏 " + fences
				+ "，铜灯笼 " + lanterns + "，石砖约 " + bricks;
	}

	/** Set of all rail block keys on both tracks. */
	public Set<Long> railKeys() {
		Set<Long> keys = new HashSet<>();
		for (TrackBlock b : forward) {
			keys.add(key(b.x, b.y, b.z));
		}
		for (TrackBlock b : reverse) {
			keys.add(key(b.x, b.y, b.z));
		}
		return keys;
	}

	/**
	 * Blocks of straight, level, ground-level runs on the forward line where a player can later hook up a
	 * junction: section FLAT, no corner nearby and the same track height throughout, at least {@code minRun}
	 * blocks long. Returns the flattened block positions in order.
	 */
	public List<Point> switchRunBlocks(int minRun) {
		List<Point> out = new ArrayList<>();
		int runStart = -1;
		int runY = 0;
		for (int i = 0; i <= forward.size(); i++) {
			boolean ok = false;
			if (i < forward.size()) {
				TrackBlock b = forward.get(i);
				ok = b.section == Section.FLAT && !b.corner && !b.nearCorner
						&& (runStart < 0 || b.y == runY);
			}
			if (ok) {
				if (runStart < 0) {
					runStart = i;
					runY = forward.get(i).y;
				}
			} else if (runStart >= 0) {
				if (i - runStart >= minRun) {
					for (int k = runStart; k < i; k++) {
						TrackBlock b = forward.get(k);
						out.add(new Point(b.x, b.z));
					}
				}
				runStart = -1;
			}
		}
		return out;
	}

	public static long key(int x, int y, int z) {
		return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
	}
}
