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
import net.mintbound.econ.Taxonomy;

/**
 * S2C：打开重构台/钱庄界面时，服务端一次性下发完整价目表与分类树。
 * 客户端把最新一份存在静态字段里，界面渲染时读取。
 */
public record PriceListPayload(List<Entry> entries, List<TaxGroup> groups) implements CustomPacketPayload {
	public static final Type<PriceListPayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("mintbound", "price_list"));

	/** 商品条目（铢）：valueZhu 价值、buyZhu 买入价。 */
	public record Entry(String id, int valueZhu, int buyZhu) {
	}

	public record TaxCat(String key, List<String> items) {
	}

	public record TaxGroup(String key, List<TaxCat> cats) {
	}

	public static final StreamCodec<RegistryFriendlyByteBuf, PriceListPayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, PriceListPayload p) -> {
				buf.writeVarInt(p.entries().size());
				for (Entry e : p.entries()) {
					buf.writeUtf(e.id(), 128);
					buf.writeVarInt(e.valueZhu());
					buf.writeVarInt(e.buyZhu());
				}
				buf.writeVarInt(p.groups().size());
				for (TaxGroup g : p.groups()) {
					buf.writeUtf(g.key(), 64);
					buf.writeVarInt(g.cats().size());
					for (TaxCat c : g.cats()) {
						buf.writeUtf(c.key(), 128);
						buf.writeVarInt(c.items().size());
						for (String id : c.items()) {
							buf.writeUtf(id, 128);
						}
					}
				}
			},
			buf -> {
				int count = buf.readVarInt();
				List<Entry> entries = new ArrayList<>(count);
				for (int i = 0; i < count; i++) {
					entries.add(new Entry(buf.readUtf(128), buf.readVarInt(), buf.readVarInt()));
				}
				int gc = buf.readVarInt();
				List<TaxGroup> groups = new ArrayList<>(gc);
				for (int gi = 0; gi < gc; gi++) {
					String gk = buf.readUtf(64);
					int cc = buf.readVarInt();
					List<TaxCat> cats = new ArrayList<>(cc);
					for (int ci = 0; ci < cc; ci++) {
						String ck = buf.readUtf(128);
						int ic = buf.readVarInt();
						List<String> items = new ArrayList<>(ic);
						for (int ii = 0; ii < ic; ii++) {
							items.add(buf.readUtf(128));
						}
						cats.add(new TaxCat(ck, List.copyOf(items)));
					}
					groups.add(new TaxGroup(gk, List.copyOf(cats)));
				}
				return new PriceListPayload(List.copyOf(entries), List.copyOf(groups));
			});

	/** 客户端缓存的最新价目表。 */
	public static List<Entry> LAST = List.of();
	public static Map<String, Entry> LAST_MAP = Map.of();
	public static List<TaxGroup> GROUPS = List.of();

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
			GROUPS = payload.groups();
			// 若界面已打开，立即刷新（价目表晚于界面打开到达时避免空格子）
			var gui = net.minecraft.client.Minecraft.getInstance().gui;
			if (gui != null && gui.screen() instanceof PriceListRefreshable r) {
				r.refreshPriceData();
			}
		});
	}

	/** 已打开的价目界面实现此接口，收包后即时刷新。 */
	public interface PriceListRefreshable {
		void refreshPriceData();
	}

	public static void send(ServerPlayer player, List<Economy.Entry> entries) {
		List<Entry> copy = new ArrayList<>(entries.size());
		for (Economy.Entry e : entries) {
			copy.add(new Entry(e.id(), e.valueZhu(), e.buyZhu()));
		}
		List<TaxGroup> groups = new ArrayList<>();
		for (Taxonomy.Group g : Taxonomy.get().groups()) {
			List<TaxCat> cats = new ArrayList<>(g.cats.size());
			for (Taxonomy.Cat c : g.cats) {
				cats.add(new TaxCat(c.key, List.copyOf(c.items)));
			}
			groups.add(new TaxGroup(g.key, List.copyOf(cats)));
		}
		PacketDistributor.sendToPlayer(player, new PriceListPayload(List.copyOf(copy), List.copyOf(groups)));
		net.mintbound.MintboundAlchemy.LOGGER.info("[mintbound] 下发价目表：{} 件商品，{} 个一级分类（{}）",
				copy.size(), groups.size(), player.getName().getString());
	}
}
