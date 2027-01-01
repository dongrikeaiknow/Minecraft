package net.twinrail.plan;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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

	private LinePlan(List<Point> corners, List<Point> forwardCorners, List<Point> reverseCorners,
			List<TrackBlock> forward, List<TrackBlock> reverse, Stats stats) {
		this.corners = corners;
		this.forwardCorners = forwardCorners;
		this.reverseCorners = reverseCorners;
		this.forward = forward;
		this.reverse = reverse;
		this.stats = stats;
	}

	public static LinePlan compute(List<Point> corners, ColumnSource terrain) {
		if (corners == null || corners.size() < 2) {
			return null;
		}
		List<Point> reverseCorners = Geometry.offsetLeft(corners, TRACK_GAP);
		if (reverseCorners.size() < 2) {
			return null;
		}
		List<TrackBlock> forward = trackBlocks(corners, terrain);
		if (forward == null) {
			return null;
		}
		List<TrackBlock> reverse = trackBlocks(reverseCorners, terrain);
		if (reverse == null) {
			return null;
		}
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
		return new LinePlan(corners, corners, reverseCorners, forward, reverse, stats);
	}

	private static List<TrackBlock> trackBlocks(List<Point> corners, ColumnSource terrain) {
		List<Point> blocks = Geometry.blocks(corners);
		if (blocks.size() < 2) {
			return null;
		}
		int n = blocks.size();
		int[] ground = new int[n];
		int[] water = new int[n];
		for (int i = 0; i < n; i++) {
			Point p = blocks.get(i);
			Column c = terrain.column(p.x, p.z);
			ground[i] = c.ground();
			water[i] = c.water();
		}
		boolean[] turn = new boolean[n];
		for (int i = 1; i < n - 1; i++) {
			Point a = blocks.get(i - 1);
			Point b = blocks.get(i);
			Point c = blocks.get(i + 1);
			int dx1 = Integer.signum(b.x - a.x);
			int dz1 = Integer.signum(b.z - a.z);
			int dx2 = Integer.signum(c.x - b.x);
			int dz2 = Integer.signum(c.z - b.z);
			if (dx1 != dx2 || dz1 != dz2) {
				turn[i] = true;
			}
		}
		boolean[] corner = new boolean[n];
		for (int i = 0; i < n; i++) {
			boolean near = false;
			for (int d = -HeightPlanner.CORNER_CLEARANCE; d <= HeightPlanner.CORNER_CLEARANCE; d++) {
				int j = i + d;
				if (j >= 0 && j < n && turn[j]) {
					near = true;
					break;
				}
			}
			corner[i] = near;
		}
		Column first = new Column(ground[0], water[0]);
		Column last = new Column(ground[n - 1], water[n - 1]);
		// Both ends sit at the preferred clearance too: the line starts and ends on the viaduct, never on the ground.
		int startY = (first.hasWater() ? first.water() : first.ground()) + HeightPlanner.CLEARANCE;
		int endY = (last.hasWater() ? last.water() : last.ground()) + HeightPlanner.CLEARANCE;
		int[] y = HeightPlanner.plan(ground, water, corner, startY, endY, Section.MAX_TRENCH);
		if (y == null) {
			return null;
		}
		List<TrackBlock> out = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			Section section = Section.of(y[i], ground[i], water[i], Section.MAX_TRENCH);
			Point p = blocks.get(i);
			out.add(new TrackBlock(p.x, p.z, y[i], ground[i], water[i], section, turn[i], corner[i]));
		}
		return out;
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

	public static long key(int x, int y, int z) {
		return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
	}
}
