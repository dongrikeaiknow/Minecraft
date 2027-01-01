package net.twinrail.network;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
		int[] switchBx, int[] switchBz) implements CustomPacketPayload {
	public static final Type<MapStatePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("twinrail", "map_state"));
	public static final StreamCodec<RegistryFriendlyByteBuf, MapStatePayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, MapStatePayload p) -> p.encode(buf), MapStatePayload::decode);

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
	}

	private static void writeCells(RegistryFriendlyByteBuf buf, int[] cx, int[] cz) {
		buf.writeVarInt(cx.length);
		for (int i = 0; i < cx.length; i++) {
			buf.writeInt(cx[i]);
			buf.writeInt(cz[i]);
		}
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
		return new MapStatePayload(name, dimension, status, summary, materials, message, messageOk, hasStart,
				startCx, startCz, hasEnd, endCx, endCz, playerCx, playerCz, lineIndex, lineCount, hasCornerA, cornerACx,
				cornerACz, corners[0], corners[1], forbidden[0], forbidden[1], built[0], built[1],
				switchRuns[0], switchRuns[1]);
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
		List<Integer> fx = new ArrayList<>();
		List<Integer> fz = new ArrayList<>();
		if (line.forbidden != null) {
			for (String text : line.forbidden) {
				int comma = text.indexOf(',');
				if (comma <= 0) {
					continue;
				}
				try {
					fx.add(Integer.parseInt(text.substring(0, comma).trim()));
					fz.add(Integer.parseInt(text.substring(comma + 1).trim()));
				} catch (NumberFormatException ignored) {
					// Skip malformed entries.
				}
			}
		}
		int[] fcx = new int[fx.size()];
		int[] fcz = new int[fz.size()];
		for (int i = 0; i < fx.size(); i++) {
			fcx[i] = fx.get(i);
			fcz[i] = fz.get(i);
		}
		String dimension = line.dimension;
		if (dimension.isEmpty()) {
			dimension = player.level().dimension().identifier().toString();
		}
		List<Integer> bx = new ArrayList<>();
		List<Integer> bz = new ArrayList<>();
		collectBuiltCells(state, dimension, bx, bz);
		int[] bcx = new int[bx.size()];
		int[] bcz = new int[bz.size()];
		for (int i = 0; i < bx.size(); i++) {
			bcx[i] = bx.get(i);
			bcz[i] = bz.get(i);
		}
		int scx = line.hasStart ? AStarPlanner.cell(line.startX) : 0;
		int scz = line.hasStart ? AStarPlanner.cell(line.startZ) : 0;
		int ecx = line.hasEnd ? AStarPlanner.cell(line.endX) : 0;
		int ecz = line.hasEnd ? AStarPlanner.cell(line.endZ) : 0;
		int[] a = RailActions.cornerA(player);
		boolean hasCornerA = a != null;
		// Switch-friendly runs: straight, level, ground-level stretches of the forward line (v3 preview).
		List<Integer> swx = new ArrayList<>();
		List<Integer> swz = new ArrayList<>();
		ServerLevel level = player.level();
		if (line.corners.size() >= 2 && level.dimension().identifier().toString().equals(dimension)) {
			LinePlan plan = LinePlan.compute(line.corners, new McTerrain(level));
			if (plan != null) {
				for (Point p : plan.switchRunBlocks(12)) {
					if (swx.size() >= 4000) {
						break;
					}
					swx.add(p.x);
					swz.add(p.z);
				}
			}
		}
		int[] sBx = new int[swx.size()];
		int[] sBz = new int[swz.size()];
		for (int i = 0; i < sBx.length; i++) {
			sBx[i] = swx.get(i);
			sBz[i] = swz.get(i);
		}
		MapStatePayload payload = new MapStatePayload(line.name, dimension, line.status, line.summary,
				line.materials, message == null ? "" : message, ok, line.hasStart, scx, scz, line.hasEnd, ecx,
				ecz, AStarPlanner.cell(player.getBlockX()), AStarPlanner.cell(player.getBlockZ()), state.active,
				state.lines.size(), hasCornerA, hasCornerA ? a[0] : 0, hasCornerA ? a[1] : 0, cx, cz, fcx, fcz,
				bcx, bcz, sBx, sBz);
		PacketDistributor.sendToPlayer(player, payload);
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
		for (Point p : Geometry.blocks(corners)) {
			addCell(p, seen, bx, bz);
		}
		List<Point> left = Geometry.offsetLeft(corners, LinePlan.TRACK_GAP);
		if (left.size() >= 2) {
			for (Point p : Geometry.blocks(left)) {
				addCell(p, seen, bx, bz);
			}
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
