package net.twinrail.build;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.LinePlan.TrackBlock;
import net.twinrail.plan.Section;

/**
 * Turns a LinePlan into blocks inside one chunk. Every block written is filtered by the sink so a chunk only
 * touches its own 16x16 columns; the same plan always produces the same blocks.
 */
public final class Builder {
	public static final int WRITE = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

	private static BuildStyle STYLE = BuildStyle.DEFAULT;

	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	private static final BlockState BRICKS = Blocks.STONE_BRICKS.defaultBlockState();
	private static final BlockState CRACKED = Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
	private static final BlockState MOSSY = Blocks.MOSSY_STONE_BRICKS.defaultBlockState();
	private static final BlockState TORCH = Blocks.REDSTONE_TORCH.defaultBlockState();

	private Builder() {
	}

	public static void setStyle(BuildStyle style) {
		STYLE = style == null ? BuildStyle.DEFAULT : style;
	}

	/** Foundation block at this position: stone-brick variation by default, otherwise the configured block. */
	private static BlockState baseAt(int x, int y, int z) {
		return STYLE.baseStoneBricks ? brick(x, y, z) : STYLE.base;
	}

	/** Support pillar block at this position (bridges, hollow fills, sign pedestals). */
	private static BlockState pillarAt(int x, int y, int z) {
		return STYLE.pillarStoneBricks ? BRICKS : STYLE.pillar;
	}

	public interface Sink {
		boolean inChunk(int x, int z);

		void set(int x, int y, int z, BlockState state);
	}

	public static void buildChunk(ServerLevel level, LinePlan plan, Set<Long> railKeys, int cx, int cz, Sink sink) {
		Set<Long> reserved = reservedNear(plan, cx, cz);
		// Pass 1: clear the corridor.
		for (List<TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (int i = 0; i < track.size(); i++) {
				TrackBlock b = track.get(i);
				if (near(b, cx, cz, 6)) {
					clearBlock(level, track, i, b, cx, cz, sink);
				}
			}
		}
		// Pass 1.5: drop old side torches on bridges/tunnels (earlier versions put them on the outer edge,
		// and old median torches sat on a different rhythm); Pass 3 places the current ones.
		for (List<TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (TrackBlock b : track) {
				if (b.section == Section.BRIDGE || b.section == Section.TUNNEL) {
					clearSideTorches(level, b, cx, cz, sink);
				}
			}
		}
		// Pass 2: foundations, cuts, bridges and tunnel lining.
		for (List<TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (int i = 0; i < track.size(); i++) {
				TrackBlock b = track.get(i);
				if (near(b, cx, cz, 6)) {
					baseBlock(level, plan, track, i, b, reserved, railKeys, cx, cz, sink);
				}
			}
		}
		// Pass 3: rails and power, last so nothing overwrites them.
		for (List<TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (int i = 0; i < track.size(); i++) {
				TrackBlock b = track.get(i);
				if (inChunk(b.x, b.z, cx, cz)) {
					railBlock(level, track, i, b, railKeys, cx, cz, sink);
				}
			}
		}
		// Pass 4: milestone signs every 500 blocks on the forward line.
		milestones(level, cx, cz, sink);
	}

	private static boolean inChunk(int x, int z, int cx, int cz) {
		return (x >> 4) == cx && (z >> 4) == cz;
	}

	private static boolean near(TrackBlock b, int cx, int cz, int margin) {
		int minX = cx * 16 - margin;
		int maxX = cx * 16 + 15 + margin;
		int minZ = cz * 16 - margin;
		int maxZ = cz * 16 + 15 + margin;
		return b.x >= minX && b.x <= maxX && b.z >= minZ && b.z <= maxZ;
	}

	private static Set<Long> reservedNear(LinePlan plan, int cx, int cz) {
		Set<Long> set = new HashSet<>();
		for (List<TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (TrackBlock b : track) {
				if (!near(b, cx, cz, 4)) {
					continue;
				}
				for (int h = 0; h <= 2; h++) {
					set.add(LinePlan.key(b.x, b.y + h, b.z));
					for (Direction d : Direction.Plane.HORIZONTAL) {
						set.add(LinePlan.key(b.x + d.getStepX(), b.y + h, b.z + d.getStepZ()));
					}
				}
			}
		}
		return set;
	}

