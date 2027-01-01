package net.mintbound.econ;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.mintbound.MintboundAlchemy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 非等价经济核心：白名单价值表、铸币映射、损耗与买入差价、货币找零。
 * 配置存于 <存档>/mintbound/config.json，服务端权威，首次启动写入默认值。
 */
public final class Economy {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static Config config;
	private static Path configPath;

	private Economy() {
	}

	public static final class MintEntry {
		public String coin = "copper";
		public int count = 4;

		public MintEntry() {
		}

		public MintEntry(String coin, int count) {
			this.coin = coin;
			this.count = count;
		}
	}

	public static final class Config {
		public double lossRate = 0.15;
		public double buyPremium = 0.15;
		public LinkedHashMap<String, Integer> coinFace = defaultCoinFace();
		public LinkedHashMap<String, Integer> values = defaultValues();
		public LinkedHashMap<String, MintEntry> minting = defaultMinting();

		public static LinkedHashMap<String, Integer> defaultCoinFace() {
			LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
			map.put("copper", 1);
			map.put("iron", 8);
			map.put("diamond", 64);
			return map;
		}

		public static LinkedHashMap<String, Integer> defaultValues() {
			LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
			map.put("minecraft:raw_copper", 2);
			map.put("minecraft:copper_ingot", 4);
			map.put("minecraft:raw_iron", 16);
			map.put("minecraft:iron_ingot", 32);
			map.put("minecraft:raw_gold", 12);
			map.put("minecraft:gold_ingot", 24);
			map.put("minecraft:diamond", 128);
			map.put("minecraft:emerald", 32);
			map.put("minecraft:coal", 2);
			map.put("minecraft:lapis_lazuli", 8);
			map.put("minecraft:quartz", 8);
			map.put("minecraft:amethyst_shard", 8);
			return map;
		}

		public static LinkedHashMap<String, MintEntry> defaultMinting() {
			LinkedHashMap<String, MintEntry> map = new LinkedHashMap<>();
			map.put("minecraft:copper_ingot", new MintEntry("copper", 4));
			map.put("minecraft:iron_ingot", new MintEntry("iron", 4));
			map.put("minecraft:diamond", new MintEntry("diamond", 2));
			return map;
		}
	}

	public record TradeResult(boolean ok, String message) {
		public static TradeResult ok(String message) {
			return new TradeResult(true, message);
		}

		public static TradeResult fail(String message) {
			return new TradeResult(false, message);
		}
	}

	public static Config get() {
		if (config == null) {
			config = new Config();
		}
		return config;
	}

	public static Path dir(MinecraftServer server) {
		return server.getWorldPath(LevelResource.ROOT).resolve("mintbound");
	}

	public static void load(MinecraftServer server) {
		configPath = dir(server).resolve("config.json");
		Config loaded = new Config();
		if (Files.exists(configPath)) {
			try (var reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
				Config fromDisk = GSON.fromJson(reader, Config.class);
				if (fromDisk != null) {
					loaded = fromDisk;
				}
			} catch (Exception e) {
				System.err.println("[mintbound] 读取 config.json 失败，使用默认配置：" + e);
			}
		} else {
			save(server);
		}
		if (loaded.coinFace == null || loaded.coinFace.isEmpty()) {
			loaded.coinFace = Config.defaultCoinFace();
		}
		if (loaded.values == null) {
			loaded.values = Config.defaultValues();
		}
		if (loaded.minting == null) {
			loaded.minting = Config.defaultMinting();
		}
		if (loaded.lossRate < 0.0 || loaded.lossRate >= 1.0) {
			loaded.lossRate = 0.15;
		}
		if (loaded.buyPremium < 0.0) {
			loaded.buyPremium = 0.15;
		}
		config = loaded;
	}

	public static void save(MinecraftServer server) {
		try {
			Path path = dir(server).resolve("config.json");
			Files.createDirectories(path.getParent());
			Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
			try (var writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
				GSON.toJson(get(), writer);
			}
			Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			System.err.println("[mintbound] 保存 config.json 失败：" + e);
		}
	}

	// ---------- 价值与兑换 ----------

	public static String idOf(Item item) {
		return BuiltInRegistries.ITEM.getKey(item).toString();
	}

	public static int valueOf(Item item) {
		return get().values.getOrDefault(idOf(item), 0);
	}

	public static int sellFor(int value) {
		double loss = get().lossRate;
		return Math.max(1, (int) Math.floor(value * (1.0 - loss)));
	}

