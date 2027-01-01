package net.twinrail.plan;

import java.util.Arrays;

/**
 * Picks the track height along a block-by-block line.
 *
 * <p>States are (track y, move) where move is flat-rest count 0..3, up ramp length 1..8 or down ramp length
 * 1..8. Ramps are 1:1, at most 8 long, only start after 3 flat blocks, and stay away from corners and both ends.
 * Water must stay strictly below the rail. Costs aim the track at {@link #CLEARANCE} blocks above the ground (a
 * viaduct on pillars most of the way), let it ramp over hills, avoid cutting, and tunnel only when the ground
 * cannot be climbed in time.
 */
public final class HeightPlanner {
	public static final int MAX_RAMP = 8;
	public static final int LANDING = 3;
	public static final int END_FLAT = 12;
	public static final int CORNER_CLEARANCE = 3;
	/** Preferred height of the rail above the ground surface. */
	public static final int CLEARANCE = 5;
	private static final int FIRST_UP = LANDING + 1;
	private static final int FIRST_DOWN = FIRST_UP + MAX_RAMP;
	private static final int MOVES = FIRST_DOWN + MAX_RAMP;
	private static final long INF = Long.MAX_VALUE / 8;
	private static final long RAMP_BLOCK_COST = 250;
	private static final long RAMP_START_COST = 200;

	private HeightPlanner() {
	}

	/**
	 * @param ground first free y above solid ground per block
	 * @param water  first free y above water, or {@link Column#DRY}
	 * @param corner whether the line turns at that block (or is within clearance of a turn)
	 * @return track y per block, or null when no valid profile exists
	 */
	public static int[] plan(int[] ground, int[] water, boolean[] corner, int start, int end, int maxTrench) {
		int length = ground.length;
		if (length == 0) {
			return new int[0];
		}
		boolean[] mayRamp = new boolean[length];
		for (int i = 0; i < length; i++) {
			mayRamp[i] = !corner[i] && i >= END_FLAT && i < length - END_FLAT;
		}
		int low = Math.min(start, end);
		int high = Math.max(start, end);
		int minG = Integer.MAX_VALUE;
		int maxG = Integer.MIN_VALUE;
		int maxW = Integer.MIN_VALUE;
		for (int i = 0; i < length; i++) {
			minG = Math.min(minG, ground[i]);
			maxG = Math.max(maxG, ground[i]);
			if (water[i] != Column.DRY) {
				maxW = Math.max(maxW, water[i]);
			}
		}
		low = Math.min(low, minG - maxTrench - 1);
		high = Math.max(high, maxG + CLEARANCE + 1);
		if (maxW != Integer.MIN_VALUE) {
			high = Math.max(high, maxW + CLEARANCE + 2);
		}
		high = Math.max(high, low + 1);
		int levels = high - low + 1;
		if (levels > 512) {
			return null;
		}
		int states = levels * MOVES;
		long[] cost = new long[states];
		long[] next = new long[states];
		byte[][] from = new byte[length][];
		Arrays.fill(cost, INF);
		if (start < low || start > high) {
			return null;
		}
		long first = blockCost(start, ground[0], water[0], maxTrench);
		if (first >= INF) {
			return null;
		}
		cost[(start - low) * MOVES + LANDING] = first;

		for (int i = 0; i + 1 < length; i++) {
			Arrays.fill(next, INF);
			byte[] previous = new byte[states];
			boolean slopeHere = mayRamp[i] && mayRamp[i + 1];
			for (int state = 0; state < states; state++) {
				long base = cost[state];
				if (base >= INF) {
					continue;
				}
				int level = state / MOVES;
				int move = state % MOVES;
				int y = low + level;
				boolean up = move >= FIRST_UP && move < FIRST_DOWN;
				boolean down = move >= FIRST_DOWN;
				boolean flat = !up && !down;
				int flatMove = flat ? Math.min(move + 1, LANDING) : 1;
				long c = base + blockCost(y, ground[i + 1], water[i + 1], maxTrench);
				relax(next, previous, level * MOVES + flatMove, (byte) move, c);
				if (!slopeHere) {
					continue;
				}
				boolean rested = flat && move >= LANDING;
				if (level + 1 < levels && (rested || (up && move - FIRST_UP + 1 < MAX_RAMP))) {
					int upMove = up ? move + 1 : FIRST_UP;
					long cu = base + RAMP_BLOCK_COST + (up ? 0 : RAMP_START_COST)
							+ blockCost(y + 1, ground[i + 1], water[i + 1], maxTrench);
					relax(next, previous, (level + 1) * MOVES + upMove, (byte) move, cu);
				}
				if (level > 0 && (rested || (down && move - FIRST_DOWN + 1 < MAX_RAMP))) {
					int downMove = down ? move + 1 : FIRST_DOWN;
					long cd = base + RAMP_BLOCK_COST + (down ? 0 : RAMP_START_COST)
							+ blockCost(y - 1, ground[i + 1], water[i + 1], maxTrench);
					relax(next, previous, (level - 1) * MOVES + downMove, (byte) move, cd);
				}
			}
			from[i + 1] = previous;
			long[] swap = cost;
			cost = next;
			next = swap;
		}
		if (end < low || end > high) {
			return null;
		}
		int bestState = -1;
		long best = INF;
		for (int move = 0; move < MOVES; move++) {
			int state = (end - low) * MOVES + move;
			if (cost[state] < best) {
				best = cost[state];
				bestState = state;
			}
		}
		if (bestState < 0 || best >= INF) {
			return null;
		}
		int[] out = new int[length];
		int state = bestState;
		for (int i = length - 1; i >= 0; i--) {
			out[i] = low + state / MOVES;
			if (i > 0) {
				int prevMove = from[i][state] & 0xFF;
				int prevLevel = out[i] - 1 - low;
				// The previous level follows from the current height and the move taken into this block.
				int dy = moveDelta(state % MOVES);
				prevLevel = out[i] - low - dy;
				state = prevLevel * MOVES + prevMove;
			}
		}
		return out;
	}

	/** Height change into a block whose state has this move code. */
	private static int moveDelta(int move) {
		if (move >= FIRST_DOWN) {
			return -1;
		}
		if (move >= FIRST_UP) {
			return 1;
		}
		return 0;
	}

	private static void relax(long[] next, byte[] previous, int state, byte prevMove, long value) {
		if (value < next[state]) {
			next[state] = value;
			previous[state] = prevMove;
		}
	}

	private static long blockCost(int track, int ground, int water, int maxTrench) {
		if (water != Column.DRY) {
			if (track <= water) {
				return INF;
			}
			int above = track - water;
			return 40 + 4L * Math.abs(above - CLEARANCE) + above;
		}
		int clearance = track - ground;
		if (clearance >= CLEARANCE) {
			// Viaduct at or above the preferred clearance; going higher only lengthens the pillars.
			return 40 + 2L * (clearance - CLEARANCE);
		}
		if (clearance >= 0) {
			// Embankment or ground contact is only a fallback: climbing with a ramp is cheaper than grazing a hill.
			return 300 + 500L * (CLEARANCE - clearance);
		}
		int depth = -clearance;
		if (depth <= maxTrench) {
			return 4000 + 800L * depth;
		}
		return 5000;
	}
}
