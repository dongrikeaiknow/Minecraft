package net.twinrail.network;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.twinrail.TwinRail;
import net.twinrail.client.ClientHooks;
import net.twinrail.data.RailStore;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.plan.Geometry;
import net.twinrail.plan.McTerrain;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.Point;
import net.twinrail.service.RailActions;

/** Snapshot of the active line sent to the map screen: status, points, corners, forbidden and built cells. */
public record MapStatePayload(String name, String dimension, String status, String summary, String materials,
		String message, boolean messageOk, boolean hasStart, int startCx, int startCz, boolean hasEnd, int endCx,
		int endCz, int playerCx, int playerCz, int lineIndex, int lineCount, boolean hasCornerA, int cornerACx,
		int cornerACz, int[] cornerX, int[] cornerZ, int[] forbidCx, int[] forbidCz, int[] builtCx, int[] builtCz,
		int[] switchBx, int[] switchBz, int[] waypointCx, int[] waypointCz, int[] softCx, int[] softCz,
		int[] autoCx, int[] autoCz, int[] swResX, int[] swResZ, int[] swResSide, int[] alt1X, int[] alt1Z,
		int[] alt2X, int[] alt2Z, int[] terrainCx, int[] terrainCz, int[] terrainIdx, int[] terrainPalette,
		String[] lineNames, int[] otherIdx, int[] otherCornerCounts, int[] otherCornerX, int[] otherCornerZ,
		String code, String formal, int[] junctionX, int[] junctionZ)
		implements CustomPacketPayload {
	public static final Type<MapStatePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("twinrail", "map_state"));
	public static final StreamCodec<RegistryFriendlyByteBuf, MapStatePayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, MapStatePayload p) -> p.encode(buf), MapStatePayload::decode);

	private static final int MAX_AUTO = 8000;
	private static final int MAX_TERRAIN = 12000;
	private static final int MAX_ALT_BLOCKS = 4000;

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	private void encode(RegistryFriendlyByteBuf buf) {
		buf.writeUtf(nonNull(name));
		buf.writeUtf(nonNull(dimension));
		buf.writeUtf(nonNull(status));
		buf.writeUtf(nonNull(summary));
		buf.writeUtf(nonNull(materials));
		buf.writeUtf(nonNull(message));
		buf.writeBoolean(messageOk);
		buf.writeBoolean(hasStart);
		buf.writeInt(startCx);
		buf.writeInt(startCz);
		buf.writeBoolean(hasEnd);
		buf.writeInt(endCx);
		buf.writeInt(endCz);
		buf.writeInt(playerCx);
		buf.writeInt(playerCz);
		buf.writeVarInt(lineIndex);
		buf.writeVarInt(lineCount);
		buf.writeBoolean(hasCornerA);
		buf.writeInt(cornerACx);
		buf.writeInt(cornerACz);
		buf.writeVarInt(cornerX.length);
		for (int i = 0; i < cornerX.length; i++) {
			buf.writeInt(cornerX[i]);
			buf.writeInt(cornerZ[i]);
		}
		writeCells(buf, forbidCx, forbidCz);
		writeCells(buf, builtCx, builtCz);
		writeCells(buf, switchBx, switchBz);
		writeCells(buf, waypointCx, waypointCz);
		writeCells(buf, softCx, softCz);
		writeDeltaCells(buf, autoCx, autoCz);
		buf.writeVarInt(swResX.length);
		for (int i = 0; i < swResX.length; i++) {
			buf.writeInt(swResX[i]);
			buf.writeInt(swResZ[i]);
			buf.writeVarInt(swResSide[i] + 1);
		}
		writeDeltaPoints(buf, alt1X, alt1Z);
		writeDeltaPoints(buf, alt2X, alt2Z);
		buf.writeVarInt(terrainPalette.length);
		for (int color : terrainPalette) {
			buf.writeInt(color);
		}
		writeDeltaCells(buf, terrainCx, terrainCz);
		for (int idx : terrainIdx) {
			buf.writeVarInt(idx);
		}
		buf.writeVarInt(lineNames.length);
		for (String lineName : lineNames) {
			buf.writeUtf(lineName);
		}
		buf.writeVarInt(otherIdx.length);
		for (int idx : otherIdx) {
			buf.writeVarInt(idx);
		}
		for (int count : otherCornerCounts) {
			buf.writeVarInt(count);
		}
		int pos = 0;
		for (int count : otherCornerCounts) {
			int prevOx = 0;
			int prevOz = 0;
			for (int k = 0; k < count; k++) {
				buf.writeVarInt(otherCornerX[pos] - prevOx);
				buf.writeVarInt(otherCornerZ[pos] - prevOz);
				prevOx = otherCornerX[pos];
				prevOz = otherCornerZ[pos];
				pos++;
			}
		}
		buf.writeUtf(nonNull(code));
		buf.writeUtf(nonNull(formal));
		writeDeltaPoints(buf, junctionX, junctionZ);
	}

	private static void writeCells(RegistryFriendlyByteBuf buf, int[] cx, int[] cz) {
		buf.writeVarInt(cx.length);
		for (int i = 0; i < cx.length; i++) {
			buf.writeInt(cx[i]);
			buf.writeInt(cz[i]);
		}
	}

	/** Sorted-by-key cells with varint deltas; big sets (water suggestions, terrain) stay compact. */
	private static void writeDeltaCells(RegistryFriendlyByteBuf buf, int[] cx, int[] cz) {
		buf.writeVarInt(cx.length);
		int prevCx = 0;
		int prevCz = 0;
		for (int i = 0; i < cx.length; i++) {
			buf.writeVarInt(cx[i] - prevCx);
			buf.writeVarInt(cz[i] - prevCz);
			prevCx = cx[i];
			prevCz = cz[i];
		}
	}

	private static int[][] readDeltaCells(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		int[] cx = new int[count];
		int[] cz = new int[count];
		int prevCx = 0;
		int prevCz = 0;
		for (int i = 0; i < count; i++) {
			prevCx += buf.readVarInt();
			prevCz += buf.readVarInt();
			cx[i] = prevCx;
			cz[i] = prevCz;
		}
		return new int[][] { cx, cz };
	}

	/** Route-order points with varint deltas along the path. */
	private static void writeDeltaPoints(RegistryFriendlyByteBuf buf, int[] x, int[] z) {
		buf.writeVarInt(x.length);
		int prevX = 0;
		int prevZ = 0;
		for (int i = 0; i < x.length; i++) {
			buf.writeVarInt(x[i] - prevX);
			buf.writeVarInt(z[i] - prevZ);
			prevX = x[i];
			prevZ = z[i];
		}
	}

	private static int[][] readDeltaPoints(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		int[] x = new int[count];
		int[] z = new int[count];
		int prevX = 0;
		int prevZ = 0;
		for (int i = 0; i < count; i++) {
			prevX += buf.readVarInt();
			prevZ += buf.readVarInt();
			x[i] = prevX;
			z[i] = prevZ;
		}
		return new int[][] { x, z };
	}

	private static int[][] readCells(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		int[] cx = new int[count];
		int[] cz = new int[count];
		for (int i = 0; i < count; i++) {
			cx[i] = buf.readInt();
			cz[i] = buf.readInt();
		}
		return new int[][] { cx, cz };
	}

	private static MapStatePayload decode(RegistryFriendlyByteBuf buf) {
		String name = buf.readUtf();
		String dimension = buf.readUtf();
		String status = buf.readUtf();
		String summary = buf.readUtf();
		String materials = buf.readUtf();
		String message = buf.readUtf();
		boolean messageOk = buf.readBoolean();
		boolean hasStart = buf.readBoolean();
		int startCx = buf.readInt();
		int startCz = buf.readInt();
		boolean hasEnd = buf.readBoolean();
		int endCx = buf.readInt();
		int endCz = buf.readInt();
		int playerCx = buf.readInt();
		int playerCz = buf.readInt();
		int lineIndex = buf.readVarInt();
		int lineCount = buf.readVarInt();
		boolean hasCornerA = buf.readBoolean();
		int cornerACx = buf.readInt();
		int cornerACz = buf.readInt();
		int[][] corners = readCells(buf);
		int[][] forbidden = readCells(buf);
		int[][] built = readCells(buf);
		int[][] switchRuns = readCells(buf);
		int[][] waypoints = readCells(buf);
		int[][] soft = readCells(buf);
		int[][] autoSoft = readDeltaCells(buf);
		int swCount = buf.readVarInt();
		int[] swX = new int[swCount];
		int[] swZ = new int[swCount];
		int[] swSide = new int[swCount];
		for (int i = 0; i < swCount; i++) {
			swX[i] = buf.readInt();
			swZ[i] = buf.readInt();
			swSide[i] = buf.readVarInt() - 1;
		}
		int[][] alt1 = readDeltaPoints(buf);
		int[][] alt2 = readDeltaPoints(buf);
		int paletteSize = buf.readVarInt();
		int[] palette = new int[paletteSize];
		for (int i = 0; i < paletteSize; i++) {
			palette[i] = buf.readInt();
		}
		int[][] terrain = readDeltaCells(buf);
		int[] terrainIdx = new int[terrain[0].length];
		for (int i = 0; i < terrainIdx.length; i++) {
			terrainIdx[i] = buf.readVarInt();
		}
		int nameCount = buf.readVarInt();
		String[] lineNames = new String[nameCount];
		for (int i = 0; i < nameCount; i++) {
			lineNames[i] = buf.readUtf();
		}
		int otherCount = buf.readVarInt();
		int[] otherIdx = new int[otherCount];
		for (int i = 0; i < otherCount; i++) {
			otherIdx[i] = buf.readVarInt();
		}
		int[] otherCounts = new int[otherCount];
		int otherTotal = 0;
		for (int i = 0; i < otherCount; i++) {
			otherCounts[i] = buf.readVarInt();
			otherTotal += otherCounts[i];
		}
		int[] ocX = new int[otherTotal];
		int[] ocZ = new int[otherTotal];
		int pos = 0;
		for (int i = 0; i < otherCount; i++) {
			int prevX = 0;
			int prevZ = 0;
			for (int k = 0; k < otherCounts[i]; k++) {
				prevX += buf.readVarInt();
				prevZ += buf.readVarInt();
				ocX[pos] = prevX;
				ocZ[pos] = prevZ;
				pos++;
			}
		}
		String code = buf.readUtf();
		String formal = buf.readUtf();
		int[][] junctions = readDeltaPoints(buf);
		return new MapStatePayload(name, dimension, status, summary, materials, message, messageOk, hasStart,
				startCx, startCz, hasEnd, endCx, endCz, playerCx, playerCz, lineIndex, lineCount, hasCornerA, cornerACx,
				cornerACz, corners[0], corners[1], forbidden[0], forbidden[1], built[0], built[1],
				switchRuns[0], switchRuns[1], waypoints[0], waypoints[1], soft[0], soft[1], autoSoft[0], autoSoft[1],
				swX, swZ, swSide, alt1[0], alt1[1], alt2[0], alt2[1], terrain[0], terrain[1], terrainIdx, palette,
				lineNames, otherIdx, otherCounts, ocX, ocZ, code, formal, junctions[0], junctions[1]);
	}

	private static String nonNull(String s) {
		return s == null ? "" : s;
	}

	/** Sends the current active line to one player, with an optional feedback message. */
	public static void send(ServerPlayer player, String message, boolean ok) {
		MinecraftServer server = player.level().getServer();
		RailStore.State state = TwinRail.state(server);
		RailStore.LineData line = state.activeLine();
		List<Point> corners = line.corners == null ? List.of() : line.corners;
		int[] cx = new int[corners.size()];
		int[] cz = new int[corners.size()];
		for (int i = 0; i < corners.size(); i++) {
			cx[i] = corners.get(i).x;
			cz[i] = corners.get(i).z;
		}
		int[][] forbidden = parseCellList(line.forbidden);
		int[][] waypoints = parseCellList(line.waypoints);
		int[][] soft = parseCellList(line.soft);
		String dimension = line.dimension;
		if (dimension.isEmpty()) {
			dimension = player.level().dimension().identifier().toString();
		}
		List<Integer> bx = new ArrayList<>();
		List<Integer> bz = new ArrayList<>();
		collectBuiltCells(state, dimension, bx, bz);
		int[] bcx = toArray(bx);
		int[] bcz = toArray(bz);
		int scx = line.hasStart ? AStarPlanner.cell(line.startX) : 0;
		int scz = line.hasStart ? AStarPlanner.cell(line.startZ) : 0;
		int ecx = line.hasEnd ? AStarPlanner.cell(line.endX) : 0;
		int ecz = line.hasEnd ? AStarPlanner.cell(line.endZ) : 0;
		int[] a = RailActions.cornerA(player);
		boolean hasCornerA = a != null;
		ServerLevel level = player.level();
		boolean sameDim = level.dimension().identifier().toString().equals(dimension);
		// Switch-friendly runs: straight, level, ground-level stretches of the forward line (v3 preview).
		int[] sBx = new int[0];
		int[] sBz = new int[0];
		if (line.corners.size() >= 2 && sameDim) {
			try {
				LinePlan plan = LinePlan.compute(line.corners, new McTerrain(level));
				if (plan != null) {
					List<Integer> swx = new ArrayList<>();
					List<Integer> swz = new ArrayList<>();
					for (Point p : plan.switchRunBlocks(12)) {
						if (swx.size() >= 4000) {
							break;
						}
						swx.add(p.x);
						swz.add(p.z);
					}
					sBx = toArray(swx);
					sBz = toArray(swz);
				}
			} catch (RuntimeException e) {
				// A broken/legacy route must never stop the state snapshot from reaching the map.
				System.err.println("[twinrail] 计算可接岔区段失败: " + e);
			}
		}
		// Reserved junctions (v3): block position plus opening side.
		int[] resX = new int[0];
		int[] resZ = new int[0];
		int[] resSide = new int[0];
		if (sameDim) {
			List<int[]> switches = RailActions.switchList(line);
			resX = new int[switches.size()];
			resZ = new int[switches.size()];
			resSide = new int[switches.size()];
			for (int i = 0; i < switches.size(); i++) {
				resX[i] = switches.get(i)[0];
				resZ[i] = switches.get(i)[1];
				resSide[i] = switches.get(i)[2];
			}
		}
		// Water suggestions (v4): cached scan of the route bbox.
		int[][] auto = new int[][] { new int[0], new int[0] };
		if (sameDim && line.corners.size() >= 2) {
			Set<Long> autoSet = RailActions.ensureAutoSoftCache(server, level, line);
			auto = keyedToSortedArrays(autoSet, MAX_AUTO);
		}
		// Alternate candidate routes (v4).
		int[][] alt1 = new int[][] { new int[0], new int[0] };
		int[][] alt2 = new int[][] { new int[0], new int[0] };
		if (sameDim && line.alternates != null) {
			try {
				if (line.alternates.size() > 0) {
					alt1 = pointArrays(Geometry.blocks(line.alternates.get(0)), MAX_ALT_BLOCKS);
				}
				if (line.alternates.size() > 1) {
					alt2 = pointArrays(Geometry.blocks(line.alternates.get(1)), MAX_ALT_BLOCKS);
				}
			} catch (RuntimeException e) {
				System.err.println("[twinrail] 备选路线展开失败，忽略备选显示: " + e);
			}
		}
		// Satellite background (v4): map colors of already generated chunks only.
		int[][] terrainFull = sameDim
				? terrainColors(level, line, AStarPlanner.cell(player.getBlockX()), AStarPlanner.cell(player.getBlockZ()))
				: new int[][] { new int[0], new int[0], new int[0], new int[0] };
		int[] tPalette = terrainFull[3];
		int[] tCx = terrainFull[0];
		int[] tCz = terrainFull[1];
		int[] tIdx = terrainFull[2];
		String[] lineNames = new String[state.lines.size()];
		for (int i = 0; i < lineNames.length; i++) {
			lineNames[i] = state.lines.get(i).displayName();
		}
		// Junction/break marks in this dimension (block positions of the marked route point).
		List<Integer> juncX = new ArrayList<>();
		List<Integer> juncZ = new ArrayList<>();
		for (RailStore.Junction j : state.junctions) {
			if (j.dimension == null || j.dimension.isEmpty() || j.dimension.equals(dimension)) {
				juncX.add(j.x);
				juncZ.add(j.z);
			}
		}
		// Other lines' corners (same dimension only) so the map can draw every line and rename by click.
		List<Integer> oIdx = new ArrayList<>();
		List<Integer> oCounts = new ArrayList<>();
		List<Integer> oX = new ArrayList<>();
		List<Integer> oZ = new ArrayList<>();
		for (int i = 0; i < state.lines.size(); i++) {
			if (i == state.active) {
				continue;
			}
			RailStore.LineData each = state.lines.get(i);
			String d = each.dimension.isEmpty() ? player.level().dimension().identifier().toString() : each.dimension;
			if (!d.equals(dimension) || each.corners == null || each.corners.size() < 2) {
				continue;
			}
			oIdx.add(i);
			oCounts.add(each.corners.size());
			for (Point p : each.corners) {
				oX.add(p.x);
				oZ.add(p.z);
			}
		}
		MapStatePayload payload = new MapStatePayload(line.displayName(), dimension, line.status, line.summary,
				line.materials, message == null ? "" : message, ok, line.hasStart, scx, scz, line.hasEnd, ecx,
				ecz, AStarPlanner.cell(player.getBlockX()), AStarPlanner.cell(player.getBlockZ()), state.active,
				state.lines.size(), hasCornerA, hasCornerA ? a[0] : 0, hasCornerA ? a[1] : 0, cx, cz,
				forbidden[0], forbidden[1], bcx, bcz, sBx, sBz, waypoints[0], waypoints[1], soft[0], soft[1],
				auto[0], auto[1], resX, resZ, resSide, alt1[0], alt1[1], alt2[0], alt2[1],
				tCx, tCz, tIdx, tPalette, lineNames, toArray(oIdx), toArray(oCounts), toArray(oX), toArray(oZ),
				line.code == null ? "" : line.code, line.formalName == null ? "" : line.formalName,
				toArray(juncX), toArray(juncZ));
		PacketDistributor.sendToPlayer(player, payload);
	}

	/**
	 * Map colors for the cells around the route and the player, reading only generated chunks (no chunk
	 * generation). Returns {cx[], cz[], paletteIndex[], paletteArgb[]}.
	 */
	private static int[][] terrainColors(ServerLevel level, RailStore.LineData line, int playerCx, int playerCz) {
		int minCx = playerCx - 24;
		int maxCx = playerCx + 24;
		int minCz = playerCz - 24;
		int maxCz = playerCz + 24;
		for (Point p : line.corners) {
			int cx = AStarPlanner.cell(p.x);
			int cz = AStarPlanner.cell(p.z);
			minCx = Math.min(minCx, cx - 4);
			maxCx = Math.max(maxCx, cx + 4);
			minCz = Math.min(minCz, cz - 4);
			maxCz = Math.max(maxCz, cz + 4);
		}
		Map<Integer, Integer> palette = new LinkedHashMap<>();
		List<Integer> cellCx = new ArrayList<>();
		List<Integer> cellCz = new ArrayList<>();
		List<Integer> cellIdx = new ArrayList<>();
		int budget = MAX_TERRAIN;
		int minY = level.getMinY();
		for (int cx = minCx; cx <= maxCx && budget > 0; cx++) {
			for (int cz = minCz; cz <= maxCz && budget > 0; cz++) {
				budget--;
				LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
				if (chunk == null) {
					continue;
				}
				int x = cx * 16 + 8;
				int z = cz * 16 + 8;
				int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
				if (y <= minY) {
					continue;
				}
				BlockPos pos = new BlockPos(x, y, z);
				MapColor color = chunk.getBlockState(pos).getMapColor(chunk, pos);
				int argb = color.calculateARGBColor(MapColor.Brightness.NORMAL);
				if (argb == 0) {
					continue;
				}
				Integer idx = palette.get(argb);
				if (idx == null) {
					idx = palette.size();
					palette.put(argb, idx);
				}
				cellCx.add(cx);
				cellCz.add(cz);
				cellIdx.add(idx);
			}
		}
		int[] paletteArr = new int[palette.size()];
		for (Map.Entry<Integer, Integer> e : palette.entrySet()) {
			paletteArr[e.getValue()] = e.getKey();
		}
		return new int[][] { toArray(cellCx), toArray(cellCz), toArray(cellIdx), paletteArr };
	}

	/** Sorted cell arrays from a key set (deltas in the encoder assume this order). */
	private static int[][] keyedToSortedArrays(Set<Long> keys, int cap) {
		List<Long> sorted = new ArrayList<>(keys);
		sorted.sort(Comparator.comparingLong(k -> k));
		if (sorted.size() > cap) {
			sorted = sorted.subList(0, cap);
		}
		int[] cx = new int[sorted.size()];
		int[] cz = new int[sorted.size()];
		for (int i = 0; i < sorted.size(); i++) {
			cx[i] = (int) (sorted.get(i) >> 32);
			cz[i] = (int) (sorted.get(i) & 0xFFFFFFFFL);
		}
		return new int[][] { cx, cz };
	}

	private static int[][] pointArrays(List<Point> blocks, int cap) {
		int n = Math.min(blocks.size(), cap);
		int[] x = new int[n];
		int[] z = new int[n];
		for (int i = 0; i < n; i++) {
			x[i] = blocks.get(i).x;
			z[i] = blocks.get(i).z;
		}
		return new int[][] { x, z };
	}

	private static int[][] parseCellList(List<String> texts) {
		if (texts == null) {
			return new int[][] { new int[0], new int[0] };
		}
		List<Integer> cx = new ArrayList<>();
		List<Integer> cz = new ArrayList<>();
		for (String text : texts) {
			int comma = text.indexOf(',');
			if (comma <= 0) {
				continue;
			}
			try {
				cx.add(Integer.parseInt(text.substring(0, comma).trim()));
				cz.add(Integer.parseInt(text.substring(comma + 1).trim()));
			} catch (NumberFormatException ignored) {
				// Skip malformed entries.
			}
		}
		return new int[][] { toArray(cx), toArray(cz) };
	}

	private static int[] toArray(List<Integer> values) {
		int[] out = new int[values.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = values.get(i);
		}
		return out;
	}

	/** All built chunk cells in this dimension: cells recorded during builds, plus finished lines from old saves. */
	private static void collectBuiltCells(RailStore.State state, String dimension, List<Integer> bx, List<Integer> bz) {
		Set<Long> seen = new HashSet<>();
		for (RailStore.LineData each : state.lines) {
			if (!each.dimension.isEmpty() && !each.dimension.equals(dimension)) {
				continue;
			}
			boolean any = false;
			if (each.built != null) {
				for (String text : each.built) {
					int comma = text.indexOf(',');
					if (comma <= 0) {
						continue;
					}
					try {
						int cx = Integer.parseInt(text.substring(0, comma).trim());
						int cz = Integer.parseInt(text.substring(comma + 1).trim());
						any = true;
						if (seen.add(RailStore.cellKey(cx, cz))) {
							bx.add(cx);
							bz.add(cz);
						}
					} catch (NumberFormatException ignored) {
						// Skip malformed entries.
					}
				}
			}
			// Old saves did not store built cells: a finished line means its whole route is built.
			if (!any && "DONE".equals(each.status) && each.corners != null && each.corners.size() >= 2) {
				addRouteCells(each.corners, seen, bx, bz);
			}
		}
	}

	private static void addRouteCells(List<Point> corners, Set<Long> seen, List<Integer> bx, List<Integer> bz) {
		try {
			for (Point p : Geometry.blocks(corners)) {
				addCell(p, seen, bx, bz);
			}
			List<Point> left = Geometry.offsetLeft(corners, LinePlan.TRACK_GAP);
			if (left.size() >= 2) {
				for (Point p : Geometry.blocks(left)) {
					addCell(p, seen, bx, bz);
				}
			}
		} catch (RuntimeException e) {
			System.err.println("[twinrail] 旧存档线路展开失败，跳过已建格推断: " + e);
		}
	}

	private static void addCell(Point p, Set<Long> seen, List<Integer> bx, List<Integer> bz) {
		int cx = AStarPlanner.cell(p.x);
		int cz = AStarPlanner.cell(p.z);
		if (seen.add(RailStore.cellKey(cx, cz))) {
			bx.add(cx);
			bz.add(cz);
		}
	}

	public static void handle(MapStatePayload payload, IPayloadContext context) {
		context.enqueueWork(() -> ClientHooks.acceptState(payload));
	}
}
