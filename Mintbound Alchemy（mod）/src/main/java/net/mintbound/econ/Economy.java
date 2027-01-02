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
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.attachment.IAttachmentHolder;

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
 * 非等价经济核心（v0.4.0）：八进制五级单位、1/8 差价、只买不卖、货币平价。
 *
 * 单位：1 钻 = 8 铁 = 64 铜；1 铜 = 8 锱 = 64 铢（1 铢 = 1/64 铜，最小单位，最低价 1 铢）。
 * 位值：钻 4096 铢 / 铁 512 / 铜 64 / 锱 8 / 铢 1。
 * 货币只认四种（平价 1:1，不走差价）：铜锭 64、铁锭 512、钻石 4096、钻石块 36864（铢）。
 * 商品只买不卖：买入价 = 价值 × 9/8，按三位有效位量化（显示价 = 实价）：
 *   ≥64 铜 → 精确到 1 铜；8~64 铜 → 精确到 1 锱；<8 铜 → 精确到 1 铢；最低 1 铢。
 * 卖出价（价值 × 7/8，价值 ≥ 8 铢才可卖）仅作预留口径，界面/命令不提供回收。
 * 锚定价与配方推导全部用整数铢；配置存 <存档>/mintbound/config.json。
 */
public final class Economy {
	private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
	/** 1 铜锭 = 64 铢。 */
	public static final int ZHU_PER_COPPER = 64;
	public static final int ZHU_PER_IRON = 512;
	public static final int ZHU_PER_DIAMOND = 4096;
	public static final int ZHU_PER_DIAMOND_BLOCK = 36864;
	/** 低于 8 铢（1/8 铜）的价值不可卖（B 下不启用，留作将来白名单口径）。 */
	public static final int SELL_MIN_VALUE_ZHU = 8;
	/** 收藏上限。 */
	public static final int MAX_FAVORITES = 256;
	/** 配置版本：老版本（毫铜、15%）的 config.json 会被重置为默认。 */
	public static final int UNIT_VERSION = 5;

	/** 货币：铜锭 / 铁锭 / 钻石 / 钻石块，面值单位铢（1:1 平价）。 */
	private static final LinkedHashMap<String, Integer> COINS = defaultCoins();

	private static LinkedHashMap<String, Integer> defaultCoins() {
		LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
		map.put("minecraft:copper_ingot", ZHU_PER_COPPER);
		map.put("minecraft:iron_ingot", ZHU_PER_IRON);
		map.put("minecraft:diamond", ZHU_PER_DIAMOND);
		map.put("minecraft:diamond_block", ZHU_PER_DIAMOND_BLOCK);
		return map;
	}

	public static boolean isCoin(String id) {
		return COINS.containsKey(id);
	}

