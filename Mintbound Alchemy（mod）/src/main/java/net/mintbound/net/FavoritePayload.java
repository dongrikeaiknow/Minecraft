package net.mintbound.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.mintbound.econ.Economy;

/** C2S：重构台里右键物品 / 分类，切换收藏（item:<id> 或 cat:<分类key>）。 */
public record FavoritePayload(String key) implements CustomPacketPayload {
	public static final Type<FavoritePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("mintbound", "favorite"));
	public static final StreamCodec<RegistryFriendlyByteBuf, FavoritePayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, FavoritePayload p) -> buf.writeUtf(p.key(), 160),
			buf -> new FavoritePayload(buf.readUtf(160)));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(FavoritePayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			String msg = Economy.toggleFavorite(player, payload.key());
			player.sendOverlayMessage(Component.literal(msg));
		});
	}
}
