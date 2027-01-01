package net.twinrail.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.twinrail.service.RailActions;

/** New name for the active line typed into the map screen's rename box. */
public record LineRenamePayload(String name) implements CustomPacketPayload {
	public static final Type<LineRenamePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("twinrail", "line_rename"));
	public static final StreamCodec<RegistryFriendlyByteBuf, LineRenamePayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, LineRenamePayload p) -> buf.writeUtf(p.name(), 48),
			buf -> new LineRenamePayload(buf.readUtf(48)));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(LineRenamePayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			RailActions.Result result = RailActions.lineRename(player.level().getServer(), payload.name());
			MapStatePayload.send(player, result.message(), result.ok());
		});
	}
}
