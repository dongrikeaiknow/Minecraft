package net.mintbound.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.mintbound.econ.Economy;

/** C2S：钱庄界面点货币兑换（铜锭 ↕ 铁锭 ↕ 钻石 ↕ 钻石块，平价）。 */
public record ExchangePayload(String fromId, String toId) implements CustomPacketPayload {
	public static final Type<ExchangePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("mintbound", "exchange"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ExchangePayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, ExchangePayload p) -> {
				buf.writeUtf(p.fromId(), 64);
				buf.writeUtf(p.toId(), 64);
			},
			buf -> new ExchangePayload(buf.readUtf(64), buf.readUtf(64)));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(ExchangePayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			Economy.TradeResult result = Economy.exchange(player, payload.fromId(), payload.toId());
			player.sendOverlayMessage(Component.literal(result.message()));
			// 同 BuyPayload：0 槽菜单没有槽可同步，背包变更广播 inventoryMenu。
			player.inventoryMenu.broadcastChanges();
			if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
				player.containerMenu.broadcastChanges();
			}
		});
	}
}
