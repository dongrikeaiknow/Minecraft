package net.twinrail.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.twinrail.service.RailActions;

/** Rectangle selection on the map: marks (or erases) every 16x16 cell between two corner cells. */
public record MapRectPayload(int mode, int ax, int az, int bx, int bz) implements CustomPacketPayload {
	/** Toggle forbidden cells in the rectangle. */
	public static final int FORBID = 0;

	public static final Type<MapRectPayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("twinrail", "map_rect"));
	public static final StreamCodec<RegistryFriendlyByteBuf, MapRectPayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, MapRectPayload p) -> {
				buf.writeVarInt(p.mode);
				buf.writeInt(p.ax);
				buf.writeInt(p.az);
				buf.writeInt(p.bx);
				buf.writeInt(p.bz);
			},
			buf -> new MapRectPayload(buf.readVarInt(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(MapRectPayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			MinecraftServer server = player.level().getServer();
			RailActions.Result result = switch (payload.mode) {
				default -> RailActions.toggleRect(server, player.level(), payload.ax, payload.az, payload.bx,
						payload.bz);
			};
			MapStatePayload.send(player, result.message(), result.ok());
		});
	}
}
