package net.mintbound.net;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.mintbound.econ.Economy;

/**
 * S2C：打开溶解器/重构台界面时，服务端一次性下发完整价目表。
 * 客户端把最新一份存在静态字段里，界面渲染时读取。
 */
public record PriceListPayload(List<Entry> entries) implements CustomPacketPayload {
	public static final Type<PriceListPayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("mintbound", "price_list"));

	public record Entry(String id, int valueMilli, int buyMilli, int sellMilli) {
	}

	public static final StreamCodec<RegistryFriendlyByteBuf, PriceListPayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, PriceListPayload p) -> {
				buf.writeVarInt(p.entries().size());
				for (Entry e : p.entries()) {
					buf.writeUtf(e.id(), 128);
					buf.writeVarInt(e.valueMilli());
					buf.writeVarInt(e.buyMilli());
					buf.writeVarInt(e.sellMilli());
				}
			},
			buf -> {
				int count = buf.readVarInt();
				List<Entry> entries = new ArrayList<>(count);
				for (int i = 0; i < count; i++) {
					entries.add(new Entry(buf.readUtf(128), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));
				}
				return new PriceListPayload(entries);
			});

	/** 客户端缓存的最新价目表。 */
	public static List<Entry> LAST = List.of();
	public static Map<String, Entry> LAST_MAP = Map.of();

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(PriceListPayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			LAST = payload.entries();
			Map<String, Entry> map = new HashMap<>();
			for (Entry e : payload.entries()) {
				map.put(e.id(), e);
			}
			LAST_MAP = map;
		});
	}

	public static void send(ServerPlayer player, List<Economy.Entry> entries) {
		List<Entry> copy = new ArrayList<>(entries.size());
		for (Economy.Entry e : entries) {
			copy.add(new Entry(e.id(), e.valueMilli(), e.buyMilli(), e.sellMilli()));
		}
		PacketDistributor.sendToPlayer(player, new PriceListPayload(copy));
	}
}
