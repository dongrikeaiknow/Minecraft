package net.mintbound.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.mintbound.econ.Economy;

/** C2S：重构台界面点「买 1 / 买 8 / 买 64」，或 /mint buy 命令。 */
public record BuyPayload(String itemId, int count) implements CustomPacketPayload {
	public static final Type<BuyPayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("mintbound", "buy"));
	public static final StreamCodec<RegistryFriendlyByteBuf, BuyPayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, BuyPayload p) -> {
				buf.writeUtf(p.itemId(), 160);
				buf.writeVarInt(p.count());
			},
			buf -> new BuyPayload(buf.readUtf(160), buf.readVarInt()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(BuyPayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			Economy.TradeResult result = Economy.buy(player, payload.itemId(), payload.count());
			player.sendOverlayMessage(Component.literal(result.message()));
			// 重构台/钱庄是 0 槽菜单，containerMenu 没有槽可同步；
			// 背包变更必须广播 inventoryMenu（持有全部背包槽位），否则要等关界面才刷新。
			player.inventoryMenu.broadcastChanges();
			if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
				player.containerMenu.broadcastChanges();
			}
		});
	}
}
