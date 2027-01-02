package net.mintbound.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.mintbound.econ.Economy;
import net.mintbound.menu.ReconstructorMenu;
import net.mintbound.net.BuyPayload;
import net.mintbound.net.FavoritePayload;
import net.mintbound.net.PriceListPayload;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 重构台界面（v0.4.0）：左侧一级分类（收藏 + 10 组），右侧二级分类标签 + 8×4 物品格；
 * 左键选中/购买，右键物品或分类标签切换收藏；搜索框有字时临时忽略分类、全库搜索。
 * 只进不卖，价格条只显示买入价。
 */
public final class ReconstructorScreen extends AbstractContainerScreen<ReconstructorMenu>
		implements PriceListPayload.PriceListRefreshable {
	private static final int W = 288;
	private static final int H = 190;
	private static final int COLS = 8;
	private static final int ROWS = 4;
	private static final int CELL = 18;
	private static final int PER_PAGE = COLS * ROWS;
	private static final int SIDE_X = 8;
	private static final int SIDE_Y = 36;
	private static final int SIDE_W = 64;
	private static final int SIDE_H = 13;
	private static final int SIDE_STEP = 13;
	private static final int RX = 76;
	private static final int RW = 204;
	private static final int CY = 34;
	private static final int GRID_X = RX + (RW - COLS * CELL) / 2;
	private static final int CHIP_H = 10;
	private static final int CHIP_STEP = 11;
	private static final int BUY_W = 48;
	private static final int BUY_H = 16;
	private static final int[] BUY_COUNTS = { 1, 8, 64 };

	private static final int C_CHIP = 0xFFEADBB8;
	private static final int C_CHIP_SEL = 0xFFE2C078;
	private static final int C_SIDE_SEL = 0xFFE6C98C;
	private static final int C_SIDE_HOVER = 0xFFEADBB8;
	private static final int C_FAV = 0xFFB8862F;

	private EditBox search;
	private int groupIdx = 0; // 0 = 收藏；1..N = 一级分类
	private String selCat = "";
	private int page = 0;
	private String selectedId = "";

	private List<PriceListPayload.Entry> source;
	private List<PriceListPayload.Entry> visible = List.of();
	private final Map<String, PriceListPayload.Entry> byId = new HashMap<>();
	private final Map<String, String> names = new HashMap<>();
	private final Map<String, String> lowerNames = new HashMap<>();
	private final Map<String, List<String>> catItems = new HashMap<>();
	private List<String> favCache = List.of();

	public ReconstructorScreen(ReconstructorMenu menu, Inventory playerInv, Component title) {
		super(menu, playerInv, title, W, H);
	}

	@Override
	protected void init() {
		super.init();
		search = new EditBox(font, leftPos + 80, topPos + 20, 194, 10, Component.literal("搜索"));
		search.setBordered(false);
		search.setTextColor(Ui.INK);
		search.setHint(Component.literal("搜索物品…"));
		search.setResponder(s -> {
			page = 0;
			rebuild();
		});
		addRenderableWidget(search);
		rebuild();
	}

	// ---------- 数据缓存 ----------

	private void ensureCache() {
		if (source == PriceListPayload.LAST) {
			return;
		}
		source = PriceListPayload.LAST;
		byId.clear();
		names.clear();
		lowerNames.clear();
		catItems.clear();
		for (PriceListPayload.Entry e : source) {
			if (e.buyZhu() <= 0 || !byId.containsKey(e.id())) {
				byId.put(e.id(), e);
			}
			Item item = itemOf(e.id());
			if (item == null) {
				continue;
			}
			String name = Component.translatable(item.getDescriptionId()).getString();
			names.put(e.id(), name);
			lowerNames.put(e.id(), name.toLowerCase(Locale.ROOT));
		}
		for (PriceListPayload.TaxGroup g : PriceListPayload.GROUPS) {
			for (PriceListPayload.TaxCat c : g.cats()) {
				catItems.put(c.key(), c.items());
			}
		}
	}

	private static Item itemOf(String id) {
		try {
			Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(id));
			return item == Items.AIR ? null : item;
		} catch (Exception e) {
			return null;
		}
	}

	private String query() {
		return search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
	}

	private PriceListPayload.TaxGroup currentGroup() {
		if (groupIdx <= 0 || groupIdx > PriceListPayload.GROUPS.size()) {
			return null;
		}
		return PriceListPayload.GROUPS.get(groupIdx - 1);
	}

	private List<String> groupKeys() {
		List<String> keys = new ArrayList<>();
		for (PriceListPayload.TaxGroup g : PriceListPayload.GROUPS) {
			keys.add(g.key());
		}
		return keys;
	}

	private void syncFavorites() {
		List<String> now = List.copyOf(Economy.favorites(minecraft.player));
		if (!now.equals(favCache)) {
			favCache = now;
			rebuild();
		}
	}

	private boolean isFav(String key) {
		return favCache.contains(key);
	}

	/** 价目表收包后即时刷新（界面开着时避免空格子）。 */
	@Override
	public void refreshPriceData() {
		source = new ArrayList<>();
		page = 0;
		rebuild();
	}

	private void rebuild() {
		ensureCache();
		favCache = List.copyOf(Economy.favorites(minecraft.player));
		String q = query();
		List<PriceListPayload.Entry> out = new ArrayList<>();
		if (!q.isEmpty()) {
			for (PriceListPayload.Entry e : source) {
				if (e.buyZhu() <= 0) {
					continue;
				}
				String lower = lowerNames.get(e.id());
				if (lower == null) {
					continue;
				}
				if (lower.contains(q) || e.id().toLowerCase(Locale.ROOT).contains(q)) {
					out.add(e);
				}
			}
		} else if (groupIdx == 0) {
			for (String fav : favCache) {
				if (fav.startsWith("item:")) {
					PriceListPayload.Entry e = byId.get(fav.substring(5));
					if (e != null && e.buyZhu() > 0) {
						out.add(e);
					}
				}
			}
		} else {
			PriceListPayload.TaxGroup g = currentGroup();
			if (g != null) {
				boolean found = false;
				for (PriceListPayload.TaxCat c : g.cats()) {
					if (c.key().equals(selCat)) {
						found = true;
						break;
					}
				}
				if (!found && !g.cats().isEmpty()) {
					selCat = g.cats().get(0).key();
				}
				for (PriceListPayload.TaxCat c : g.cats()) {
					if (!c.key().equals(selCat)) {
						continue;
					}
					for (String id : c.items()) {
						PriceListPayload.Entry e = byId.get(id);
						if (e != null && e.buyZhu() > 0) {
							out.add(e);
						}
					}
				}
			}
		}
		visible = out;
		page = Math.max(0, Math.min(page, maxPage()));
		if (!selectedId.isEmpty() && findEntry(selectedId) == null) {
			selectedId = "";
		}
	}

	private int maxPage() {
		return visible.isEmpty() ? 0 : (visible.size() - 1) / PER_PAGE;
	}

	private PriceListPayload.Entry findEntry(String id) {
		for (PriceListPayload.Entry e : visible) {
			if (e.id().equals(id)) {
				return e;
			}
		}
		return null;
	}

	private int selectedIndex() {
		if (selectedId.isEmpty()) {
			return -1;
		}
		for (int i = 0; i < visible.size(); i++) {
			if (visible.get(i).id().equals(selectedId)) {
				return i;
			}
		}
		return -1;
	}

	private static String displayCat(String key) {
		int p = key.indexOf('：');
		return p >= 0 ? key.substring(p + 1) : key;
	}

	// ---------- 布局 ----------

	private static final class Chip {
		final String key;
		final String label;
		final int x;
		final int y;
		final int w;

		Chip(String key, String label, int x, int y, int w) {
			this.key = key;
			this.label = label;
			this.x = x;
			this.y = y;
			this.w = w;
		}
	}

	private static final class Layout {
		int gridY;
		int infoY;
		int btnY;
		int btnX0;
		final List<Chip> chips = new ArrayList<>();
		boolean searchMode;
	}

	private Layout computeLayout() {
		Layout L = new Layout();
		String q = query();
		L.searchMode = !q.isEmpty();
		if (L.searchMode) {
			L.gridY = CY + 14;
		} else {
			List<String> keys = new ArrayList<>();
			boolean favView = groupIdx == 0;
			if (favView) {
				for (String f : favCache) {
					if (f.startsWith("cat:")) {
						keys.add(f.substring(4));
					}
				}
			} else {
				PriceListPayload.TaxGroup g = currentGroup();
				if (g != null) {
					for (PriceListPayload.TaxCat c : g.cats()) {
						keys.add(c.key());
					}
				}
			}
			int x = RX;
			int rowY = CY;
			for (String key : keys) {
				String label = (favView ? "★ " : "") + displayCat(key);
				int w = font.width(label) + 8;
				if (x > RX && x + w > RX + RW) {
					x = RX;
					rowY += CHIP_STEP;
				}
				L.chips.add(new Chip(key, label, x, rowY, w));
				x += w + 2;
			}
			L.gridY = L.chips.isEmpty() ? CY + 2 : rowY + CHIP_H + 3;
		}
		L.infoY = L.gridY + ROWS * CELL + 3;
		L.btnX0 = RX + (RW - (3 * BUY_W + 2 * 6)) / 2;
		L.btnY = L.gridY + ROWS * CELL + 14;
		return L;
	}

	private int sideRowY(int i) {
		return SIDE_Y + i * SIDE_STEP;
	}

	// ---------- 绘制 ----------

	@Override
	public void extractBackground(GuiGraphicsExtractor g) {
		super.extractBackground(g);
		if (source != PriceListPayload.LAST) {
			rebuild();
		}
		syncFavorites();
		Layout L = computeLayout();
		int l = leftPos;
		int t = topPos;
		Ui.panel(g, l, t, W, H);
		// 搜索框底
		g.fill(l + 74, t + 17, l + W - 6, t + 33, Ui.WOOD_DARK);
		g.fill(l + 75, t + 18, l + W - 7, t + 32, 0xFFE7DCC2);
		g.fill(l + 75, t + 18, l + W - 7, t + 19, 0xFFC9BA9A);
		// 左侧栏选中底色
		g.fill(l + SIDE_X, t + sideRowY(groupIdx), l + SIDE_X + SIDE_W, t + sideRowY(groupIdx) + SIDE_H - 1, C_SIDE_SEL);
		// 物品格
		for (int r = 0; r < ROWS; r++) {
			for (int c = 0; c < COLS; c++) {
				Ui.slot(g, l + GRID_X + c * CELL, t + L.gridY + r * CELL);
			}
		}
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor g) {
		// 26.4 的 extractContents 已对 extractLabels 做 pose.translate(leftPos, topPos)，坐标原点即面板左上角；
		// 鼠标坐标仍是屏幕绝对坐标，比较前先减回面板原点。
		int mx = g.mouseX() - leftPos;
		int my = g.mouseY() - topPos;
		Layout L = computeLayout();

		g.text(font, title.getString(), 8, 6, Ui.INK, false);
		String balance = "余额 " + Economy.formatZhu(Economy.balanceZhu(minecraft.player));
		g.text(font, balance, W - 8 - font.width(balance), 6, Ui.INK_MUTED, false);

		// 左侧：收藏 + 10 个一级分类
		List<String> groups = groupKeys();
		for (int i = 0; i <= groups.size(); i++) {
			int y = sideRowY(i);
			String label = i == 0 ? "★ 收藏" : groups.get(i - 1);
			boolean hover = Ui.inside(mx, my, SIDE_X, y, SIDE_W, SIDE_H - 1);
			if (hover && groupIdx != i) {
				g.fill(SIDE_X, y, SIDE_X + SIDE_W, y + SIDE_H - 1, C_SIDE_HOVER);
			}
			int color = groupIdx == i ? Ui.INK : Ui.INK_MUTED;
			g.text(font, label, SIDE_X + 4, y + (SIDE_H - 8) / 2, color, false);
		}

		// 右侧：搜索提示 或 二级分类标签
		if (L.searchMode) {
			String q = search.getValue().trim();
			String text = "搜索：" + q + "（" + visible.size() + " 个）";
			if (font.width(text) > RW) {
				text = font.plainSubstrByWidth(text, RW);
			}
			g.text(font, text, RX, CY + 1, Ui.INK, false);
		} else {
			for (Chip c : L.chips) {
				boolean sel = groupIdx > 0 && c.key.equals(selCat);
				boolean hover = Ui.inside(mx, my, c.x, c.y, c.w, CHIP_H);
				int bg = sel ? C_CHIP_SEL : (hover ? 0xFFF2E4C4 : C_CHIP);
				g.fill(c.x, c.y, c.x + c.w, c.y + CHIP_H, bg);
				if (sel) {
					g.fill(c.x, c.y + CHIP_H - 1, c.x + c.w, c.y + CHIP_H, Ui.WOOD_DARK);
				}
				Ui.centered(g, font, c.label, c.x + c.w / 2, c.y + 1, Ui.INK);
			}
		}

		// 物品格内容
		for (int i = 0; i < PER_PAGE; i++) {
			int idx = page * PER_PAGE + i;
			if (idx >= visible.size()) {
				break;
			}
			PriceListPayload.Entry e = visible.get(idx);
			Item item = itemOf(e.id());
			if (item == null) {
				continue;
			}
			int cx = GRID_X + (i % COLS) * CELL;
			int cy = L.gridY + (i / COLS) * CELL;
			g.item(new ItemStack(item), cx, cy);
			if (!e.id().equals(selectedId) && Ui.inside(mx, my, cx - 1, cy - 1, 18, 18)) {
				g.outline(cx - 1, cy - 1, 18, 18, 0xFFEADBB8);
			}
		}
		int sel = selectedIndex();
		if (sel >= page * PER_PAGE && sel < (page + 1) * PER_PAGE) {
			int inPage = sel - page * PER_PAGE;
			int cx = GRID_X + (inPage % COLS) * CELL;
			int cy = L.gridY + (inPage / COLS) * CELL;
			g.outline(cx - 1, cy - 1, 18, 18, 0xFFD9A441);
		}

		// 空页提示
		if (visible.isEmpty()) {
			String hint;
			if (L.searchMode) {
				hint = "没有找到匹配的物品";
			} else if (groupIdx == 0) {
				hint = "还没有收藏的物品或分类：在分类里右键收藏";
			} else {
				hint = "这个分类暂时没有物品";
			}
			if (font.width(hint) > RW - 4) {
				hint = font.plainSubstrByWidth(hint, RW - 4);
			}
			Ui.centered(g, font, hint, RX + RW / 2, L.gridY + ROWS * CELL / 2 - 4, Ui.INK_MUTED);
		}

		// 选中信息 + 翻页
		PriceListPayload.Entry selEntry = selectedId.isEmpty() ? null : findEntry(selectedId);
		int infoMax = RW - 58;
		if (selEntry != null) {
			String info = names.getOrDefault(selEntry.id(), selEntry.id());
			String price = "  买入 " + Economy.formatZhu(selEntry.buyZhu()) + "/个";
			if (isFav("item:" + selEntry.id())) {
				info = "★ " + info;
			}
			if (font.width(info + price) > infoMax) {
				info = font.plainSubstrByWidth(info, Math.max(10, infoMax - font.width(price)));
			}
			g.text(font, info + price, RX, L.infoY, Ui.INK, false);
		} else {
			g.text(font, "左键选中 · 右键收藏 · 滚轮翻页", RX, L.infoY, Ui.INK_MUTED, false);
		}
		int pvx = W - 46;
		int nx = W - 14;
		boolean prevHover = Ui.inside(mx, my, pvx, L.infoY - 2, 12, 12);
		boolean nextHover = Ui.inside(mx, my, nx, L.infoY - 2, 12, 12);
		Ui.arrow(g, pvx + 3, L.infoY - 1, -1, page > 0 ? (prevHover ? 0xFFB8862F : Ui.INK) : 0xFFB9AC94);
		Ui.arrow(g, nx + 3, L.infoY - 1, 1, page < maxPage() ? (nextHover ? 0xFFB8862F : Ui.INK) : 0xFFB9AC94);
		Ui.centered(g, font, (page + 1) + "/" + (maxPage() + 1), W - 27, L.infoY, Ui.INK);

		// 买 1 / 8 / 64
		boolean can = selEntry != null;
		for (int i = 0; i < 3; i++) {
			int bx = L.btnX0 + i * (BUY_W + 6);
			boolean hover = Ui.inside(mx, my, bx, L.btnY, BUY_W, BUY_H);
			Ui.button(g, font, bx, L.btnY, BUY_W, BUY_H, "买 " + BUY_COUNTS[i], hover && can, can);
		}
	}

	// ---------- 交互 ----------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double x = event.x() - leftPos;
		double y = event.y() - topPos;
		Layout L = computeLayout();

		if (event.isRightMouse()) {
			for (Chip c : L.chips) {
				if (Ui.inside(x, y, c.x, c.y, c.w, CHIP_H)) {
					ClientPacketDistributor.sendToServer(new FavoritePayload("cat:" + c.key));
					return true;
				}
			}
			int gi = gridIndexAt(L, x, y);
			if (gi >= 0) {
				PriceListPayload.Entry e = visible.get(gi);
				ClientPacketDistributor.sendToServer(new FavoritePayload("item:" + e.id()));
				selectedId = e.id();
				return true;
			}
			return super.mouseClicked(event, doubleClick);
		}

		if (event.isLeftMouse()) {
			// 左侧分类
			if (Ui.inside(x, y, SIDE_X, SIDE_Y, SIDE_W, (groupKeys().size() + 1) * SIDE_STEP)) {
				int i = (int) Math.floor((y - SIDE_Y) / SIDE_STEP);
				if (i >= 0 && i <= groupKeys().size()) {
					groupIdx = i;
					selCat = "";
					selectedId = "";
					page = 0;
					if (search != null && !search.getValue().isEmpty()) {
						search.setValue("");
					}
					rebuild();
					return true;
				}
			}
			// 二级标签
			for (Chip c : L.chips) {
				if (Ui.inside(x, y, c.x, c.y, c.w, CHIP_H)) {
					if (groupIdx == 0) {
						// 收藏页的分类卡片：跳转到对应分类
						PriceListPayload.TaxGroup g = findGroupOfCat(c.key);
						if (g != null) {
							groupIdx = PriceListPayload.GROUPS.indexOf(g) + 1;
							selCat = c.key;
							selectedId = "";
							page = 0;
							rebuild();
						}
					} else {
						selCat = c.key;
						selectedId = "";
						page = 0;
						rebuild();
					}
					return true;
				}
			}
			// 翻页箭头
			if (Ui.inside(x, y, W - 48, L.infoY - 3, 14, 14)) {
				if (page > 0) {
					page--;
				}
				return true;
			}
			if (Ui.inside(x, y, W - 18, L.infoY - 3, 16, 14)) {
				if (page < maxPage()) {
					page++;
				}
				return true;
			}
			// 物品格
			int gi = gridIndexAt(L, x, y);
			if (gi >= 0) {
				selectedId = visible.get(gi).id();
				return true;
			}
			// 购买按钮
			if (selectedId.isEmpty()) {
				return super.mouseClicked(event, doubleClick);
			}
			for (int i = 0; i < 3; i++) {
				int bx = L.btnX0 + i * (BUY_W + 6);
				if (Ui.inside(x, y, bx, L.btnY, BUY_W, BUY_H)) {
					ClientPacketDistributor.sendToServer(new BuyPayload(selectedId, BUY_COUNTS[i]));
					return true;
				}
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	private PriceListPayload.TaxGroup findGroupOfCat(String catKey) {
		for (PriceListPayload.TaxGroup g : PriceListPayload.GROUPS) {
			for (PriceListPayload.TaxCat c : g.cats()) {
				if (c.key().equals(catKey)) {
					return g;
				}
			}
		}
		return null;
	}

	/** 鼠标落在物品格上时返回 visible 下标，否则 -1。 */
	private int gridIndexAt(Layout L, double x, double y) {
		int gx = (int) Math.floor((x - GRID_X) / CELL);
		int gy = (int) Math.floor((y - L.gridY) / CELL);
		if (gx < 0 || gx >= COLS || gy < 0 || gy >= ROWS) {
			return -1;
		}
		int idx = page * PER_PAGE + gy * COLS + gx;
		return (idx >= 0 && idx < visible.size()) ? idx : -1;
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		Layout L = computeLayout();
		if (Ui.inside(x - leftPos, y - topPos, GRID_X - 2, L.gridY - 2, COLS * CELL + 4, ROWS * CELL + 4)) {
			int np = Math.max(0, Math.min(maxPage(), page - (int) Math.signum(scrollY)));
			if (np != page) {
				page = np;
			}
			return true;
		}
		return super.mouseScrolled(x, y, scrollX, scrollY);
	}
}