	public static int buyCost(int value) {
		return (int) Math.ceil(value * (1.0 + get().buyPremium));
	}

	public static Item coinItem(String coinKey) {
		return switch (coinKey) {
			case "copper" -> MintboundAlchemy.COPPER_COIN.get();
			case "iron" -> MintboundAlchemy.IRON_COIN.get();
			case "diamond" -> MintboundAlchemy.DIAMOND_COIN.get();
			default -> null;
		};
	}

	public static String coinName(String coinKey) {
		return switch (coinKey) {
			case "copper" -> "铜币";
			case "iron" -> "铁币";
			case "diamond" -> "钻石币";
			default -> coinKey;
		};
	}

	private static String coinKeyOf(Item item) {
		for (String key : get().coinFace.keySet()) {
			if (coinItem(key) == item) {
				return key;
			}
		}
		return null;
	}

	private static int faceOf(String coinKey) {
		return get().coinFace.getOrDefault(coinKey, 0);
	}

	/** 把一笔铜单位价值拆成货币物品（大面值优先）。 */
	private static List<ItemStack> coinsFor(int amount) {
		List<ItemStack> out = new ArrayList<>();
		if (amount <= 0) {
			return out;
		}
		List<Map.Entry<String, Integer>> faces = new ArrayList<>(get().coinFace.entrySet());
		faces.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
		for (Map.Entry<String, Integer> entry : faces) {
			Item coin = coinItem(entry.getKey());
			int face = entry.getValue();
			if (coin == null || face <= 0 || amount < face) {
				continue;
			}
			int count = amount / face;
			amount -= count * face;
			if (count > 0) {
				out.add(new ItemStack(coin, count));
			}
		}
		if (amount > 0) {
			// 面值不全为 1 时兜底：剩余补最小面值币
			Item smallest = coinItem(faces.getLast().getKey());
			if (smallest != null) {
				out.add(new ItemStack(smallest, amount));
			}
		}
		return out;
	}

	private static void giveValue(Player player, int amount) {
		for (ItemStack coin : coinsFor(amount)) {
			give(player, coin);
		}
	}

	private static void give(Player player, ItemStack stack) {
		if (!player.addItem(stack)) {
			player.drop(stack, false, Prediction.SERVER_ONLY);
		}
	}

	// ---------- 背包余额与扣款 ----------

	public record CoinHolding(String coinKey, int count, int face) {
	}

