package net.twinrail.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.twinrail.service.RailActions;

/** Saves the four component block ids of the active line from the map's style panel. */
public record StylePayload(String base, String fence, String lamp, String pillar) implements CustomPacketPayload {
	public static final Type<StylePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("twinrail", "style"));
	public static final StreamCodec<RegistryFriendlyByteBuf, StylePayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, StylePayload p) -> {
				buf.writeUtf(p.base == null ? "" : p.base);
				buf.writeUtf(p.fence == null ? "" : p.fence);
				buf.writeUtf(p.lamp == null ? "" : p.lamp);
				buf.writeUtf(p.pillar == null ? "" : p.pillar);
			},
			buf -> new StylePayload(buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readUtf()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(StylePayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			MinecraftServer server = player.level().getServer();
			RailActions.Result result = RailActions.setStyles(server, payload.base, payload.fence, payload.lamp,
					payload.pillar);
			MapStatePayload.send(player, result.message(), result.ok());
		});
	}
}
