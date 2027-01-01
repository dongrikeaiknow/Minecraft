package net.twinrail.plan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.PriorityQueue;

/** A* on a 16-block grid: state = (cell, entering direction). */
public final class AStarPlanner {
	public static final int CELL = 16;
	public static final int TURN_PENALTY = 300;
	public static final int MARGIN_CELLS = 12;
	public static final int MAX_STATES = 500_000;

	public record Result(List<Point> corners, int explored) {
	}

	private record State(int cx, int cz, int dir) {
	}

	private static final class Node implements Comparable<Node> {
		final int cx;
		final int cz;
		final int dir;
		final int g;
		final int f;
		final Node parent;
		final int ground;

		Node(int cx, int cz, int dir, int g, int f, Node parent, int ground) {
			this.cx = cx;
			this.cz = cz;
			this.dir = dir;
			this.g = g;
			this.f = f;
			this.parent = parent;
			this.ground = ground;
		}

		@Override
		public int compareTo(Node other) {
			int c = Integer.compare(f, other.f);
			if (c != 0) {
				return c;
			}
			return Integer.compare(g, other.g);
		}
	}

	private AStarPlanner() {
	}

	/** Returns cell-center corners from the start cell to the end cell, or null if no route fits the bounds. */
	public static Result plan(int startCellX, int startCellZ, int endCellX, int endCellZ, ColumnSource terrain) {
		return plan(startCellX, startCellZ, endCellX, endCellZ, terrain, (cx, cz) -> false);
	}

	/** Same as {@link #plan(int, int, int, int, ColumnSource)} but never enters a forbidden cell. */
	public static Result plan(int startCellX, int startCellZ, int endCellX, int endCellZ, ColumnSource terrain,
			java.util.function.BiPredicate<Integer, Integer> forbidden) {
		if (startCellX == endCellX && startCellZ == endCellZ) {
			return null;
		}
		int minCx = Math.min(startCellX, endCellX) - MARGIN_CELLS;
		int maxCx = Math.max(startCellX, endCellX) + MARGIN_CELLS;
		int minCz = Math.min(startCellZ, endCellZ) - MARGIN_CELLS;
		int maxCz = Math.max(startCellZ, endCellZ) + MARGIN_CELLS;
		HashMap<State, Integer> best = new HashMap<>();
		PriorityQueue<Node> open = new PriorityQueue<>();
		Column startCol = terrain.column(startCellX * CELL + 8, startCellZ * CELL + 8);
		for (GridDir d : GridDir.values()) {
			State s = new State(startCellX, startCellZ, d.ordinal());
			best.put(s, 0);
			open.add(new Node(startCellX, startCellZ, d.ordinal(), 0,
					heuristic(startCellX, startCellZ, endCellX, endCellZ), null, startCol.ground()));
		}
		Node goal = null;
		int explored = 0;
		while (!open.isEmpty()) {
			Node cur = open.poll();
			State key = new State(cur.cx, cur.cz, cur.dir);
			Integer known = best.get(key);
			if (known == null || known < cur.g) {
				continue;
			}
			explored++;
			if (explored > MAX_STATES) {
				return null;
			}
			if (cur.cx == endCellX && cur.cz == endCellZ) {
				goal = cur;
				break;
			}
			GridDir curDir = GridDir.values()[cur.dir];
			for (GridDir nd : GridDir.values()) {
				if (nd == curDir.opposite()) {
					continue;
				}
				int nx = cur.cx + nd.dx;
				int nz = cur.cz + nd.dz;
				if (nx < minCx || nx > maxCx || nz < minCz || nz > maxCz) {
					continue;
				}
				if (forbidden.test(nx, nz)) {
					continue;
				}
				Column col = terrain.column(nx * CELL + 8, nz * CELL + 8);
				int step = CELL + terrainPenalty(col, cur.ground);
				if (nd != curDir) {
					step += TURN_PENALTY;
				}
				int ng = cur.g + step;
				State ns = new State(nx, nz, nd.ordinal());
				Integer old = best.get(ns);
				if (old != null && old <= ng) {
					continue;
				}
				best.put(ns, ng);
				int h = heuristic(nx, nz, endCellX, endCellZ);
				open.add(new Node(nx, nz, nd.ordinal(), ng, ng + h, cur, col.ground()));
			}
		}
		if (goal == null) {
			return null;
		}
		List<Point> cells = new ArrayList<>();
		for (Node n = goal; n != null; n = n.parent) {
			cells.add(new Point(n.cx, n.cz));
		}
		Collections.reverse(cells);
		List<Point> centers = new ArrayList<>();
		for (Point c : cells) {
			centers.add(new Point(c.x * CELL + 8, c.z * CELL + 8));
		}
		List<Point> corners = new ArrayList<>();
		corners.add(centers.getFirst());
		for (int i = 1; i < centers.size() - 1; i++) {
			Point a = centers.get(i - 1);
			Point b = centers.get(i);
			Point c = centers.get(i + 1);
			int dx1 = Integer.signum(b.x - a.x);
			int dz1 = Integer.signum(b.z - a.z);
			int dx2 = Integer.signum(c.x - b.x);
			int dz2 = Integer.signum(c.z - b.z);
			if (dx1 != dx2 || dz1 != dz2) {
				corners.add(b);
			}
		}
		corners.add(centers.getLast());
		return new Result(corners, explored);
	}

	private static int heuristic(int cx, int cz, int ex, int ez) {
		return (Math.abs(cx - ex) + Math.abs(cz - ez)) * CELL;
	}

	private static int terrainPenalty(Column next, int prevGround) {
		int penalty = 0;
		if (next.hasWater()) {
			penalty += 220;
		}
		penalty += Math.abs(next.ground() - prevGround) * 4;
		return penalty;
	}

	/** Cell containing a block coordinate. */
	public static int cell(int coord) {
		return Math.floorDiv(coord, CELL);
	}

	public static int center(int cell) {
		return cell * CELL + 8;
	}
}