	public static List<CoinHolding> holdings(Player player) {
		LinkedHashMap<String, int[]> byKey = new LinkedHashMap<>();
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			String key = coinKeyOf(stack.getItem());
			if (key == null) {
				continue;
			}
			int[] slot = byKey.computeIfAbsent(key, k -> new int[1]);
			slot[0] += stack.getCount();
		}
		List<CoinHolding> out = new ArrayList<>();
		for (Map.Entry<String, int[]> entry : byKey.entrySet()) {
			out.add(new CoinHolding(entry.getKey(), entry.getValue()[0], faceOf(entry.getKey())));
		}
		return out;
	}

	public static int totalValue(Player player) {
		int total = 0;
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			String key = coinKeyOf(stack.getItem());
			if (key != null) {
				total += faceOf(key) * stack.getCount();
			}
		}
		return total;
	}

	private record Held(int slot, int face, ItemStack stack) {
	}

	/** 从背包扣一笔铜单位（大面值先扣，多付部分自动找零）。 */
	public static boolean takeCoins(Player player, int cost) {
		if (cost <= 0) {
			return true;
		}
		Inventory inv = player.getInventory();
		List<Held> held = new ArrayList<>();
		int total = 0;
		var items = inv.getNonEquipmentItems();
		for (int i = 0; i < items.size(); i++) {
			ItemStack stack = items.get(i);
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			String key = coinKeyOf(stack.getItem());
			if (key == null) {
				continue;
			}
			int face = faceOf(key);
			if (face <= 0) {
				continue;
			}
			held.add(new Held(i, face, stack));
			total += face * stack.getCount();
		}
		if (total < cost) {
			return false;
		}
		held.sort(Comparator.comparingInt(Held::face).reversed());
		int remaining = cost;
		int taken = 0;
		for (Held h : held) {
			if (remaining <= 0) {
				break;
			}
			int take = Math.min(h.stack().getCount(), (remaining + h.face() - 1) / h.face());
			remaining -= take * h.face();
			taken += take * h.face();
			int left = h.stack().getCount() - take;
			if (left <= 0) {
				inv.setItem(h.slot(), ItemStack.EMPTY);
			} else {
				h.stack().setCount(left);
			}
		}
		int change = taken - cost;
		if (change > 0) {
			giveValue(player, change);
		}
		return true;
	}

	// ---------- 三个入口 ----------

	public static TradeResult mintOne(Player player, ItemStack held) {
		MintEntry entry = get().minting.get(idOf(held.getItem()));
		if (entry == null) {
			return TradeResult.fail("铸币台不收这个物品");
		}
		if (held.getCount() < 1) {
			return TradeResult.fail("手里没有可铸币的物品");
		}
		held.shrink(1);
		Item coin = coinItem(entry.coin);
		if (coin == null) {
			return TradeResult.fail("配置里的货币类型不存在：" + entry.coin);
		}
		give(player, new ItemStack(coin, entry.count));
		return TradeResult.ok("铸出 " + entry.count + " 枚" + coinName(entry.coin));
	}

	public static TradeResult dissolve(Player player, ItemStack held, boolean all) {
		int value = valueOf(held.getItem());
		if (value <= 0) {
			return TradeResult.fail("溶解器不收这个物品（不在白名单）");
		}
		int count = all ? held.getCount() : 1;
		int total = sellFor(value) * count;
		held.shrink(count);
		giveValue(player, total);
		return TradeResult.ok("溶解 " + count + " 个，得 " + total + " 铜（含 " + lossPercent() + " 损耗）");
	}

	public static TradeResult buy(Player player, int index, int count) {
		List<Map.Entry<String, Integer>> list = new ArrayList<>(get().values.entrySet());
		if (index < 1 || index > list.size()) {
			return TradeResult.fail("序号超出范围，用 /mint list 查看价目表");
		}
		Map.Entry<String, Integer> entry = list.get(index - 1);
		Item target = BuiltInRegistries.ITEM.getValue(Identifier.parse(entry.getKey()));
		if (target == Items.AIR) {
			return TradeResult.fail("价值表里的物品不存在：" + entry.getKey());
		}
		int unit = buyCost(entry.getValue());
		int cost = unit * count;
		if (!takeCoins(player, cost)) {
			return TradeResult.fail("铸币不够：需要 " + cost + " 铜，你现有 " + totalValue(player) + " 铜");
		}
		ItemStack out = new ItemStack(target, count);
		give(player, out);
		return TradeResult.ok("购入 " + count + " × " + entry.getKey().substring(entry.getKey().indexOf(':') + 1)
				+ "，花了 " + cost + " 铜（买入价 " + unit + "/个）");
	}

	// ---------- 提示文本 ----------

	public static String lossPercent() {
		return Math.round(get().lossRate * 100.0) + "%";
	}

	public static String premiumPercent() {
		return Math.round(get().buyPremium * 100.0) + "%";
	}

	public static String balanceText(Player player) {
		List<CoinHolding> held = holdings(player);
		if (held.isEmpty()) {
			return "你身上没有任何铸币。白名单物品可在溶解器换成铜币。";
		}
		StringBuilder sb = new StringBuilder();
		int total = 0;
		for (CoinHolding h : held) {
			if (!sb.isEmpty()) {
				sb.append(" · ");
			}
			sb.append(coinName(h.coinKey())).append("×").append(h.count())
					.append("（").append(h.face() * h.count()).append("铜）");
			total += h.face() * h.count();
		}
		sb.append("，合计 ").append(total).append(" 铜");
		return sb.toString();
	}

	public static void sendPriceList(Player player) {
		player.sendSystemMessage(Component.literal(
				"§6[铸币炼金] 价目表（买入价 = 价值 + " + premiumPercent() + "；卖出有 " + lossPercent() + " 损耗）"));
		int index = 1;
		for (Map.Entry<String, Integer> entry : get().values.entrySet()) {
			Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(entry.getKey()));
			if (item == Items.AIR) {
				continue;
			}
			player.sendSystemMessage(Component.literal(index + ". ")
					.append(Component.translatable(item.getDescriptionId()))
					.append(Component.literal("  价值 " + entry.getValue() + "铜 → 买入 " + buyCost(entry.getValue()) + "铜/个")));
			index++;
		}
		player.sendSystemMessage(Component.literal("购买：/mint buy <序号> [数量]；余额：/mint balance"));
	}
}
