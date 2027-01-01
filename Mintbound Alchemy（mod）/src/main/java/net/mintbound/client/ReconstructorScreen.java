package net.mintbound.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.mintbound.econ.Economy;
import net.mintbound.menu.ReconstructorMenu;
import net.mintbound.net.BuyPayload;
import net.mintbound.net.PriceListPayload;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 重构台界面：搜索 + 分页物品网格（8×4）+ 买 1/8/64 + 余额；米色木质风格。 */
public final class ReconstructorScreen extends AbstractContainerScreen<ReconstructorMenu> {
	private static final int COLS = 8;
	private static final int ROWS = 4;
	private static final int CELL = 18;
	private static final int GRID_X = 16;
	private static final int GRID_Y = 36;
	private static final int PER_PAGE = COLS * ROWS;

	private static final int PREV_X = 54;
	private static final int NEXT_X = 108;
	private static final int PAGE_Y = 112;
	private static final int PAGE_W = 14;
	private static final int PAGE_H = 12;

	private static final int BUY_Y = 140;
	private static final int BUY_W = 48;
	private static final int BUY_H = 16;
	private static final int[] BUY_X = { 12, 64, 116 };
	private static final int[] BUY_COUNTS = { 1, 8, 64 };

	private EditBox search;
	private int page;
	private String selectedId = "";

	private List<PriceListPayload.Entry> source;
	private List<PriceListPayload.Entry> visible = List.of();
	private final Map<String, String> names = new HashMap<>();
	private final Map<String, String> lowerNames = new HashMap<>();

	public ReconstructorScreen(ReconstructorMenu menu, Inventory playerInv, Component title) {
		super(menu, playerInv, title, 176, 246);
	}

	@Override
	protected void init() {
		super.init();
		search = new EditBox(font, leftPos + 24, topPos + 20, 132, 12, Component.literal("搜索"));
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

	private void ensureCache() {
		if (source == PriceListPayload.LAST) {
			return;
		}
		source = PriceListPayload.LAST;
		names.clear();
		lowerNames.clear();
		for (PriceListPayload.Entry e : source) {
			if (e.buyMilli() <= 0) {
				continue;
			}
			Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(e.id()));
			if (item == null || item == Items.AIR) {
				continue;
			}
			String name = Component.translatable(item.getDescriptionId()).getString();
			names.put(e.id(), name);
			lowerNames.put(e.id(), name.toLowerCase(Locale.ROOT));
		}
	}

	private void rebuild() {
		ensureCache();
		String q = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
		List<PriceListPayload.Entry> out = new ArrayList<>();
		for (PriceListPayload.Entry e : source) {
			if (e.buyMilli() <= 0) {
				continue;
			}
			String lower = lowerNames.get(e.id());
			if (lower == null) {
				continue;
			}
			if (!q.isEmpty() && !lower.contains(q) && !e.id().contains(q)) {
				continue;
			}
			out.add(e);
		}
		visible = out;
		page = Math.max(0, Math.min(page, maxPage()));
	}

