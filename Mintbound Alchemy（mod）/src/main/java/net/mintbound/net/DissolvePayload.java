package net.mintbound.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.mintbound.menu.DissolverMenu;
import net.mintbound.econ.Economy;

/** C2S：溶解器界面点「溶解 1 个 / 溶解全部」。 */
public record DissolvePayload(boolean all) implements CustomPacketPayload {
	public static final Type<DissolvePayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("mintbound", "dissolve"));
	public static final StreamCodec<RegistryFriendlyByteBuf, DissolvePayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, DissolvePayload p) -> buf.writeBoolean(p.all()),
			buf -> new DissolvePayload(buf.readBoolean()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(DissolvePayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			if (!(player.containerMenu instanceof DissolverMenu menu)) {
				return;
			}
			ItemStack held = menu.inputStack();
			Economy.TradeResult result = Economy.dissolve(player, held, payload.all());
			player.sendOverlayMessage(Component.literal(result.message()));
			menu.broadcastChanges();
		});
	}
}
