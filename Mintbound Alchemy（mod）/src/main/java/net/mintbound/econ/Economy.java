package net.mintbound.econ;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.minecraft.core.Holder;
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
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SingleItemRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 非等价经济核心：基础原料表 + 服务端配方推导全物品定价、损耗与买入差价、货币找零。
 * 直接用原版铜锭/铁锭/钻石当货币（面值 1 : 8 : 64），不新增货币物品。
 * 内部计价单位为毫铜（1 铜锭 = {@link #MILLI} 毫铜），支持比 1 铜锭便宜的物品。
 * 配置存于 <存档>/mintbound/config.json，服务端权威，首次启动写入默认值。
 */
public final class Economy {
	/** 内部最小计价单位：1 铜锭 = 1000 毫铜。 */
	public static final int MILLI = 1000;

	/**
	 * 货币等价物：铜 / 铁 / 钻石的粒、锭、块。价值单位为 1/9 铜锭（1 铜粒 = 1 份）。
	 * 按面值 1:1 回收，无损耗、无加价：9 份 = 1 铜锭。
	 * 铜：粒 1 / 锭 9 / 块 81；铁：粒 8 / 锭 72 / 块 648；钻石：1 颗 576 / 块 5184。
	 */
	private static final Map<String, Integer> EQUIV_UNITS = defaultEquivUnits();

	private static Map<String, Integer> defaultEquivUnits() {
		Map<String, Integer> map = new LinkedHashMap<>();
		map.put("minecraft:copper_nugget", 1);
		map.put("minecraft:copper_ingot", 9);
		map.put("minecraft:copper_block", 81);
		map.put("minecraft:iron_nugget", 8);
		map.put("minecraft:iron_ingot", 72);
		map.put("minecraft:iron_block", 648);
		map.put("minecraft:diamond", 576);
		map.put("minecraft:diamond_block", 5184);
		return Map.copyOf(map);
	}

	/** 是否为货币等价物（货币及其粒/块）。 */
	public static boolean isEquiv(String id) {
		return EQUIV_UNITS.containsKey(id);
	}

	/** 货币等价物的份数（1 份 = 1/9 铜锭）；非等价物返回 0。 */
	public static int equivUnits(String id) {
		return EQUIV_UNITS.getOrDefault(id, 0);
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static Config config;
	private static Path configPath;

	/** 配方推导出的全物品价格：物品 id → 价值（毫铜）。 */
	private static Map<String, Integer> priceMilli = new LinkedHashMap<>();
	/** 打包好的价目表（按价值升序），打开 GUI 时下发给客户端。 */
	private static List<Entry> priceList = List.of();

	private Economy() {
	}

	public static final class Config {
		public double lossRate = 0.15;
		public double buyPremium = 0.15;
		public LinkedHashMap<String, Integer> coinFace = defaultCoinFace();
		/** 基础材料锚定价（铜锭单位，允许小数，如 0.001=不可卖的可再生方块），其余物品价值由配方推导。 */
		public LinkedHashMap<String, Double> values = defaultValues();

		public static LinkedHashMap<String, Integer> defaultCoinFace() {
			LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
			map.put("minecraft:copper_ingot", 1);
			map.put("minecraft:iron_ingot", 8);
			map.put("minecraft:diamond", 64);
			return map;
		}

		public static LinkedHashMap<String, Double> defaultValues() {
			LinkedHashMap<String, Double> map = new LinkedHashMap<>();
			// 矿物锚定
			map.put("minecraft:raw_copper", 1.0);
			map.put("minecraft:copper_ingot", 1.0);
			map.put("minecraft:raw_iron", 8.0);
			map.put("minecraft:iron_ingot", 8.0);
			map.put("minecraft:raw_gold", 6.0);
			map.put("minecraft:gold_ingot", 6.0);
			map.put("minecraft:diamond", 64.0);
			map.put("minecraft:emerald", 8.0);
			map.put("minecraft:coal", 1.0);
			map.put("minecraft:redstone", 0.25);
			map.put("minecraft:lapis_lazuli", 2.0);
			map.put("minecraft:quartz", 2.0);
			map.put("minecraft:amethyst_shard", 2.0);
			// 可无限再生/刷取机易产：0.001 铜 → 卖价 0（不可卖），买价仍可批量购买
			map.put("minecraft:cobblestone", 0.001);
			map.put("minecraft:dirt", 0.001);
			map.put("minecraft:sand", 0.001);
			map.put("minecraft:red_sand", 0.001);
			map.put("minecraft:gravel", 0.001);
			map.put("minecraft:netherrack", 0.001);
			map.put("minecraft:basalt", 0.001);
			map.put("minecraft:end_stone", 0.01);
			map.put("minecraft:stone", 0.001);
			// 原木与去皮原木（打破 stripped_* / 木板循环）
			map.put("minecraft:oak_log", 0.25);
			map.put("minecraft:spruce_log", 0.25);
			map.put("minecraft:birch_log", 0.25);
			map.put("minecraft:jungle_log", 0.25);
			map.put("minecraft:acacia_log", 0.25);
			map.put("minecraft:dark_oak_log", 0.25);
			map.put("minecraft:mangrove_log", 0.25);
			map.put("minecraft:cherry_log", 0.25);
			map.put("minecraft:pale_oak_log", 0.25);
			map.put("minecraft:poplar_log", 0.25);
			map.put("minecraft:crimson_stem", 0.3);
			map.put("minecraft:warped_stem", 0.3);
			map.put("minecraft:mangrove_roots", 0.25);
			map.put("minecraft:stripped_oak_log", 0.3);
			map.put("minecraft:stripped_spruce_log", 0.3);
			map.put("minecraft:stripped_birch_log", 0.3);
			map.put("minecraft:stripped_jungle_log", 0.3);
			map.put("minecraft:stripped_acacia_log", 0.3);
			map.put("minecraft:stripped_dark_oak_log", 0.3);
			map.put("minecraft:stripped_mangrove_log", 0.3);
			map.put("minecraft:stripped_cherry_log", 0.3);
			map.put("minecraft:stripped_pale_oak_log", 0.3);
			map.put("minecraft:stripped_poplar_log", 0.3);
			map.put("minecraft:stripped_crimson_stem", 0.35);
			map.put("minecraft:stripped_warped_stem", 0.35);
			map.put("minecraft:stripped_bamboo_block", 0.06);
			// 植物 / 农作物
			map.put("minecraft:bamboo", 0.04);
			map.put("minecraft:sugar_cane", 0.05);
			map.put("minecraft:cactus", 0.05);
			map.put("minecraft:cactus_flower", 0.05);
			map.put("minecraft:vine", 0.05);
			map.put("minecraft:kelp", 0.02);
			map.put("minecraft:ice", 0.05);
			map.put("minecraft:snowball", 0.02);
			map.put("minecraft:moss_block", 0.1);
			map.put("minecraft:pale_moss_block", 0.1);
			map.put("minecraft:wheat", 0.1);
			map.put("minecraft:potato", 0.1);
			map.put("minecraft:carrot", 0.1);
			map.put("minecraft:beetroot", 0.1);
			map.put("minecraft:pumpkin", 0.2);
			map.put("minecraft:carved_pumpkin", 0.2);
			map.put("minecraft:melon_slice", 0.02);
			map.put("minecraft:apple", 0.2);
			map.put("minecraft:cocoa_beans", 0.2);
			map.put("minecraft:nether_wart", 0.2);
			map.put("minecraft:sea_pickle", 0.2);
			map.put("minecraft:brown_mushroom", 0.1);
			map.put("minecraft:red_mushroom", 0.1);
			map.put("minecraft:shelf_mushroom", 0.15);
			map.put("minecraft:warped_fungus", 0.15);
			map.put("minecraft:allium", 0.05);
			map.put("minecraft:azure_bluet", 0.05);
			map.put("minecraft:blue_orchid", 0.05);
			map.put("minecraft:cornflower", 0.05);
			map.put("minecraft:dandelion", 0.05);
			map.put("minecraft:lilac", 0.05);
			map.put("minecraft:lily_of_the_valley", 0.08);
			map.put("minecraft:orange_tulip", 0.05);
			map.put("minecraft:oxeye_daisy", 0.05);
			map.put("minecraft:peony", 0.05);
			map.put("minecraft:pink_tulip", 0.05);
			map.put("minecraft:red_tulip", 0.05);
			map.put("minecraft:rose_bush", 0.05);
			map.put("minecraft:sunflower", 0.05);
			map.put("minecraft:white_tulip", 0.05);
			map.put("minecraft:pink_petals", 0.05);
			map.put("minecraft:wildflowers", 0.05);
			map.put("minecraft:torchflower", 0.1);
			map.put("minecraft:pitcher_plant", 0.1);
			map.put("minecraft:closed_eyeblossom", 0.05);
			map.put("minecraft:open_eyeblossom", 0.05);
			map.put("minecraft:wither_rose", 0.5);
			// 生物掉落 / 农牧产品
			map.put("minecraft:string", 0.15);
			map.put("minecraft:feather", 0.1);
			map.put("minecraft:bone", 0.1);
			map.put("minecraft:gunpowder", 0.5);
			map.put("minecraft:leather", 0.5);
			map.put("minecraft:rabbit_hide", 0.1);
			map.put("minecraft:ink_sac", 0.2);
			map.put("minecraft:glow_ink_sac", 0.4);
			map.put("minecraft:spider_eye", 0.2);
			map.put("minecraft:honeycomb", 0.2);
			map.put("minecraft:milk_bucket", 0.3);
			map.put("minecraft:beef", 0.2);
			map.put("minecraft:porkchop", 0.2);
			map.put("minecraft:chicken", 0.2);
			map.put("minecraft:mutton", 0.2);
			map.put("minecraft:cod", 0.2);
			map.put("minecraft:salmon", 0.2);
			map.put("minecraft:rabbit", 0.2);
			// 地形与下界/末地材料
			map.put("minecraft:clay_ball", 0.1);
			map.put("minecraft:flint", 0.1);
			map.put("minecraft:calcite", 0.2);
			map.put("minecraft:tuff", 0.05);
			map.put("minecraft:pointed_dripstone", 0.2);
			map.put("minecraft:soul_sand", 0.5);
			map.put("minecraft:wet_sponge", 0.5);
			map.put("minecraft:prismarine_shard", 0.5);
			map.put("minecraft:prismarine_crystals", 0.25);
			map.put("minecraft:blackstone", 0.2);
			map.put("minecraft:obsidian", 2.0);
			map.put("minecraft:crying_obsidian", 4.0);
			map.put("minecraft:glowstone_dust", 0.5);
			map.put("minecraft:cinnabar", 0.5);
			map.put("minecraft:sulfur_spike", 0.2);
			// 稀有掉落
			map.put("minecraft:blaze_rod", 8.0);
			map.put("minecraft:breeze_rod", 8.0);
			map.put("minecraft:ghast_tear", 6.0);
			map.put("minecraft:ender_pearl", 4.0);
			map.put("minecraft:ancient_debris", 32.0);
			map.put("minecraft:echo_shard", 8.0);
			map.put("minecraft:disc_fragment_5", 8.0);
			map.put("minecraft:nether_star", 64.0);
			map.put("minecraft:heart_of_the_sea", 32.0);
			map.put("minecraft:heavy_core", 32.0);
			map.put("minecraft:shulker_shell", 16.0);
			map.put("minecraft:wither_skeleton_skull", 16.0);
			map.put("minecraft:creeper_head", 16.0);
			map.put("minecraft:nautilus_shell", 4.0);
			map.put("minecraft:armadillo_scute", 2.0);
			map.put("minecraft:turtle_scute", 4.0);
			// 混凝土（无固定配方，需手工定价）
			map.put("minecraft:white_concrete", 0.2);
			map.put("minecraft:orange_concrete", 0.2);
			map.put("minecraft:magenta_concrete", 0.2);
			map.put("minecraft:light_blue_concrete", 0.2);
			map.put("minecraft:yellow_concrete", 0.2);
			map.put("minecraft:lime_concrete", 0.2);
			map.put("minecraft:pink_concrete", 0.2);
			map.put("minecraft:gray_concrete", 0.2);
			map.put("minecraft:light_gray_concrete", 0.2);
			map.put("minecraft:cyan_concrete", 0.2);
			map.put("minecraft:purple_concrete", 0.2);
			map.put("minecraft:blue_concrete", 0.2);
			map.put("minecraft:brown_concrete", 0.2);
			map.put("minecraft:green_concrete", 0.2);
			map.put("minecraft:red_concrete", 0.2);
			map.put("minecraft:black_concrete", 0.2);
			return map;
		}
	}

	/** 一条可交易的物品价目（服务端下发用）。 */
	public record Entry(String id, int valueMilli, int buyMilli, int sellMilli) {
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

	// ---------- 全物品定价（服务端配方推导） ----------

	/**
	 * 基于基础原料表与配方图推导全部物品价值。
	 * 规则：可合成物品价值 = 所有配方中「原料价值之和 ÷ 产量」的最小值；
	 * 无定价物品（不可由可定价原料合成，也不在基础表）不可交易。
	 */
	public static void computePrices(MinecraftServer server) {
		Map<String, Integer> best = new LinkedHashMap<>();
		for (Map.Entry<String, Double> e : get().values.entrySet()) {
			if (e.getValue() > 0) {
				best.put(e.getKey(), (int) Math.round(e.getValue() * MILLI));
			}
		}
		// 收集配方候选：结果物品 → [原料毫铜总和, 产量]
		Map<String, List<long[]>> byResult = new HashMap<>();
		for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
			Recipe<?> recipe = holder.value();
			if (recipe.isSpecial()) {
				continue;
			}
			List<Ingredient> ingredients;
			try {
				ingredients = recipe.placementInfo().ingredients();
			} catch (Exception e) {
				continue;
			}
			if (ingredients == null || ingredients.isEmpty()) {
				continue;
			}
			int sum = 0;
			boolean usable = true;
			for (Ingredient ing : ingredients) {
				if (ing == null || ing.isEmpty()) {
					usable = false;
					break;
				}
				int cheapest = Integer.MAX_VALUE;
				for (Holder<Item> itemHolder : ing.items().toList()) {
					int price = best.getOrDefault(idOf(itemHolder.value()), 0);
					if (price > 0) {
						cheapest = Math.min(cheapest, price);
					}
				}
				if (cheapest == Integer.MAX_VALUE) {
					usable = false;
					break;
				}
				sum += cheapest;
			}
			if (!usable || sum <= 0) {
				continue;
			}
			ItemStack result = resultOf(recipe);
			if (result == null || result.isEmpty()) {
				continue;
			}
			byResult.computeIfAbsent(idOf(result.getItem()), k -> new ArrayList<>())
					.add(new long[] { sum, Math.max(1, result.getCount()) });
		}
		// 不动点迭代：每个物品取候选最小值，直到收敛
		for (int round = 0; round < 10; round++) {
			boolean changed = false;
			for (Map.Entry<String, List<long[]>> e : byResult.entrySet()) {
				long min = Long.MAX_VALUE;
				for (long[] candidate : e.getValue()) {
					min = Math.min(min, (candidate[0] + candidate[1] - 1) / candidate[1]);
				}
				if (min <= 0 || min >= Integer.MAX_VALUE) {
					continue;
				}
				int current = best.getOrDefault(e.getKey(), Integer.MAX_VALUE);
				if (min < current) {
					best.put(e.getKey(), (int) min);
					changed = true;
				}
			}
			if (!changed) {
				break;
			}
		}
		// 派生买入/卖出价与排序价目表
		double loss = get().lossRate;
		double premium = get().buyPremium;
		List<Entry> list = new ArrayList<>();
		for (Map.Entry<String, Integer> e : best.entrySet()) {
			if (e.getValue() <= 0 || EQUIV_UNITS.containsKey(e.getKey())) {
				// 货币等价物不进入普通价目表：按面值回收，不损耗、不加价
				continue;
			}
			int sell = (int) Math.floor(e.getValue() * (1.0 - loss));
			int buy = (int) Math.ceil(e.getValue() * (1.0 + premium));
			list.add(new Entry(e.getKey(), e.getValue(), buy, sell));
		}
		list.sort(Comparator.comparingLong(Entry::valueMilli).thenComparing(Entry::id));
		priceMilli = best;
		priceList = List.copyOf(list);
		System.out.println("[mintbound] 全物品定价完成：" + priceList.size() + " 种物品可交易（另有 "
				+ EQUIV_UNITS.size() + " 种货币等价物按面值回收）");
	}

	private static ItemStack resultOf(Recipe<?> recipe) {
		try {
			if (recipe instanceof CraftingRecipe crafting) {
				return crafting.assemble(CraftingInput.EMPTY);
			}
			if (recipe instanceof SingleItemRecipe stonecutter) {
				return stonecutter.assemble(new SingleRecipeInput(ItemStack.EMPTY));
			}
		} catch (Exception ignored) {
			// 个别依赖输入的配方跳过
		}
		return null;
	}

	public static String idOf(Item item) {
		return BuiltInRegistries.ITEM.getKey(item).toString();
	}

	private static Item itemOf(String id) {
		Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(id));
		return item == Items.AIR ? null : item;
	}

	public static int valueMilliOf(String id) {
		return priceMilli.getOrDefault(id, 0);
	}

	public static int buyMilliOf(String id) {
		Entry entry = findEntry(id);
		return entry == null ? 0 : entry.buyMilli();
	}

	public static int sellMilliOf(String id) {
		Entry entry = findEntry(id);
		return entry == null ? 0 : entry.sellMilli();
	}

	public static Entry findEntry(String id) {
		for (Entry entry : priceList) {
			if (entry.id().equals(id)) {
				return entry;
			}
		}
		return null;
	}

	public static List<Entry> priceList() {
		return priceList;
	}

	// ---------- 显示 ----------

	/** 毫铜 → "3铜" / "0.89铜" 文本。 */
	public static String formatMilli(int milli) {
		if (milli % MILLI == 0) {
			return (milli / MILLI) + "铜";
		}
		if (milli < 10) {
			return String.format("%.3f铜", milli / (double) MILLI);
		}
		return String.format("%.2f铜", milli / (double) MILLI);
	}

	/** 余额/成交额用：完整显示到毫铜精度并去掉末尾 0，如 63.998铜、64铜、0.5铜。 */
	public static String formatExact(long milli) {
		long whole = milli / MILLI;
		long rem = milli % MILLI;
		if (rem == 0) {
			return whole + "铜";
		}
		String frac = String.format("%03d", rem);
		int end = frac.length();
		while (end > 0 && frac.charAt(end - 1) == '0') {
			end--;
		}
		return whole + "." + frac.substring(0, end) + "铜";
	}

	private static final Map<String, String> COIN_NAMES = Map.of(
			"minecraft:copper_ingot", "铜锭",
			"minecraft:iron_ingot", "铁锭",
			"minecraft:diamond", "钻石");

	public static String coinName(String coinId) {
		return COIN_NAMES.getOrDefault(coinId, coinId.substring(coinId.indexOf(':') + 1));
	}

	public static String lossPercent() {
		return Math.round(get().lossRate * 100.0) + "%";
	}

	public static String premiumPercent() {
		return Math.round(get().buyPremium * 100.0) + "%";
	}

	// ---------- 货币支付 ----------

	private static int faceOf(String coinId) {
		return get().coinFace.getOrDefault(coinId, 0);
	}

	private static String coinKeyOf(Item item) {
		String id = idOf(item);
		return faceOf(id) > 0 ? id : null;
	}

	/** 把一笔铜锭单位价值拆成货币物品（钻石→铁锭→铜锭，大面值优先）。 */
	private static List<ItemStack> coinsFor(int amount) {
		List<ItemStack> out = new ArrayList<>();
		if (amount <= 0) {
			return out;
		}
		List<Map.Entry<String, Integer>> faces = new ArrayList<>(get().coinFace.entrySet());
		faces.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
		for (Map.Entry<String, Integer> entry : faces) {
			Item coin = itemOf(entry.getKey());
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
			// 面值不全为 1 时兜底：剩余补最小面值货币
			Item smallest = itemOf(faces.getLast().getKey());
			if (smallest != null) {
				out.add(new ItemStack(smallest, amount));
			}
		}
		return out;
	}

	private static String coinsSummary(List<ItemStack> coins) {
		if (coins.isEmpty()) {
			return "0";
		}
		StringBuilder sb = new StringBuilder();
		for (ItemStack coin : coins) {
			if (!sb.isEmpty()) {
				sb.append("+");
			}
			sb.append(coin.getCount()).append(coinName(idOf(coin.getItem())));
		}
		return sb.toString();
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

	/** 玩家的小数零头余额（毫铜，0..999），存放在玩家附件中。 */
	public static int fractionMilli(Player player) {
		// 编译 classpath 用的是未注入附件接口的版本 jar，这里经 IAttachmentHolder 访问（运行时 Player 即 AttachmentHolder）
		net.neoforged.neoforge.attachment.IAttachmentHolder holder =
				(net.neoforged.neoforge.attachment.IAttachmentHolder) (Object) player;
		Integer v = holder.getData(net.mintbound.MintboundAlchemy.FRACTION_MILLI.get());
		return v == null ? 0 : Math.floorMod(v, MILLI);
	}

	private static void setFractionMilli(Player player, int milli) {
		net.neoforged.neoforge.attachment.IAttachmentHolder holder =
				(net.neoforged.neoforge.attachment.IAttachmentHolder) (Object) player;
		holder.setData(net.mintbound.MintboundAlchemy.FRACTION_MILLI.get(), Math.floorMod(milli, MILLI));
	}

	/** 玩家总余额（毫铜）：背包里的实体货币 + 小数零头。 */
	public static long balanceMilli(Player player) {
		return (long) totalValue(player) * MILLI + fractionMilli(player);
	}

	private record Held(int slot, int face, ItemStack stack) {
	}

	/** 从背包扣一笔铜锭单位（大面值先扣，多付部分自动找零）。 */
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

	// ---------- 溶解与购买 ----------

	/** 溶解结算预览（客户端界面展示用）：按原因分列拒收数，好让界面说清为什么不能收。 */
	public record Preview(int copper, long lostMilli, long lostUnits, int count,
			int badEnchanted, int badDamaged, int badNoPrice) {
		public int skipped() {
			return badEnchanted + badDamaged + badNoPrice;
		}
	}

	private record Plan(ItemStack stack, int count, boolean equiv) {
	}

	private record Tally(List<Plan> plans, long totalMilli, long totalUnits, int count,
			int badEnchanted, int badDamaged, int badNoPrice) {
	}

	/**
	 * 逐堆检查可回收性并汇总：等价物按份计（9 份 = 1 铜锭），普通物品按卖价计（毫铜）。
	 * all=false 时只看第一格物品的 1 个；sellOf 用于查卖价（服务端查本人价目表，客户端查下发缓存）。
	 */
	private static Tally planDissolve(List<ItemStack> stacks, boolean all, java.util.function.ToIntFunction<String> sellOf) {
		List<Plan> plans = new ArrayList<>();
		long totalMilli = 0;
		long totalUnits = 0;
		int count = 0;
		int badEnchanted = 0;
		int badDamaged = 0;
		int badNoPrice = 0;
		for (ItemStack stack : stacks) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			int take = all ? stack.getCount() : 1;
			String id = idOf(stack.getItem());
			int units = equivUnits(id);
			if (units > 0) {
				plans.add(new Plan(stack, take, true));
				totalUnits += (long) units * take;
				count += take;
			} else if (stack.isEnchanted()) {
				badEnchanted++;
			} else if (stack.isDamageableItem() && stack.getDamageValue() > 0) {
				badDamaged++;
			} else {
				int sell = sellOf.applyAsInt(id);
				if (sell <= 0) {
					badNoPrice++;
				} else {
					plans.add(new Plan(stack, take, false));
					totalMilli += (long) sell * take;
					count += take;
				}
			}
			if (!all) {
				break;
			}
		}
		return new Tally(plans, totalMilli, totalUnits, count, badEnchanted, badDamaged, badNoPrice);
	}

	private static int tallyCopper(Tally t) {
		return (int) (t.totalMilli / MILLI) + (int) (t.totalUnits / 9);
	}

	/** 溶解器界面预览：不修改物品，只算出合计能拿多少铜锭（sellOf 由客户端从下发的价目表查）。 */
	public static Preview previewDissolve(List<ItemStack> stacks, boolean all,
			java.util.function.ToIntFunction<String> sellOf) {
		Tally t = planDissolve(stacks, all, sellOf);
		return new Preview(tallyCopper(t), t.totalMilli % MILLI, t.totalUnits % 9, t.count,
				t.badEnchanted, t.badDamaged, t.badNoPrice);
	}

	/**
	 * 溶解/回收：多格批量结算。
	 * 货币等价物（铜/铁/钻的粒、锭、块）按面值 1:1 回收，无损耗、无加价；
	 * 其它物品按卖价（已含损耗）合计后向下取整到整铜锭；合计不足 1 铜锭则整批拒收、不消耗。
	 */
	public static TradeResult dissolve(Player player, List<ItemStack> stacks, boolean all) {
		Tally t = planDissolve(stacks, all, Economy::sellMilliOf);
		if (t.count == 0) {
			if (t.badEnchanted > 0) {
				return TradeResult.fail("附魔物品不能溶解");
			}
			if (t.badDamaged > 0) {
				return TradeResult.fail("受损的物品不能溶解（只有满耐久才能卖）");
			}
			if (t.badNoPrice > 0) {
				return TradeResult.fail("没有合成配方/定价的物品不回收");
			}
			return TradeResult.fail("格子里没有物品");
		}
		int copper = tallyCopper(t);
		if (copper < 1) {
			return TradeResult.fail("合计回收价不足 1 铜锭，拒收（" + t.totalMilli + " 毫铜"
					+ (t.totalUnits > 0 ? " + " + t.totalUnits + "/9 铜锭" : "") + "，多放几格凑整再回收）");
		}
		long lostMilli = t.totalMilli % MILLI;
		long lostUnits = t.totalUnits % 9;
		boolean anyNormal = false;
		boolean anyEquiv = false;
		for (Plan plan : t.plans) {
			if (plan.equiv()) {
				anyEquiv = true;
			} else {
				anyNormal = true;
			}
			plan.stack().shrink(plan.count());
		}
		giveValue(player, copper);
		StringBuilder sb = new StringBuilder("回收 ").append(t.count).append(" 件，得 ")
				.append(coinsSummary(coinsFor(copper)));
		if (anyNormal || anyEquiv) {
			sb.append("（");
			if (anyEquiv) {
				sb.append("货币等价物按面值回收");
			}
			if (anyNormal) {
				if (anyEquiv) {
					sb.append("；");
				}
				sb.append("普通物品含 ").append(lossPercent()).append(" 损耗");
			}
			sb.append("）");
		}
		if (lostMilli > 0 || lostUnits > 0) {
			sb.append("，零头舍去（").append(lostMilli).append(" 毫铜");
			if (lostUnits > 0) {
				sb.append(" + ").append(lostUnits).append("/9 铜锭");
			}
			sb.append("）");
		}
		int skipped = t.badEnchanted + t.badDamaged + t.badNoPrice;
		if (skipped > 0) {
			sb.append("，跳过 ").append(skipped).append(" 格不可回收物品");
		}
		return TradeResult.ok(sb.toString());
	}

	public static TradeResult buy(Player player, String itemId, int count) {
		Item target = itemOf(itemId);
		if (target == null) {
			return TradeResult.fail("物品不存在：" + itemId);
		}
		if (isEquiv(itemId)) {
			return TradeResult.fail("货币等价物按面值回收，不单独出售（用铜锭/铁锭/钻石直接支付即可）");
		}
		int buy = buyMilliOf(itemId);
		if (buy <= 0) {
			return TradeResult.fail("这个物品不可购买（无定价）");
		}
		count = Math.max(1, Math.min(count, Math.max(1, target.getDefaultMaxStackSize())));
		long totalCost = (long) buy * count;
		int coins = totalValue(player);
		int frac = fractionMilli(player);
		long available = (long) coins * MILLI + frac;
		if (available < totalCost) {
			return TradeResult.fail("货币不够：需要 " + formatExact(totalCost) + "，你现有 " + formatExact(available));
		}
		// 按实际价格精确扣款：不足 1 铜锭的部分从零头余额扣，整铜锭部分从背包实体货币扣
		long after = available - totalCost;
		int newCoins = (int) (after / MILLI);
		int newFrac = (int) (after % MILLI);
		int coinsToTake = coins - newCoins;
		if (coinsToTake > 0 && !takeCoins(player, coinsToTake)) {
			return TradeResult.fail("货币不够：需要 " + formatExact(totalCost) + "，你现有 " + formatExact(available));
		}
		setFractionMilli(player, newFrac);
		give(player, new ItemStack(target, count));
		return TradeResult.ok("购入 " + count + " × " + itemId.substring(itemId.indexOf(':') + 1)
				+ "，花 " + formatExact(totalCost) + "（单价 " + formatExact(buy) + "，余额 " + formatExact(after) + "）");
	}

	// ---------- 提示文本 ----------

	public static String balanceText(Player player) {
		List<CoinHolding> held = holdings(player);
		if (held.isEmpty()) {
			return "你身上没有任何货币（铜锭/铁锭/钻石）。物品可在溶解器换成货币。";
		}
		StringBuilder sb = new StringBuilder();
		for (CoinHolding h : held) {
			if (!sb.isEmpty()) {
				sb.append(" · ");
			}
			sb.append(coinName(h.coinKey())).append("×").append(h.count())
					.append("（").append(h.face() * h.count()).append("铜）");
		}
		sb.append("，合计 ").append(formatExact(balanceMilli(player))).append("（1钻石=64铜）");
		return sb.toString();
	}

	public static void sendPriceList(Player player) {
		player.sendSystemMessage(Component.literal(
				"§6[铸币炼金] 可交易物品 " + priceList.size() + " 种（卖出含 " + lossPercent() + " 损耗，买入含 "
						+ premiumPercent() + " 差价；货币：铜锭1/铁锭8/钻石64；铜/铁/钻的粒、锭、块按面值 1:1 回收）"));
		int shown = 0;
		for (Entry entry : priceList) {
			if (shown >= 15) {
				player.sendSystemMessage(Component.literal("…完整列表见重构台界面（/mint buy <物品id> [数量]）"));
				break;
			}
			String name = entry.id().substring(entry.id().indexOf(':') + 1);
			player.sendSystemMessage(Component.literal(name + "  价值 " + formatMilli(entry.valueMilli())
					+ " → 买入 " + formatMilli(entry.buyMilli()) + "/个，卖出 " + formatMilli(entry.sellMilli()) + "/个"));
			shown++;
		}
	}
}
