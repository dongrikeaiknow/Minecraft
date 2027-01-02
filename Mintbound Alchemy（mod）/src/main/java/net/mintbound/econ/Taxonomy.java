package net.mintbound.econ;

import com.google.gson.Gson;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 分类真源：读取 jar 内 /data/mintbound/taxonomy.json（一级分组 → 二级分类 → 物品 id）。
 * 游戏内随价目表下发，离线脚本（.tools/price-export）读同一份文件。
 */
public final class Taxonomy {
	private static Taxonomy instance;

	public static final class Group {
		public String key;
		public List<Cat> cats = new ArrayList<>();
	}

	public static final class Cat {
		public String key;
		public List<String> items = new ArrayList<>();
	}

	private final List<Group> groups;
	private final Map<String, String> catOfItem = new HashMap<>();
	private final Map<String, Cat> catByKey = new HashMap<>();

	private Taxonomy(List<Group> groups) {
		this.groups = groups == null ? List.of() : groups;
		for (Group g : this.groups) {
			for (Cat c : g.cats) {
				catByKey.put(c.key, c);
				for (String id : c.items) {
					catOfItem.put(id, c.key);
				}
			}
		}
	}

	public static synchronized Taxonomy get() {
		if (instance == null) {
			List<Group> loaded = List.of();
			try (var in = Taxonomy.class.getResourceAsStream("/data/mintbound/taxonomy.json")) {
				if (in != null) {
					Wrapped w = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), Wrapped.class);
					if (w != null && w.groups != null) {
						loaded = w.groups;
					}
				}
			} catch (Exception e) {
				System.err.println("[mintbound] 读取 taxonomy.json 失败：" + e);
			}
			instance = new Taxonomy(loaded);
		}
		return instance;
	}

	private static final class Wrapped {
		List<Group> groups;
	}

	public List<Group> groups() {
		return groups;
	}

	public boolean hasCat(String key) {
		return catByKey.containsKey(key);
	}

	/** 物品所属二级分类；未收录返回 null。 */
	public String catOf(String itemId) {
		return catOfItem.get(itemId);
	}

	/** 二级分类下的物品 id 列表（未收录返回空表）。 */
	public List<String> itemsOf(String catKey) {
		Cat c = catByKey.get(catKey);
		return c == null ? List.of() : c.items;
	}
}