	public static LinkedHashMap<String, Integer> coins() {
		return COINS;
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static Config config;
	private static Path configPath;

	/** 配方推导出的全物品价值：物品 id → 价值（铢）。 */
	private static Map<String, Integer> priceZhu = new LinkedHashMap<>();
	/** 打包好的价目表（按价值升序，只含可买商品，不含 4 种货币）。 */
	private static List<Entry> priceList = List.of();

	private Economy() {
	}

	public static final class Config {
		public int unitVersion = UNIT_VERSION;
		/** 基础材料锚定价（铢，整数；1 铢 = 1/64 铜锭），其余物品价值由配方推导。 */
		public LinkedHashMap<String, Integer> values = defaultValues();

		public static LinkedHashMap<String, Integer> defaultValues() {
			LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
			map.put("minecraft:raw_copper", 64);
			map.put("minecraft:copper_ingot", 64);
			map.put("minecraft:raw_iron", 512);
			map.put("minecraft:iron_ingot", 512);
			map.put("minecraft:raw_gold", 384);
			map.put("minecraft:gold_ingot", 384);
			map.put("minecraft:diamond", 4096);
			map.put("minecraft:emerald", 512);
			map.put("minecraft:coal", 32);
			map.put("minecraft:redstone", 16);
			map.put("minecraft:lapis_lazuli", 128);
			map.put("minecraft:quartz", 128);
			map.put("minecraft:amethyst_shard", 128);
			map.put("minecraft:cobblestone", 1);
			map.put("minecraft:dirt", 1);
			map.put("minecraft:sand", 1);
			map.put("minecraft:red_sand", 1);
			map.put("minecraft:gravel", 1);
			map.put("minecraft:netherrack", 1);
			map.put("minecraft:basalt", 1);
			map.put("minecraft:end_stone", 1);
			map.put("minecraft:stone", 1);
			map.put("minecraft:oak_log", 16);
			map.put("minecraft:spruce_log", 16);
			map.put("minecraft:birch_log", 16);
			map.put("minecraft:jungle_log", 16);
			map.put("minecraft:acacia_log", 16);
			map.put("minecraft:dark_oak_log", 16);
			map.put("minecraft:mangrove_log", 16);
			map.put("minecraft:cherry_log", 16);
			map.put("minecraft:pale_oak_log", 16);
			map.put("minecraft:poplar_log", 16);
			map.put("minecraft:crimson_stem", 19);
			map.put("minecraft:warped_stem", 19);
			map.put("minecraft:mangrove_roots", 16);
			map.put("minecraft:stripped_oak_log", 19);
			map.put("minecraft:stripped_spruce_log", 19);
			map.put("minecraft:stripped_birch_log", 19);
			map.put("minecraft:stripped_jungle_log", 19);
			map.put("minecraft:stripped_acacia_log", 19);
			map.put("minecraft:stripped_dark_oak_log", 19);
			map.put("minecraft:stripped_mangrove_log", 19);
			map.put("minecraft:stripped_cherry_log", 19);
			map.put("minecraft:stripped_pale_oak_log", 19);
			map.put("minecraft:stripped_poplar_log", 19);
			map.put("minecraft:stripped_crimson_stem", 22);
			map.put("minecraft:stripped_warped_stem", 22);
			map.put("minecraft:stripped_bamboo_block", 27);
			map.put("minecraft:bamboo", 3);
			map.put("minecraft:sugar_cane", 3);
			map.put("minecraft:cactus", 3);
			map.put("minecraft:cactus_flower", 3);
			map.put("minecraft:vine", 3);
			map.put("minecraft:kelp", 1);
			map.put("minecraft:ice", 3);
			map.put("minecraft:snowball", 1);
			map.put("minecraft:moss_block", 6);
			map.put("minecraft:pale_moss_block", 6);
			map.put("minecraft:wheat", 6);
			map.put("minecraft:potato", 6);
			map.put("minecraft:carrot", 6);
			map.put("minecraft:beetroot", 6);
			map.put("minecraft:pumpkin", 6);
			map.put("minecraft:carved_pumpkin", 6);
			map.put("minecraft:melon_slice", 1);
			map.put("minecraft:apple", 13);
			map.put("minecraft:cocoa_beans", 13);
			map.put("minecraft:nether_wart", 13);
			map.put("minecraft:sea_pickle", 6);
			map.put("minecraft:brown_mushroom", 6);
			map.put("minecraft:red_mushroom", 6);
			map.put("minecraft:shelf_mushroom", 10);
			map.put("minecraft:warped_fungus", 10);
			map.put("minecraft:allium", 3);
			map.put("minecraft:azure_bluet", 3);
			map.put("minecraft:blue_orchid", 3);
			map.put("minecraft:cornflower", 3);
			map.put("minecraft:dandelion", 3);
			map.put("minecraft:lilac", 3);
			map.put("minecraft:lily_of_the_valley", 3);
			map.put("minecraft:orange_tulip", 3);
			map.put("minecraft:oxeye_daisy", 3);
			map.put("minecraft:peony", 3);
			map.put("minecraft:pink_tulip", 3);
			map.put("minecraft:red_tulip", 3);
			map.put("minecraft:rose_bush", 3);
			map.put("minecraft:sunflower", 3);
			map.put("minecraft:white_tulip", 3);
			map.put("minecraft:pink_petals", 3);
			map.put("minecraft:wildflowers", 3);
			map.put("minecraft:torchflower", 6);
			map.put("minecraft:pitcher_plant", 6);
			map.put("minecraft:closed_eyeblossom", 3);
			map.put("minecraft:open_eyeblossom", 3);
			map.put("minecraft:wither_rose", 32);
			map.put("minecraft:string", 10);
			map.put("minecraft:feather", 6);
			map.put("minecraft:bone", 6);
			map.put("minecraft:gunpowder", 32);
			map.put("minecraft:leather", 24);
			map.put("minecraft:rabbit_hide", 6);
			map.put("minecraft:ink_sac", 13);
			map.put("minecraft:glow_ink_sac", 26);
			map.put("minecraft:spider_eye", 13);
			map.put("minecraft:honeycomb", 13);
			map.put("minecraft:milk_bucket", 19);
			map.put("minecraft:beef", 13);
			map.put("minecraft:porkchop", 13);
			map.put("minecraft:chicken", 13);
			map.put("minecraft:mutton", 13);
			map.put("minecraft:cod", 13);
			map.put("minecraft:salmon", 13);
			map.put("minecraft:rabbit", 13);
			map.put("minecraft:clay_ball", 6);
			map.put("minecraft:flint", 6);
			map.put("minecraft:calcite", 13);
			map.put("minecraft:tuff", 3);
			map.put("minecraft:pointed_dripstone", 13);
			map.put("minecraft:soul_sand", 32);
			map.put("minecraft:wet_sponge", 32);
			map.put("minecraft:prismarine_shard", 32);
			map.put("minecraft:prismarine_crystals", 16);
			map.put("minecraft:blackstone", 13);
			map.put("minecraft:obsidian", 128);
			map.put("minecraft:crying_obsidian", 256);
			map.put("minecraft:glowstone_dust", 32);
			map.put("minecraft:cinnabar", 32);
			map.put("minecraft:sulfur_spike", 13);
			map.put("minecraft:blaze_rod", 512);
			map.put("minecraft:breeze_rod", 512);
			map.put("minecraft:ghast_tear", 384);
			map.put("minecraft:ender_pearl", 384);
			map.put("minecraft:ancient_debris", 2048);
			map.put("minecraft:echo_shard", 512);
			map.put("minecraft:disc_fragment_5", 512);
			map.put("minecraft:nether_star", 4096);
			map.put("minecraft:heart_of_the_sea", 2048);
			map.put("minecraft:heavy_core", 4096);
			map.put("minecraft:shulker_shell", 1024);
			map.put("minecraft:wither_skeleton_skull", 1024);
			map.put("minecraft:creeper_head", 1024);
			map.put("minecraft:nautilus_shell", 256);
			map.put("minecraft:armadillo_scute", 128);
			map.put("minecraft:turtle_scute", 256);
			map.put("minecraft:white_concrete", 2);
			map.put("minecraft:orange_concrete", 2);
			map.put("minecraft:magenta_concrete", 2);
			map.put("minecraft:light_blue_concrete", 2);
			map.put("minecraft:yellow_concrete", 2);
			map.put("minecraft:lime_concrete", 2);
			map.put("minecraft:pink_concrete", 2);
			map.put("minecraft:gray_concrete", 2);
			map.put("minecraft:light_gray_concrete", 2);
			map.put("minecraft:cyan_concrete", 2);
			map.put("minecraft:purple_concrete", 2);
			map.put("minecraft:blue_concrete", 2);
			map.put("minecraft:brown_concrete", 2);
			map.put("minecraft:green_concrete", 2);
			map.put("minecraft:red_concrete", 2);
			map.put("minecraft:black_concrete", 2);
			map.put("minecraft:netherite_upgrade_smithing_template", 512);
			map.put("minecraft:firework_star", 34);
			map.put("minecraft:trident", 16384);
			map.put("minecraft:elytra", 36864);
			map.put("minecraft:totem_of_undying", 1024);
			map.put("minecraft:enchanted_golden_apple", 27648);
			map.put("minecraft:chainmail_helmet", 1024);
			map.put("minecraft:chainmail_chestplate", 1536);
			map.put("minecraft:chainmail_leggings", 1280);
			map.put("minecraft:chainmail_boots", 640);
			map.put("minecraft:golden_horse_armor", 3072);
			map.put("minecraft:diamond_horse_armor", 16384);
			map.put("minecraft:dragon_breath", 1024);
			map.put("minecraft:experience_bottle", 32);
			map.put("minecraft:copper_nautilus_armor", 256);
			map.put("minecraft:iron_nautilus_armor", 2048);
			map.put("minecraft:golden_nautilus_armor", 1536);
			map.put("minecraft:diamond_nautilus_armor", 16384);
			return map;
		}
	}

	/** 一条可买物品的价目（服务端下发用；sellZhu 为预留回收口径，B 下不展示）。 */
	public record Entry(String id, int valueZhu, int buyZhu, int sellZhu) {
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
		Config loaded = null;
		if (Files.exists(configPath)) {
			try (var reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
				Config fromDisk = GSON.fromJson(reader, Config.class);
				if (fromDisk != null && fromDisk.unitVersion == UNIT_VERSION) {
					loaded = fromDisk;
				}
			} catch (Exception e) {
				System.err.println("[mintbound] 旧版 config.json 不兼容，已改用新默认配置：" + e);
			}
		}
		if (loaded == null || loaded.values == null || loaded.values.isEmpty()) {
			loaded = new Config();
			config = loaded;
			save(server);
			return;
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

	// ---------- 价格量化与显示 ----------

	/** 三位有效位的量化步长（铢）：≥1钻→1铜（64铢）；1铁~1钻→1锱（8铢）；<1铁→1铢。 */
	public static int gridFor(int zhu) {
		if (zhu >= ZHU_PER_DIAMOND) {
			return ZHU_PER_COPPER;
		}
		if (zhu >= ZHU_PER_IRON) {
			return 8;
		}
		return 1;
	}

	/** 按三位有效位四舍六入（八进制满 4 进 1），最低 1 铢。 */
	public static int quantize(double raw) {
		if (raw <= 0) {
			return 0;
		}
		long z = Math.max(1, Math.round(raw));
		int grid = gridFor((int) Math.min(Integer.MAX_VALUE, z));
		long q = Math.max(1, Math.round(z / (double) grid) * (long) grid);
		return (int) Math.min(Integer.MAX_VALUE, q);
	}

	/** 买入价 = 价值 × 9/8 后量化。 */
	public static int buyPrice(int valueZhu) {
		return valueZhu > 0 ? quantize(valueZhu * 9.0 / 8.0) : 0;
	}

	/** 卖出价（预留白名单口径）= 价值 × 7/8 后量化；价值 < 8 铢不可卖。 */
	public static int sellPrice(int valueZhu) {
		return valueZhu >= SELL_MIN_VALUE_ZHU ? quantize(valueZhu * 7.0 / 8.0) : 0;
	}

	private static final int[] PLACES = { ZHU_PER_DIAMOND, ZHU_PER_IRON, ZHU_PER_COPPER, 8, 1 };
	private static final String[] PLACE_NAMES = { "钻", "铁", "铜", "锱", "铢" };

	/** 铢 → 位值文本，如 "3钻2铁5铜"、"2锱4铢"、"1铢"；零位省略。 */
	public static String formatZhu(long zhu) {
		if (zhu == 0) {
			return "0铢";
		}
		StringBuilder sb = new StringBuilder();
		if (zhu < 0) {
			sb.append('-');
			zhu = -zhu;
		}
		long rest = zhu;
		for (int i = 0; i < PLACES.length; i++) {
			long d = rest / PLACES[i];
			if (d > 0) {
				sb.append(d).append(PLACE_NAMES[i]);
				rest -= d * PLACES[i];
			}
		}
		return sb.toString();
	}

	// ---------- 全物品定价（服务端配方推导） ----------

	/**
	 * 基于整数铢锚定表与配方图推导全部物品价值。
	 * 规则：可合成物品价值 = 所有配方中「原料价值之和 ÷ 产量」的最小值（四舍五入到铢，最低 1 铢）；
	 * 4 种货币价值恒等于面值，不被配方压低；无定价物品不可交易。
	 */
	public static void computePrices(MinecraftServer server) {
		Map<String, Integer> best = new LinkedHashMap<>();
		for (Map.Entry<String, Integer> e : get().values.entrySet()) {
			if (e.getValue() != null && e.getValue() > 0) {
				best.put(e.getKey(), e.getValue());
			}
		}
		for (Map.Entry<String, Integer> c : COINS.entrySet()) {
			best.put(c.getKey(), c.getValue());
		}
		// 多轮扫描：上一轮推导出的派生物（木棍、箱子等）成为下一轮的可用原料，直到不再新增
		int prevSize = -1;
		int passes = 0;
		for (int pass = 0; pass < 16 && best.size() != prevSize; pass++) {
			prevSize = best.size();
			passes = pass + 1;
			fixedPoint(scanRecipes(server, best), best);
		}
		List<Entry> list = new ArrayList<>();
		for (Map.Entry<String, Integer> e : best.entrySet()) {
			int value = e.getValue();
			if (value <= 0 || COINS.containsKey(e.getKey())) {
				continue; // 货币不进入商品价目表
			}
			int buy = buyPrice(value);
			int sell = sellPrice(value);
			if (buy <= 0) {
				continue;
			}
			list.add(new Entry(e.getKey(), value, buy, sell));
		}
		list.sort(Comparator.comparingInt(Entry::valueZhu).thenComparing(Entry::id));
		priceZhu = best;
		priceList = List.copyOf(list);
		LOGGER.info("[mintbound] 定价完成：" + priceList.size() + " 种商品（只买不卖，" + passes + " 轮扫描），货币 "
				+ COINS.size() + " 种平价；单位 1铢=1/64铜，买价×9/8、预留卖价×7/8，三位有效位量化");
	}

	/** 收集配方候选：结果物品 → [原料铢总和, 产量]。原料价格取当前 best，任一原料未定价则该配方本轮不可用。 */
	private static Map<String, List<long[]>> scanRecipes(MinecraftServer server, Map<String, Integer> best) {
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
			long sum = 0;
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
		return byResult;
	}

	/** 不动点迭代：每个物品取候选最小值，直到收敛。 */
	private static void fixedPoint(Map<String, List<long[]>> byResult, Map<String, Integer> best) {
		for (int round = 0; round < 16; round++) {
			boolean changed = false;
			for (Map.Entry<String, List<long[]>> e : byResult.entrySet()) {
				if (COINS.containsKey(e.getKey())) {
					continue; // 货币价值锁定在面值
				}
				long min = Long.MAX_VALUE;
				for (long[] candidate : e.getValue()) {
					long v = Math.max(1, Math.round(candidate[0] / (double) candidate[1]));
					min = Math.min(min, v);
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
	}

	private static ItemStack resultOf(Recipe<?> recipe) {
		try {
			if (recipe instanceof SmithingTrimRecipe) {
				return null; // 盔甲纹饰只改组件，同 id 不单列
			}
			if (recipe instanceof SmithingTransformRecipe smith) {
				ItemStack r = smith.assemble(new SmithingRecipeInput(ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY));
				if (!r.isEmpty()) {
					return r;
				}
			}
			if (recipe instanceof CraftingRecipe crafting) {
				ItemStack r = crafting.assemble(CraftingInput.EMPTY);
				if (!r.isEmpty()) {
					return r;
				}
			}
			if (recipe instanceof SingleItemRecipe stonecutter) {
				ItemStack r = stonecutter.assemble(new SingleRecipeInput(ItemStack.EMPTY));
				if (!r.isEmpty()) {
					return r;
				}
			}
			for (RecipeDisplay display : recipe.display()) {
				ItemStack r = display.result().resolveForFirstStack(ContextMap.EMPTY);
				if (r != null && !r.isEmpty()) {
					return r;
				}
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

	/** 物品价值（铢）；货币返回面值，无定价返回 0。 */
	public static int valueZhuOf(String id) {
		return priceZhu.getOrDefault(id, 0);
	}

	public static int buyZhuOf(String id) {
		Entry entry = findEntry(id);
		return entry == null ? 0 : entry.buyZhu();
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

	// ---------- 名称 ----------

	private static final Map<String, String> COIN_NAMES = Map.of(
			"minecraft:copper_ingot", "铜锭",
			"minecraft:iron_ingot", "铁锭",
			"minecraft:diamond", "钻石",
			"minecraft:diamond_block", "钻石块");

	public static String coinName(String coinId) {
		return COIN_NAMES.getOrDefault(coinId, coinId.substring(coinId.indexOf(':') + 1));
	}

	private static String itemName(Item item) {
		return Component.translatable(item.getDescriptionId()).getString();
	}

	// ---------- 货币支付 ----------

	/** 把一笔铢（64 的整数倍）拆成货币物品（钻石块→钻石→铁锭→铜锭）。 */
	private static List<ItemStack> coinsForZhu(long amount) {
		List<ItemStack> out = new ArrayList<>();
		if (amount <= 0) {
			return out;
		}
		List<Map.Entry<String, Integer>> faces = new ArrayList<>(COINS.entrySet());
		faces.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
		long rest = amount;
		for (Map.Entry<String, Integer> entry : faces) {
			Item coin = itemOf(entry.getKey());
			int face = entry.getValue();
			if (coin == null || face <= 0 || rest < face) {
				continue;
			}
			int count = (int) (rest / face);
			rest -= (long) count * face;
			if (count > 0) {
				out.add(new ItemStack(coin, count));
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

	private static void giveValueZhu(Player player, long amountZhu) {
		for (ItemStack coin : coinsForZhu(amountZhu)) {
			give(player, coin);
		}
	}

	private static void give(Player player, ItemStack stack) {
		if (stack.isEmpty()) {
			return;
		}
		ItemStack rest = stack.copy();
		int max = Math.max(1, rest.getItem().getDefaultMaxStackSize());
		while (rest.getCount() > max) {
			ItemStack part = rest.split(max);
			if (!player.addItem(part)) {
				player.drop(part, false, Prediction.SERVER_ONLY);
			}
		}
		if (!player.addItem(rest)) {
			player.drop(rest, false, Prediction.SERVER_ONLY);
		}
	}

	// ---------- 背包余额与扣款 ----------

	public record CoinHolding(String coinKey, int count, int faceZhu) {
	}

	public static List<CoinHolding> holdings(Player player) {
		LinkedHashMap<String, int[]> byKey = new LinkedHashMap<>();
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			String key = idOf(stack.getItem());
			Integer face = COINS.get(key);
			if (face == null) {
				continue;
			}
			int[] slot = byKey.computeIfAbsent(key, k -> new int[1]);
			slot[0] += stack.getCount();
		}
		List<CoinHolding> out = new ArrayList<>();
		for (Map.Entry<String, int[]> entry : byKey.entrySet()) {
			out.add(new CoinHolding(entry.getKey(), entry.getValue()[0], COINS.get(entry.getKey())));
		}
		return out;
	}

	/** 背包内实体货币合计（铢）。 */
	public static long totalValueZhu(Player player) {
		long total = 0;
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			Integer face = COINS.get(idOf(stack.getItem()));
			if (face != null) {
				total += (long) face * stack.getCount();
			}
		}
		return total;
	}

	/** 玩家零头（铢，0..63），存放在玩家附件中。 */
	public static int fractionZhu(Player player) {
		IAttachmentHolder holder = (IAttachmentHolder) (Object) player;
		Integer v = holder.getData(net.mintbound.MintboundAlchemy.FRACTION_ZHU.get());
		return v == null ? 0 : Math.floorMod(v, ZHU_PER_COPPER);
	}

	private static void setFractionZhu(Player player, int zhu) {
		IAttachmentHolder holder = (IAttachmentHolder) (Object) player;
		holder.setData(net.mintbound.MintboundAlchemy.FRACTION_ZHU.get(), Math.floorMod(zhu, ZHU_PER_COPPER));
		holder.syncData(net.mintbound.MintboundAlchemy.FRACTION_ZHU);
		holder.syncData(net.mintbound.MintboundAlchemy.FRACTION_ZHU);
	}

	/** 玩家总余额（铢）= 背包里的四种货币面值 + 0..63 铢零头。 */
	public static long balanceZhu(Player player) {
		return totalValueZhu(player) + fractionZhu(player);
	}

	private record Held(int slot, int face, ItemStack stack) {
	}

	/**
	 * 从背包扣一笔铢（必须是 64 的整数倍）：大面值先扣，多付部分自动找零成小面值。
	 */
	public static boolean takeCoins(Player player, long costZhu) {
		if (costZhu <= 0) {
			return true;
		}
		Inventory inv = player.getInventory();
		List<Held> held = new ArrayList<>();
		long total = 0;
		var items = inv.getNonEquipmentItems();
		for (int i = 0; i < items.size(); i++) {
			ItemStack stack = items.get(i);
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			Integer face = COINS.get(idOf(stack.getItem()));
			if (face == null || face <= 0) {
				continue;
			}
			held.add(new Held(i, face, stack));
			total += (long) face * stack.getCount();
		}
		if (total < costZhu) {
			return false;
		}
		held.sort(Comparator.comparingInt(Held::face).reversed());
		long remaining = costZhu;
		long taken = 0;
		for (Held h : held) {
			if (remaining <= 0) {
				break;
			}
			int need = (int) Math.min(h.stack().getCount(), (remaining + h.face() - 1) / h.face());
			remaining -= (long) need * h.face();
			taken += (long) need * h.face();
			int left = h.stack().getCount() - need;
			if (left <= 0) {
				inv.setItem(h.slot(), ItemStack.EMPTY);
			} else {
				h.stack().setCount(left);
			}
		}
		long change = taken - costZhu;
		if (change > 0) {
			giveValueZhu(player, change);
		}
		return true;
	}

	// ---------- 钱庄：货币互换（8:1 / 9:1 双向，平价） ----------

	/**
	 * 货币互换：铜锭 ↔ 铁锭 ↔ 钻石（8:1）与 钻石 ↔ 钻石块（9:1），双向、平价、无损耗。
	 * 面值都是 2 的幂/9 的整数倍，任意两种之间都可整比兑换（不够批量则提示）。
	 */
	public static TradeResult exchange(Player player, String fromId, String toId) {
		Integer fromFace = COINS.get(fromId);
		Integer toFace = COINS.get(toId);
		if (fromFace == null || toFace == null) {
			return TradeResult.fail("钱庄只兑换铜锭、铁锭、钻石、钻石块");
		}
		if (fromId.equals(toId)) {
			return TradeResult.fail("同一种货币无需兑换");
		}
		Item from = itemOf(fromId);
		Item to = itemOf(toId);
		if (from == null || to == null) {
			return TradeResult.fail("货币物品不存在");
		}
		boolean up = toFace > fromFace;
		int giveCount;
		int getCount;
		if (up) {
			if (toFace % fromFace != 0) {
				return TradeResult.fail("这两种货币不能整比兑换");
			}
			giveCount = toFace / fromFace;
			getCount = 1;
		} else {
			if (fromFace % toFace != 0) {
				return TradeResult.fail("这两种货币不能整比兑换");
			}
			giveCount = 1;
			getCount = fromFace / toFace;
		}
		if (!removeItem(player, from, giveCount)) {
			return TradeResult.fail("货币不够：需要 " + giveCount + " " + coinName(fromId));
		}
		give(player, new ItemStack(to, getCount));
		return TradeResult.ok("兑换：" + giveCount + " " + coinName(fromId) + " → " + getCount + " "
				+ coinName(toId) + "（平价，无损耗；余额 " + formatZhu(balanceZhu(player)) + "）");
	}

	private static boolean removeItem(Player player, Item item, int count) {
		Inventory inv = player.getInventory();
		List<ItemStack> items = inv.getNonEquipmentItems();
		int have = 0;
		for (ItemStack stack : items) {
			if (stack != null && !stack.isEmpty() && stack.getItem() == item) {
				have += stack.getCount();
			}
		}
		if (have < count) {
			return false;
		}
		int left = count;
		for (int i = 0; i < items.size() && left > 0; i++) {
			ItemStack stack = items.get(i);
			if (stack == null || stack.isEmpty() || stack.getItem() != item) {
				continue;
			}
			int take = Math.min(left, stack.getCount());
			stack.shrink(take);
			left -= take;
			if (stack.isEmpty()) {
				inv.setItem(i, ItemStack.EMPTY);
			}
		}
		return left == 0;
	}

	// ---------- 购买（只买不卖） ----------

	public static TradeResult buy(Player player, String itemId, int count) {
		if (isCoin(itemId)) {
			return TradeResult.fail("货币不在重构台出售：用钱庄按面值互换（8 铜=1 铁、8 铁=1 钻）");
		}
		Item target = itemOf(itemId);
		if (target == null) {
			return TradeResult.fail("物品不存在：" + itemId);
		}
		int buy = buyZhuOf(itemId);
		if (buy <= 0) {
			return TradeResult.fail("这个物品不可购买（无定价）");
		}
		count = Math.max(1, Math.min(count, Math.max(1, target.getDefaultMaxStackSize())));
		long totalCost = (long) buy * count;
		long available = balanceZhu(player);
		if (available < totalCost) {
			return TradeResult.fail("货币不够：需要 " + formatZhu(totalCost) + "，你现有 " + formatZhu(available));
		}
		// 精确扣到铢：余额去掉总价后，0..63 铢进零头，其余从背包实体货币扣
		long after = available - totalCost;
		int newFrac = (int) (after % ZHU_PER_COPPER);
		long newCoinZhu = after - newFrac;
		long coinsNow = totalValueZhu(player);
		long toTake = coinsNow - newCoinZhu;
		if (toTake > 0 && !takeCoins(player, toTake)) {
			return TradeResult.fail("货币不够：需要 " + formatZhu(totalCost) + "，你现有 " + formatZhu(available));
		}
		setFractionZhu(player, newFrac);
		give(player, new ItemStack(target, count));
		return TradeResult.ok("购入 " + count + " × " + itemName(target) + "，花 " + formatZhu(totalCost)
				+ "（单价 " + formatZhu(buy) + "，余额 " + formatZhu(after) + "）");
	}

	// ---------- 收藏（跟随角色存档的附件） ----------

	@SuppressWarnings("unchecked")
	public static List<String> favorites(Player player) {
		IAttachmentHolder holder = (IAttachmentHolder) (Object) player;
		List<String> v = holder.getData(net.mintbound.MintboundAlchemy.FAVORITES.get());
		return v == null ? List.of() : v;
	}

	private static void setFavorites(Player player, List<String> list) {
		IAttachmentHolder holder = (IAttachmentHolder) (Object) player;
		holder.setData(net.mintbound.MintboundAlchemy.FAVORITES.get(), List.copyOf(list));
		holder.syncData(net.mintbound.MintboundAlchemy.FAVORITES);
		holder.syncData(net.mintbound.MintboundAlchemy.FAVORITES);
	}

	private static boolean validFavoriteKey(String key) {
		if (key == null) {
			return false;
		}
		if (key.startsWith("item:")) {
			return buyZhuOf(key.substring(5)) > 0;
		}
		if (key.startsWith("cat:")) {
			return Taxonomy.get().hasCat(key.substring(4));
		}
		return false;
	}

	/** 切换收藏项（item:<id> 或 cat:<分类key>），返回给玩家看的结果文本。 */
	public static String toggleFavorite(Player player, String key) {
		if (!validFavoriteKey(key)) {
			return "无效的收藏项";
		}
		List<String> cur = new ArrayList<>(favorites(player));
		if (cur.remove(key)) {
			setFavorites(player, cur);
			return "已取消收藏";
		}
		if (cur.size() >= MAX_FAVORITES) {
			return "收藏夹已满（最多 " + MAX_FAVORITES + " 项）";
		}
		cur.add(key);
		setFavorites(player, cur);
		return "已收藏";
	}

	// ---------- 提示文本 ----------

	public static String balanceText(Player player) {
		List<CoinHolding> held = holdings(player);
		if (held.isEmpty()) {
			return "你身上没有任何货币（铜锭/铁锭/钻石/钻石块）。钱庄可把铜锭/铁锭/钻石互换。";
		}
		StringBuilder sb = new StringBuilder();
		for (CoinHolding h : held) {
			if (!sb.isEmpty()) {
				sb.append(" · ");
			}
			sb.append(coinName(h.coinKey())).append("×").append(h.count())
					.append("（").append(formatZhu((long) h.faceZhu() * h.count())).append("）");
		}
		sb.append("，合计 ").append(formatZhu(balanceZhu(player)))
				.append("（1钻=8铁=64铜，1铜=8锱=64铢）");
		return sb.toString();
	}

	public static void sendPriceList(Player player) {
		player.sendSystemMessage(Component.literal(
				"§6[铸币炼金] 可买商品 " + priceList.size() + " 种（只买不卖；买价 = 价值×9/8，三位有效位）"));
		player.sendSystemMessage(Component.literal(
				"§7单位：1钻=8铁=64铜，1铜=8锱=64铢；货币：铜锭/铁锭/钻石/钻石块平价互换（钱庄 8:1）"));
		int shown = 0;
		for (Entry entry : priceList) {
			if (shown >= 15) {
				player.sendSystemMessage(Component.literal("…完整列表见重构台界面（/mint buy <物品id> [数量]）"));
				break;
			}
			Item item = itemOf(entry.id());
			String name = item == null ? entry.id() : itemName(item);
			player.sendSystemMessage(Component.literal(name + "  价值 " + formatZhu(entry.valueZhu())
					+ " → 买入 " + formatZhu(entry.buyZhu()) + "/个"));
			shown++;
		}
	}
}
