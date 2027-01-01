package net.twinrail.plan;

import java.util.ArrayList;
import java.util.List;

/** Turns corner polylines into block lists and makes parallel offsets. */
public final class Geometry {
	private Geometry() {
	}

	/** Expands an orthogonal polyline into blocks, each consecutive pair one block apart, no duplicates. */
	public static List<Point> blocks(List<Point> corners) {
		List<Point> out = new ArrayList<>();
		if (corners.isEmpty()) {
			return out;
		}
		add(out, corners.getFirst());
		for (int i = 1; i < corners.size(); i++) {
			Point a = corners.get(i - 1);
			Point b = corners.get(i);
			int dx = Integer.signum(b.x - a.x);
			int dz = Integer.signum(b.z - a.z);
			if (dx != 0 && dz != 0) {
				throw new IllegalArgumentException("diagonal segment between " + a + " and " + b);
			}
			int x = a.x;
			int z = a.z;
			while (x != b.x || z != b.z) {
				x += dx;
				z += dz;
				add(out, new Point(x, z));
			}
		}
		return out;
	}

	/** True when the route visits a block twice: a 180-degree fold retracing itself, or a path crossing itself. */
	public static boolean selfOverlaps(List<Point> corners) {
		List<Point> path = blocks(corners);
		java.util.Set<Long> seen = new java.util.HashSet<>();
		for (Point p : path) {
			long key = ((long) p.x << 32) ^ (p.z & 0xFFFFFFFFL);
			if (!seen.add(key)) {
				return true;
			}
		}
		return false;
	}

	/** Turns a block-by-block path into corner points (straight runs collapse to their ends). */
	public static List<Point> cornersFromBlocks(List<Point> blocks) {
		List<Point> out = new ArrayList<>();
		if (blocks.isEmpty()) {
			return out;
		}
		out.add(blocks.getFirst());
		for (int i = 1; i + 1 < blocks.size(); i++) {
			Point a = blocks.get(i - 1);
			Point b = blocks.get(i);
			Point c = blocks.get(i + 1);
			int dx1 = Integer.signum(b.x - a.x);
			int dz1 = Integer.signum(b.z - a.z);
			int dx2 = Integer.signum(c.x - b.x);
			int dz2 = Integer.signum(c.z - b.z);
			if (dx1 != dx2 || dz1 != dz2) {
				out.add(b);
			}
		}
		if (blocks.size() > 1) {
			out.add(blocks.getLast());
		}
		return out;
	}

	private static void add(List<Point> out, Point p) {
		if (out.isEmpty() || !out.getLast().equals(p)) {
			out.add(p);
		}
	}

	/**
	 * Offsets an orthogonal corner polyline to its left by {@code offset} blocks. Offset segment lines are
	 * extended/trimmed to their intersections, so turns stay block-grid aligned.
	 */
	public static List<Point> offsetLeft(List<Point> corners, int offset) {
		List<Point> simplified = new ArrayList<>();
		for (Point p : corners) {
			if (simplified.isEmpty() || !simplified.getLast().equals(p)) {
				simplified.add(p);
			}
		}
		if (simplified.size() < 2) {
			return List.of();
		}
		List<GridDir> dirs = new ArrayList<>();
		for (int i = 1; i < simplified.size(); i++) {
			Point a = simplified.get(i - 1);
			Point b = simplified.get(i);
			dirs.add(GridDir.between(Integer.signum(b.x - a.x), Integer.signum(b.z - a.z)));
		}
		List<Point> out = new ArrayList<>();
		Point start = simplified.getFirst();
		GridDir first = dirs.getFirst().left();
		out.add(new Point(start.x + first.dx * offset, start.z + first.dz * offset));
		for (int i = 1; i < simplified.size() - 1; i++) {
			Point p = simplified.get(i);
			GridDir d1 = dirs.get(i - 1);
			GridDir d2 = dirs.get(i);
			GridDir n1 = d1.left();
			GridDir n2 = d2.left();
			if (d1 == d2) {
				continue;
			}
			if (d1.dx == -d2.dx && d1.dz == -d2.dz) {
				// 180-degree turn: both offset segments sit on opposite sides of the same line; bridge straight
				// across so the offset polyline stays axis-aligned instead of jumping diagonally.
				Point before = new Point(p.x + n1.dx * offset, p.z + n1.dz * offset);
				Point after = new Point(p.x + n2.dx * offset, p.z + n2.dz * offset);
				if (!out.getLast().equals(before)) {
					out.add(before);
				}
				if (!out.getLast().equals(after)) {
					out.add(after);
				}
				continue;
			}
			// Line A + t*d1 and line B + u*d2; with perpendicular cardinal directions, t = (B-A).d1.
			int ax = p.x + n1.dx * offset;
			int az = p.z + n1.dz * offset;
			int bx = p.x + n2.dx * offset;
			int bz = p.z + n2.dz * offset;
			int t = (bx - ax) * d1.dx + (bz - az) * d1.dz;
			Point c = new Point(ax + d1.dx * t, az + d1.dz * t);
			if (!out.getLast().equals(c)) {
				out.add(c);
			}
		}
		Point end = simplified.getLast();
		GridDir last = dirs.getLast().left();
		Point endOff = new Point(end.x + last.dx * offset, end.z + last.dz * offset);
		if (!out.getLast().equals(endOff)) {
			out.add(endOff);
		}
		return out;
	}
}