	private static Direction along(List<TrackBlock> track, int i) {
		TrackBlock cur = track.get(i);
		TrackBlock other = i > 0 ? track.get(i - 1) : track.get(i + 1);
		int dx = Integer.signum(cur.x - other.x);
		int dz = Integer.signum(cur.z - other.z);
		if (i == 0) {
			// For the first block the direction of travel is cur -> next.
			TrackBlock next = track.get(1);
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

	/** Removes redstone torches standing right beside a bridge/tunnel rail (old outer-edge or stale ones). */
	private static void clearSideTorches(ServerLevel level, TrackBlock b, int cx, int cz, Sink sink) {
		for (Direction d : Direction.Plane.HORIZONTAL) {
			int x = b.x + d.getStepX();
			int z = b.z + d.getStepZ();
			if (!inChunk(x, z, cx, cz) || hasRailColumn(x, z)) {
				continue;
			}
			if (level.getBlockState(new BlockPos(x, b.y, z)).is(Blocks.REDSTONE_TORCH)) {
				sink.set(x, b.y, z, AIR);
			}
		}
	}

	private static void clearColumn(Sink sink, int x, int z, int y0, int y1) {
		for (int y = y0; y <= y1; y++) {
			if (sink.inChunk(x, z)) {
				sink.set(x, y, z, AIR);
			}
		}
	}

	private static void clearBlock(ServerLevel level, List<TrackBlock> track, int i, TrackBlock b, int cx, int cz,
			Sink sink) {
		Direction along = along(track, i);
		Direction left = along.getCounterClockWise();
		if (b.section == Section.TRENCH) {
			int depth = Math.max(0, b.groundY - b.y);
			for (int y = b.y; y < b.groundY; y++) {
				int r = 1 + Math.min(4, Math.max(0, b.groundY - y - 1));
				for (int lat = -r; lat <= r; lat++) {
					clearColumn(sink, b.x + left.getStepX() * lat, b.z + left.getStepZ() * lat, y, y);
				}
			}
		} else if (b.section == Section.TUNNEL) {
			for (int lat = -1; lat <= 1; lat++) {
				clearColumn(sink, b.x + left.getStepX() * lat, b.z + left.getStepZ() * lat, b.y, b.y + 2);
			}
		} else if (b.section == Section.BRIDGE) {
			for (int lat = -2; lat <= 2; lat++) {
				clearColumn(sink, b.x + left.getStepX() * lat, b.z + left.getStepZ() * lat, b.y, b.y + 2);
			}
		} else {
			for (int lat = -1; lat <= 1; lat++) {
				clearColumn(sink, b.x + left.getStepX() * lat, b.z + left.getStepZ() * lat, b.y, b.y + 3);
			}
		}
		// Cut foliage and trunks that grew into the clearance above the rail.
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int x = b.x + dx;
				int z = b.z + dz;
				if (!sink.inChunk(x, z)) {
					continue;
				}
				for (int y = b.y + 1; y <= b.y + 14 && y < level.getMaxY(); y++) {
					BlockPos p = new BlockPos(x, y, z);
					BlockState s = level.getBlockState(p);
					if (s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES)) {
						sink.set(x, y, z, AIR);
					}
				}
			}
		}
	}

	private static void baseBlock(ServerLevel level, LinePlan plan, List<TrackBlock> track, int i, TrackBlock b,
			Set<Long> reserved, Set<Long> railKeys, int cx, int cz, Sink sink) {
		Direction along = along(track, i);
		Direction left = along.getCounterClockWise();
		switch (b.section) {
			case FLAT, TRENCH -> groundFloor(level, b, left, cx, cz, sink);
			case FILL -> {
				for (int y = b.groundY; y <= b.y - 1; y++) {
					if (sink.inChunk(b.x, b.z)) {
						sink.set(b.x, y, b.z, baseAt(b.x, y, b.z));
					}
				}
				groundFloor(level, b, left, cx, cz, sink);
			}
			case BRIDGE -> bridge(level, track, i, b, left, railKeys, cx, cz, sink);
			case TUNNEL -> tunnel(b, left, reserved, cx, cz, sink);
		}
		carveSwitchOpening(b, left, sink);
	}

	/** Cuts the 2-block-wide opening for a reserved junction through trench slopes and tunnel walls. */
	private static void carveSwitchOpening(TrackBlock b, Direction left, Sink sink) {
		Integer side = switchOpenBlocks.get(columnKey(b.x, b.z));
		if (side == null) {
			return;
		}
		Direction sideDir = side > 0 ? left.getOpposite() : left;
		int y1 = b.section == Section.TUNNEL ? b.y + 2 : b.groundY - 1;
		for (int lat = 2; lat <= (b.section == Section.TUNNEL ? 4 : 3); lat++) {
			int x = b.x + sideDir.getStepX() * lat;
			int z = b.z + sideDir.getStepZ() * lat;
			for (int y = Math.min(b.y, y1); y <= Math.max(b.y, y1); y++) {
				if (sink.inChunk(x, z)) {
					sink.set(x, y, z, AIR);
				}
			}
		}
	}

	private static boolean solidSupport(ServerLevel level, int x, int y, int z, Sink sink) {
		if (!sink.inChunk(x, z)) {
			return true;
		}
		BlockState s = level.getBlockState(new BlockPos(x, y, z));
		return s.isSolid() && s.getFluidState().isEmpty();
	}

	/** Removes tall grass, flowers or snow sitting on a deck brick that was just placed. */
	private static void clearOnTop(ServerLevel level, Sink sink, int x, int y, int z) {
		if (!sink.inChunk(x, z)) {
			return;
		}
		BlockState above = level.getBlockState(new BlockPos(x, y + 1, z));
		if (above.isAir() || above.isSolid() || !above.getFluidState().isEmpty()) {
			return;
		}
		if (above.is(BlockTags.REPLACEABLE) || above.is(BlockTags.REPLACEABLE_BY_TREES)
				|| above.is(BlockTags.FLOWERS) || above.is(BlockTags.CROPS) || above.is(BlockTags.SAPLINGS)
				|| above.is(BlockTags.SNOW)) {
			sink.set(x, y + 1, z, AIR);
		}
	}

	/** Ground-level bed: the whole 3-wide floor is stone bricks instead of grass or dirt, with props below hollows. */
	private static void groundFloor(ServerLevel level, TrackBlock b, Direction left, int cx, int cz, Sink sink) {
		for (int lat = -1; lat <= 1; lat++) {
			int x = b.x + left.getStepX() * lat;
			int z = b.z + left.getStepZ() * lat;
			if (!sink.inChunk(x, z)) {
				continue;
			}
			sink.set(x, b.y - 1, z, baseAt(x, b.y - 1, z));
			clearOnTop(level, sink, x, b.y - 1, z);
			// Prop up a hollow under the track, at most 6 blocks.
			for (int d = 2; d <= 7; d++) {
				int y = b.y - d;
				if (y <= level.getMinY() || solidSupport(level, x, y, z, sink)) {
					break;
				}
				sink.set(x, y, z, pillarAt(x, y, z));
			}
		}
	}

	private static void bridge(ServerLevel level, List<TrackBlock> track, int i, TrackBlock b, Direction left,
			Set<Long> railKeys, int cx, int cz, Sink sink) {
		for (int lat = -2; lat <= 2; lat++) {
			int x = b.x + left.getStepX() * lat;
			int z = b.z + left.getStepZ() * lat;
			if (sink.inChunk(x, z)) {
				sink.set(x, b.y - 1, z, baseAt(x, b.y - 1, z));
				clearOnTop(level, sink, x, b.y - 1, z);
			}
		}
		for (int lat : new int[] { -2, 2 }) {
			int x = b.x + left.getStepX() * lat;
			int z = b.z + left.getStepZ() * lat;
			if (!sink.inChunk(x, z) || hasRailColumn(x, z)) {
				continue;
			}
			long col = columnKey(x, z);
			if (switchFenceGaps.contains(col) || milestoneCols.contains(col)) {
				continue; // reserved switch opening or a milestone sign stands here
			}
			sink.set(x, b.y, z, fenceState(level, x, b.y, z));
			if (Math.floorMod(x * 31 + z * 17 + b.y, 5) == 0 && sink.inChunk(x, z)) {
				sink.set(x, b.y + 1, z, STYLE.lamp);
			}
		}
		if (i % 9 == 0) {
			int bottom = b.groundY - 1;
			int top = b.y - 2;
			if (bottom <= top) {
				for (int y = top, n = 0; y >= bottom && n < 48; y--, n++) {
					if (sink.inChunk(b.x, b.z)) {
						sink.set(b.x, y, b.z, pillarAt(b.x, y, b.z));
					}
				}
			}
		}
	}

	/**
	 * Guardrail fences are written without neighbour updates, so their connection properties must be computed here.
	 * A fence links to planned guardrail fences and to any existing neighbouring block vanilla would connect to.
	 */
	private static BlockState fenceState(ServerLevel level, int x, int y, int z) {
		BlockState base = STYLE.fence;
		Block block = base.getBlock();
		boolean wall = block instanceof WallBlock;
		boolean fence = block instanceof FenceBlock;
		boolean bars = block instanceof IronBarsBlock;
		if (!wall && !fence && !bars) {
			return base; // solid blocks: written as-is, no connection properties
		}
		BlockState state = base;
		for (Direction d : Direction.Plane.HORIZONTAL) {
			int nx = x + d.getStepX();
			int nz = z + d.getStepZ();
			boolean link = plannedFences.contains(LinePlan.key(nx, y, nz));
			if (!link && level.getChunkSource().getChunkNow(nx >> 4, nz >> 4) != null) {
				BlockPos np = new BlockPos(nx, y, nz);
				BlockState neighbour = level.getBlockState(np);
				boolean sturdy = neighbour.isFaceSturdy(level, np, d.getOpposite());
				if (fence) {
					link = ((FenceBlock) block).connectsTo(neighbour, sturdy, d.getOpposite());
				} else if (bars) {
					link = ((IronBarsBlock) block).attachsTo(neighbour, sturdy);
				} else {
					link = neighbour.getBlock() == block || neighbour.getBlock() instanceof WallBlock || sturdy;
				}
			}
			if (wall) {
				state = state.setValue(WallBlock.PROPERTY_BY_DIRECTION.get(d), link ? WallSide.LOW : WallSide.NONE);
			} else {
				state = state.setValue(CrossCollisionBlock.PROPERTY_BY_DIRECTION.get(d), link);
			}
		}
		return state;
	}

	private static BlockState brick(int x, int y, int z) {
		int roll = Math.floorMod(x * 73856093 ^ z * 19349663 ^ y * 83492791, 100);
		return roll < 15 ? CRACKED : roll < 27 ? MOSSY : BRICKS;
	}

	private static void tunnel(TrackBlock b, Direction left, Set<Long> reserved, int cx, int cz, Sink sink) {
		for (int lat = -2; lat <= 2; lat++) {
			int x = b.x + left.getStepX() * lat;
			int z = b.z + left.getStepZ() * lat;
			if (sink.inChunk(x, z)) {
				sink.set(x, b.y - 1, z, baseAt(x, b.y - 1, z));
			}
		}
		for (int lat : new int[] { -2, 2 }) {
			int x = b.x + left.getStepX() * lat;
			int z = b.z + left.getStepZ() * lat;
			for (int y = b.y; y <= b.y + 2; y++) {
				if (sink.inChunk(x, z) && !reserved.contains(LinePlan.key(x, y, z))) {
					sink.set(x, y, z, baseAt(x, y, z));
				}
			}
		}
		for (int lat = -2; lat <= 2; lat++) {
			int x = b.x + left.getStepX() * lat;
			int z = b.z + left.getStepZ() * lat;
			int y = b.y + 3;
			if (sink.inChunk(x, z) && !reserved.contains(LinePlan.key(x, y, z))) {
				sink.set(x, y, z, baseAt(x, y, z));
			}
		}
	}

	private static void railBlock(ServerLevel level, List<TrackBlock> track, int i, TrackBlock b,
			Set<Long> railKeys, int cx, int cz, Sink sink) {
		RailShape shape = railShape(track, i);
		if (isCurve(shape)) {
			sink.set(b.x, b.y, b.z, Blocks.RAIL.defaultBlockState().setValue(BlockStateProperties.RAIL_SHAPE, shape));
			return;
		}
		// Reserved junction blocks stay plain rail (the torch below stays, so a powered rail swapped in
		// by the player later is powered immediately).
		if (switchRails.contains(LinePlan.key(b.x, b.y, b.z))) {
			sink.set(b.x, b.y, b.z, Blocks.RAIL.defaultBlockState().setValue(BlockStateProperties.RAIL_SHAPE, shape));
		} else {
			sink.set(b.x, b.y, b.z, Blocks.POWERED_RAIL.defaultBlockState()
					.setValue(BlockStateProperties.RAIL_SHAPE_STRAIGHT, shape)
					.setValue(BlockStateProperties.POWERED, true));
		}
		if (b.section == Section.BRIDGE || b.section == Section.TUNNEL) {
			placeMedianTorch(level, track, i, b, cx, cz, sink);
		} else {
			placeHiddenTorch(level, b, cx, cz, sink);
		}
	}

	/**
	 * A torch on a bridge or in a tunnel may only stand in the strip between the two tracks, where it powers
	 * both rails at once. Positions follow the world coordinate (every 8 blocks along the track) so both
	 * lines pick the same cells instead of alternating; the outer edge is never used, the cell just past the
	 * candidate must carry the other track's rail.
	 */
	private static void placeMedianTorch(ServerLevel level, List<TrackBlock> track, int i, TrackBlock b,
			int cx, int cz, Sink sink) {
		Direction along = along(track, i);
		Direction left = along.getCounterClockWise();
		for (Direction d : new Direction[] { left, left.getOpposite() }) {
			int x = b.x + d.getStepX();
			int z = b.z + d.getStepZ();
			if (!hasRailColumn(b.x + d.getStepX() * 2, b.z + d.getStepZ() * 2)) {
				continue;
			}
			int phase = along.getAxis() == Direction.Axis.X ? x : z;
			if (Math.floorMod(phase, 8) != 0) {
				return;
			}
			if (!sink.inChunk(x, z) || hasRailColumn(x, z)) {
				return;
			}
			BlockPos pos = new BlockPos(x, b.y, z);
			if (!level.getBlockState(pos).isAir()) {
				return;
			}
			if (!solidSupport(level, x, b.y - 1, z, sink)) {
				return;
			}
			sink.set(x, b.y, z, TORCH);
			return;
		}
	}

	private static void placeHiddenTorch(ServerLevel level, TrackBlock b, int cx, int cz, Sink sink) {
		int x = b.x;
		int y = b.y;
		int z = b.z;
		if (!sink.inChunk(x, z)) {
			return;
		}
		sink.set(x, y - 1, z, baseAt(x, y - 1, z));
		sink.set(x, y - 2, z, TORCH);
		BlockState below = level.getBlockState(new BlockPos(x, y - 3, z));
		if (!below.isSolid() || !below.getFluidState().isEmpty()) {
			sink.set(x, y - 3, z, baseAt(x, y - 3, z));
		}
		for (Direction side : Direction.Plane.HORIZONTAL) {
			int sx = x + side.getStepX();
			int sz = z + side.getStepZ();
			if (!sink.inChunk(sx, sz) || hasRailColumn(sx, sz)) {
				continue;
			}
			BlockState beside = level.getBlockState(new BlockPos(sx, y - 2, sz));
			if (!beside.is(Blocks.REDSTONE_TORCH) && (!beside.isSolid() || !beside.getFluidState().isEmpty())) {
				sink.set(sx, y - 2, sz, baseAt(sx, y - 2, sz));
			}
		}
	}

	// Columns that carry a rail on either line during the current build.
	private static Set<Long> railColsStatic = Set.of();

	// Reserved junctions (v3): plain-rail blocks, fence gaps and wall openings, keyed for the current build.
	private static Set<Long> switchRails = Set.of();
	private static Set<Long> switchFenceGaps = Set.of();
	private static Map<Long, Integer> switchOpenBlocks = Map.of();

	// Milestone signs (v3): position, support height, rotation, distance, label.
	private static List<int[]> milestonePos = List.of();
	private static List<String> milestoneLabel = List.of();
	private static Set<Long> milestoneCols = Set.of();

	// Guardrail fence cells of the current build (both lines, bridge sections).
	private static Set<Long> plannedFences = Set.of();

	public static void setRailKeys(Set<Long> keys) {
		Set<Long> cols = new HashSet<>();
		for (long k : keys) {
			cols.add(columnKey(k));
		}
		railColsStatic = cols;
	}

	/**
	 * Resolves reserved junctions against the forward line: their rail blocks stay plain rail, the guardrail gets a
	 * 2-block opening on the chosen side, and trench slopes / tunnel walls are cut open there.
	 */
	public static void setupSwitches(LinePlan plan, List<int[]> switches) {
		Set<Long> rails = new HashSet<>();
		Set<Long> fenceGaps = new HashSet<>();
		Map<Long, Integer> open = new HashMap<>();
		for (int[] sw : switches) {
			int wx = sw[0];
			int wz = sw[1];
			int side = sw[2] >= 0 ? 1 : -1;
			int index = -1;
			for (int i = 0; i < plan.forward.size(); i++) {
				TrackBlock b = plan.forward.get(i);
				if (b.x == wx && b.z == wz) {
					index = i;
					break;
				}
			}
			if (index < 0) {
				continue;
			}
			TrackBlock b = plan.forward.get(index);
			rails.add(LinePlan.key(b.x, b.y, b.z));
			open.put(columnKey(b.x, b.z), side);
			int j = index + 1 < plan.forward.size() ? index + 1 : index - 1;
			TrackBlock nb = plan.forward.get(j);
			rails.add(LinePlan.key(nb.x, nb.y, nb.z));
			open.put(columnKey(nb.x, nb.z), side);
			Direction left = along(plan.forward, index).getCounterClockWise();
			Direction sideDir = side > 0 ? left.getOpposite() : left;
			for (TrackBlock ob : new TrackBlock[] { b, nb }) {
				fenceGaps.add(columnKey(ob.x + sideDir.getStepX() * 2, ob.z + sideDir.getStepZ() * 2));
			}
		}
		switchRails = rails;
		switchFenceGaps = fenceGaps;
		switchOpenBlocks = open;
	}

	/** Collects every guardrail fence cell so fences can connect to neighbours still waiting in another chunk. */
	public static void setupFences(LinePlan plan) {
		Set<Long> set = new HashSet<>();
		for (List<TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (int i = 0; i < track.size(); i++) {
				TrackBlock b = track.get(i);
				if (b.section != Section.BRIDGE) {
					continue;
				}
				Direction left = along(track, i).getCounterClockWise();
				for (int lat : new int[] { -2, 2 }) {
					int x = b.x + left.getStepX() * lat;
					int z = b.z + left.getStepZ() * lat;
					if (hasRailColumn(x, z) || switchFenceGaps.contains(columnKey(x, z))
							|| milestoneCols.contains(columnKey(x, z))) {
						continue;
					}
					set.add(LinePlan.key(x, b.y, z));
				}
			}
		}
		plannedFences = set;
	}

	/** Milestone signs every 500 blocks on the forward line, standing 2 blocks to the right of the track. */
	public static void setupMilestones(LinePlan plan, String lineName) {
		List<int[]> pos = new ArrayList<>();
		List<String> labels = new ArrayList<>();
		Set<Long> cols = new HashSet<>();
		for (int i = 500; i < plan.forward.size(); i += 500) {
			TrackBlock b = plan.forward.get(i);
			if (b.section == Section.TUNNEL) {
				continue;
			}
			Direction along = along(plan.forward, i);
			Direction side = along.getCounterClockWise().getOpposite();
			int x = b.x + side.getStepX() * 2;
			int z = b.z + side.getStepZ() * 2;
			pos.add(new int[] { x, z, b.y, i, rotOf(along) });
			labels.add(lineName + " " + i + " m");
			cols.add(columnKey(x, z));
		}
		milestonePos = pos;
		milestoneLabel = labels;
		milestoneCols = cols;
	}

	private static int rotOf(Direction d) {
		return switch (d) {
			case SOUTH -> 0;
			case WEST -> 4;
			case NORTH -> 8;
			default -> 12;
		};
	}

	/** Places the milestone signs whose columns fall inside this chunk, with a small brick pedestal. */
	private static void milestones(ServerLevel level, int cx, int cz, Sink sink) {
		for (int i = 0; i < milestonePos.size(); i++) {
			int[] m = milestonePos.get(i);
			int x = m[0];
			int z = m[1];
			int y = m[2];
			if (!inChunk(x, z, cx, cz) || !sink.inChunk(x, z)) {
				continue;
			}
			for (int yy = y - 1; yy >= Math.max(level.getMinY(), y - 12); yy--) {
				if (solidSupport(level, x, yy, z, sink)) {
					break;
				}
				sink.set(x, yy, z, pillarAt(x, yy, z));
			}
			BlockState sign = Blocks.OAK_SIGN.defaultBlockState()
					.setValue(BlockStateProperties.ROTATION_16, m[4]);
			sink.set(x, y, z, sign);
			BlockEntity be = level.getBlockEntity(new BlockPos(x, y, z));
			if (be instanceof SignBlockEntity signEntity) {
				List<Component> front = List.of(Component.literal(milestoneLabel.get(i)),
						Component.literal(m[3] + " m"));
				signEntity.setText(new SignText(front, List.of(Component.literal("")), DyeColor.BLACK, false),
						SignTextSlot.FRONT);
				signEntity.setWaxed(true);
			}
		}
	}

	private static long columnKey(int x, int z) {
		return ((long) (x & 0x3FFFFFF) << 26) | (z & 0x3FFFFFF);
	}

	/** Column part of a {@link LinePlan#key}: drops the 12 low bits that hold y. */
	private static long columnKey(long railKey) {
		return railKey >>> 12;
	}

	/** True when either line has a rail anywhere in this column; keeps fences and torches off the other track. */
	private static boolean hasRailColumn(int x, int z) {
		return railColsStatic.contains(columnKey(x, z));
	}

	private static RailShape railShape(List<TrackBlock> track, int i) {
		TrackBlock cur = track.get(i);
		Direction back = i > 0 ? dir(cur, track.get(i - 1)) : null;
		Direction ahead = i < track.size() - 1 ? dir(cur, track.get(i + 1)) : null;
		if (ahead != null && track.get(i + 1).y > cur.y) {
			return ascending(ahead);
		}
		if (back != null && track.get(i - 1).y > cur.y) {
			return ascending(back);
		}
		Direction one = back != null ? back : ahead.getOpposite();
		Direction other = ahead != null ? ahead : back.getOpposite();
		if (one.getAxis() != other.getAxis()) {
			return curve(one, other);
		}
		return one.getAxis() == Direction.Axis.X ? RailShape.EAST_WEST : RailShape.NORTH_SOUTH;
	}

	private static Direction dir(TrackBlock from, TrackBlock to) {
		int dx = Integer.signum(to.x - from.x);
		int dz = Integer.signum(to.z - from.z);
		if (dx > 0) {
			return Direction.EAST;
		}
		if (dx < 0) {
			return Direction.WEST;
		}
		return dz > 0 ? Direction.SOUTH : Direction.NORTH;
	}

	private static RailShape ascending(Direction towards) {
		return switch (towards) {
			case EAST -> RailShape.ASCENDING_EAST;
			case WEST -> RailShape.ASCENDING_WEST;
			case NORTH -> RailShape.ASCENDING_NORTH;
			default -> RailShape.ASCENDING_SOUTH;
		};
	}

	private static RailShape curve(Direction a, Direction b) {
		boolean north = a == Direction.NORTH || b == Direction.NORTH;
		boolean east = a == Direction.EAST || b == Direction.EAST;
		if (north) {
			return east ? RailShape.NORTH_EAST : RailShape.NORTH_WEST;
		}
		return east ? RailShape.SOUTH_EAST : RailShape.SOUTH_WEST;
	}

	private static boolean isCurve(RailShape shape) {
		return shape == RailShape.NORTH_EAST || shape == RailShape.NORTH_WEST || shape == RailShape.SOUTH_EAST
				|| shape == RailShape.SOUTH_WEST;
	}
}
