package net.twinrail.network;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.twinrail.TwinRail;
import net.twinrail.client.ClientHooks;
import net.twinrail.data.RailStore;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.plan.Point;

/** Snapshot of the active line sent to the map screen: status, points, corners and forbidden cells. */
public record MapStatePayload(String name, String status, String summary, String materials, String message,
		boolean messageOk, boolean hasStart, int startCx, int startCz, boolean hasEnd, int endCx, int endCz,
		int playerCx, int playerCz, int[] cornerX, int[] cornerZ, int[] forbidCx, int[] forbidCz)
		implements CustomPacketPayload {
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
		buf.writeVarInt(cornerX.length);
		for (int i = 0; i < cornerX.length; i++) {
			buf.writeInt(cornerX[i]);
			buf.writeInt(cornerZ[i]);
		}
		buf.writeVarInt(forbidCx.length);
		for (int i = 0; i < forbidCx.length; i++) {
			buf.writeInt(forbidCx[i]);
			buf.writeInt(forbidCz[i]);
		}
	}

	private static MapStatePayload decode(RegistryFriendlyByteBuf buf) {
		String name = buf.readUtf();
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
		int cornerCount = buf.readVarInt();
		int[] cx = new int[cornerCount];
		int[] cz = new int[cornerCount];
		for (int i = 0; i < cornerCount; i++) {
			cx[i] = buf.readInt();
			cz[i] = buf.readInt();
		}
		int forbidCount = buf.readVarInt();
		int[] fx = new int[forbidCount];
		int[] fz = new int[forbidCount];
		for (int i = 0; i < forbidCount; i++) {
			fx[i] = buf.readInt();
			fz[i] = buf.readInt();
		}
		return new MapStatePayload(name, status, summary, materials, message, messageOk, hasStart, startCx, startCz,
				hasEnd, endCx, endCz, playerCx, playerCz, cx, cz, fx, fz);
	}

	private static String nonNull(String s) {
		return s == null ? "" : s;
	}

	/** Sends the current active line to one player, with an optional feedback message. */
	public static void send(ServerPlayer player, String message, boolean ok) {
		MinecraftServer server = player.level().getServer();
		RailStore.LineData line = TwinRail.state(server).activeLine();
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
		int scx = line.hasStart ? AStarPlanner.cell(line.startX) : 0;
		int scz = line.hasStart ? AStarPlanner.cell(line.startZ) : 0;
		int ecx = line.hasEnd ? AStarPlanner.cell(line.endX) : 0;
		int ecz = line.hasEnd ? AStarPlanner.cell(line.endZ) : 0;
		MapStatePayload payload = new MapStatePayload(line.name, line.status, line.summary, line.materials,
				message == null ? "" : message, ok, line.hasStart, scx, scz, line.hasEnd, ecx, ecz,
				AStarPlanner.cell(player.getBlockX()), AStarPlanner.cell(player.getBlockZ()), cx, cz, fcx, fcz);
		PacketDistributor.sendToPlayer(player, payload);
	}

	public static void handle(MapStatePayload payload, IPayloadContext context) {
		context.enqueueWork(() -> ClientHooks.acceptState(payload));
	}
}