	private int maxPage() {
		return visible.isEmpty() ? 0 : (visible.size() - 1) / PER_PAGE;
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

	@Override
	public void extractBackground(GuiGraphicsExtractor g) {
		super.extractBackground(g);
		if (source != PriceListPayload.LAST) {
			rebuild();
		}
		int l = leftPos;
		int t = topPos;
		Ui.panel(g, l, t, imageWidth, imageHeight);
		// 搜索框
		g.fill(l + 8, t + 18, l + imageWidth - 8, t + 34, Ui.WOOD_DARK);
		g.fill(l + 9, t + 19, l + imageWidth - 9, t + 33, 0xFFE7DCC2);
		g.fill(l + 9, t + 19, l + imageWidth - 9, t + 20, 0xFFC9BA9A);
		// 放大镜小图标
		g.fill(l + 14, t + 22, l + 19, t + 23, Ui.INK_MUTED);
		g.fill(l + 14, t + 26, l + 19, t + 27, Ui.INK_MUTED);
		g.fill(l + 14, t + 22, l + 15, t + 27, Ui.INK_MUTED);
		g.fill(l + 18, t + 22, l + 19, t + 27, Ui.INK_MUTED);
		g.fill(l + 19, t + 26, l + 21, t + 28, Ui.INK_MUTED);
		// 物品网格底
		for (int r = 0; r < ROWS; r++) {
			for (int c = 0; c < COLS; c++) {
				Ui.slot(g, l + GRID_X + c * CELL, t + GRID_Y + r * CELL);
			}
		}
		// 选中高亮
		int sel = selectedIndex();
		if (sel >= page * PER_PAGE && sel < (page + 1) * PER_PAGE) {
			int inPage = sel - page * PER_PAGE;
			int cx = l + GRID_X + (inPage % COLS) * CELL;
			int cy = t + GRID_Y + (inPage / COLS) * CELL;
			// 26.4 的 outline(x, y, width, height, color)
			g.outline(cx - 1, cy - 1, 18, 18, 0xFFD9A441);
		}
		// 玩家背包格
		for (Slot slot : menu.slots) {
			Ui.slot(g, l + slot.x, t + slot.y);
		}
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor g) {
		// 26.4 的 extractContents 已对 extractLabels 做 pose.translate(leftPos, topPos) 平移，
		// 这里坐标原点即面板左上角，直接用相对坐标；鼠标坐标仍是屏幕绝对坐标，比较前先减回面板原点。
		int mx = g.mouseX() - leftPos;
		int my = g.mouseY() - topPos;
		Ui.centered(g, font, title.getString(), imageWidth / 2, 7, Ui.INK);
		String balance = "余额 " + Economy.formatExact(Economy.balanceMilli(minecraft.player));
		g.text(font, balance, imageWidth - 8 - font.width(balance), 7, Ui.INK_MUTED, false);

		// 翻页
		boolean prevHover = Ui.inside(mx, my, PREV_X, PAGE_Y, PAGE_W, PAGE_H);
		boolean nextHover = Ui.inside(mx, my, NEXT_X, PAGE_Y, PAGE_W, PAGE_H);
		Ui.arrow(g, PREV_X + 4, PAGE_Y + 2, -1, page > 0 ? (prevHover ? 0xFFB8862F : Ui.INK) : 0xFFB9AC94);
		Ui.arrow(g, NEXT_X + 4, PAGE_Y + 2, 1, page < maxPage() ? (nextHover ? 0xFFB8862F : Ui.INK) : 0xFFB9AC94);
		Ui.centered(g, font, (page + 1) + "/" + (maxPage() + 1), 88, PAGE_Y + 2, Ui.INK);

		// 网格物品
		for (int i = 0; i < PER_PAGE; i++) {
			int idx = page * PER_PAGE + i;
			if (idx >= visible.size()) {
				break;
			}
			PriceListPayload.Entry e = visible.get(idx);
			Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(e.id()));
			if (item == null || item == Items.AIR) {
				continue;
			}
			int cx = GRID_X + (i % COLS) * CELL;
			int cy = GRID_Y + (i / COLS) * CELL;
			g.item(new ItemStack(item), cx, cy);
			if (!e.id().equals(selectedId) && Ui.inside(mx, my, cx - 1, cy - 1, 18, 18)) {
				g.outline(cx - 1, cy - 1, 18, 18, 0xFFEADBB8);
			}
		}
		// 空结果提示
		if (visible.isEmpty()) {
			Ui.centered(g, font, "没有找到匹配的物品", imageWidth / 2, 74, Ui.INK_MUTED);
		}

		// 选中信息
		PriceListPayload.Entry sel = selectedId.isEmpty() ? null : findEntry(selectedId);
		if (sel != null) {
			String name = names.getOrDefault(sel.id(), sel.id());
			String info = name + "  买 " + Economy.formatMilli(sel.buyMilli()) + " / 卖 "
					+ Economy.formatMilli(sel.sellMilli());
			if (font.width(info) > imageWidth - 16) {
				info = font.plainSubstrByWidth(info, imageWidth - 16);
			}
			g.text(font, info, 8, 128, Ui.INK, false);
		} else {
			g.text(font, "点选物品购买 · 滚轮翻页", 8, 128, Ui.INK_MUTED, false);
		}

		// 购买按钮
		boolean can = sel != null;
		for (int i = 0; i < 3; i++) {
			boolean hover = Ui.inside(mx, my, BUY_X[i], BUY_Y, BUY_W, BUY_H);
			Ui.button(g, font, BUY_X[i], BUY_Y, BUY_W, BUY_H, "买 " + BUY_COUNTS[i],
					hover && can, can);
		}
	}

	private PriceListPayload.Entry findEntry(String id) {
		for (PriceListPayload.Entry e : visible) {
			if (e.id().equals(id)) {
				return e;
			}
		}
		return null;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.isLeftMouse()) {
			double x = event.x();
			double y = event.y();
			if (Ui.inside(x, y, leftPos + PREV_X, topPos + PAGE_Y, PAGE_W, PAGE_H)) {
				if (page > 0) {
					page--;
				}
				return true;
			}
			if (Ui.inside(x, y, leftPos + NEXT_X, topPos + PAGE_Y, PAGE_W, PAGE_H)) {
				if (page < maxPage()) {
					page++;
				}
				return true;
			}
			int gx = (int) Math.floor((x - leftPos - GRID_X) / CELL);
			int gy = (int) Math.floor((y - topPos - GRID_Y) / CELL);
			if (gx >= 0 && gx < COLS && gy >= 0 && gy < ROWS) {
				int idx = page * PER_PAGE + gy * COLS + gx;
				if (idx >= 0 && idx < visible.size()) {
					selectedId = visible.get(idx).id();
					return true;
				}
			}
			for (int i = 0; i < 3; i++) {
				if (Ui.inside(x, y, leftPos + BUY_X[i], topPos + BUY_Y, BUY_W, BUY_H)) {
					if (!selectedId.isEmpty()) {
						ClientPacketDistributor.sendToServer(new BuyPayload(selectedId, BUY_COUNTS[i]));
					}
					return true;
				}
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		if (Ui.inside(x, y, leftPos + GRID_X - 2, topPos + GRID_Y - 2, COLS * CELL + 4, ROWS * CELL + 4)) {
			int np = Math.max(0, Math.min(maxPage(), page - (int) Math.signum(scrollY)));
			if (np != page) {
				page = np;
			}
			return true;
		}
		return super.mouseScrolled(x, y, scrollX, scrollY);
	}
}
