package net.mintbound.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.mintbound.econ.Economy;
import net.mintbound.menu.ReconstructorMenu;
import net.mintbound.net.BuyPayload;
import net.mintbound.net.PriceListPayload;

/** 重构台界面：搜索 + 可滚动价目表 + 购买按钮。 */
public final class ReconstructorScreen extends AbstractContainerScreen<ReconstructorMenu> {
	private static final int LIST_TOP = 34;
	private static final int ROW_H = 20;
	private static final int ROWS = 4;
	private static final int LIST_BOTTOM = LIST_TOP + ROWS * ROW_H; // 114

	private EditBox search;
	private int scroll;
	private String selectedId = "";

	public ReconstructorScreen(ReconstructorMenu menu, Inventory playerInv, Component title) {
		super(menu, playerInv, title, 176, 224);
	}

	@Override
	protected void init() {
		super.init();
		search = new EditBox(font, leftPos + 8, topPos + 16, imageWidth - 16, 14, Component.literal("搜索"));
		search.setHint(Component.literal("搜索物品名…"));
		search.setResponder(s -> scroll = 0);
		addRenderableWidget(search);
		int btnY = topPos + 116;
		addRenderableWidget(Button.builder(Component.literal("买 1"), b -> buy(1))
				.bounds(leftPos + 8, btnY, 52, 16).build());
		addRenderableWidget(Button.builder(Component.literal("买 8"), b -> buy(8))
				.bounds(leftPos + 62, btnY, 52, 16).build());
		addRenderableWidget(Button.builder(Component.literal("买 64"), b -> buy(64))
				.bounds(leftPos + 116, btnY, 52, 16).build());
	}

	private List<PriceListPayload.Entry> filtered() {
		String query = search == null ? "" : search.getValue().trim().toLowerCase();
		List<PriceListPayload.Entry> out = new ArrayList<>();
		for (PriceListPayload.Entry entry : PriceListPayload.LAST) {
			if (entry.buyMilli() <= 0) {
				continue;
			}
			if (!query.isEmpty()) {
				Item item = minecraft.level == null ? null
						: net.minecraft.core.registries.BuiltInRegistries.ITEM
								.getValue(net.minecraft.resources.Identifier.parse(entry.id()));
				if (item == null || item == net.minecraft.world.item.Items.AIR) {
					continue;
				}
				String name = Component.translatable(item.getDescriptionId()).getString().toLowerCase();
				if (!name.contains(query) && !entry.id().contains(query)) {
					continue;
				}
			}
			out.add(entry);
		}
		return out;
	}

	private void buy(int count) {
		if (selectedId.isEmpty()) {
			return;
		}
		net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(new BuyPayload(selectedId, count));
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g) {
		super.extractBackground(g);
		int l = leftPos;
		int t = topPos;
		g.fill(l, t, l + imageWidth, t + imageHeight, 0xF0101015);
		g.outline(l, t, l + imageWidth, t + imageHeight, 0xFF5A5A6A);
		// 列表底
		g.fill(l + 4, t + LIST_TOP - 2, l + imageWidth - 4, t + LIST_BOTTOM + 2, 0xFF1A1A22);
		g.outline(l + 4, t + LIST_TOP - 2, l + imageWidth - 4, t + LIST_BOTTOM + 2, 0xFF444450);
		for (Slot slot : menu.slots) {
			g.fill(l + slot.x - 1, t + slot.y - 1, l + slot.x + 17, t + slot.y + 17, 0xFF2A2A35);
			g.outline(l + slot.x - 1, t + slot.y - 1, l + slot.x + 17, t + slot.y + 17, 0xFF55555F);
		}
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor g) {
		g.text(font, title, leftPos + 8, topPos + 6, 0xFFE8C878);
		String balance = "余额 " + Economy.totalValue(minecraft.player) + " 铜";
		g.text(font, balance, leftPos + imageWidth - 8 - font.width(balance), topPos + 6, 0xFFAAAAAA);

		List<PriceListPayload.Entry> entries = filtered();
		int maxScroll = Math.max(0, entries.size() - ROWS);
		if (scroll > maxScroll) {
			scroll = maxScroll;
		}
		int l = leftPos;
		int t = topPos;
		for (int row = 0; row < ROWS; row++) {
			int index = scroll + row;
			if (index >= entries.size()) {
				break;
			}
			PriceListPayload.Entry entry = entries.get(index);
			int rowY = t + LIST_TOP + row * ROW_H;
			boolean selected = entry.id().equals(selectedId);
			int mouseX = g.mouseX();
			int mouseY = g.mouseY();
			boolean hovered = mouseX >= l + 4 && mouseX < l + imageWidth - 4
					&& mouseY >= rowY && mouseY < rowY + ROW_H;
			if (selected) {
				g.fill(l + 5, rowY, l + imageWidth - 5, rowY + ROW_H, 0x50E8C878);
			} else if (hovered) {
				g.fill(l + 5, rowY, l + imageWidth - 5, rowY + ROW_H, 0x30FFFFFF);
			}
			Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM
					.getValue(net.minecraft.resources.Identifier.parse(entry.id()));
			if (item != null && item != net.minecraft.world.item.Items.AIR) {
				g.item(new ItemStack(item), l + 6, rowY + 1);
				String name = Component.translatable(item.getDescriptionId()).getString();
				name = font.plainSubstrByWidth(name, imageWidth - 100);
				g.text(font, name, l + 26, rowY + 6, 0xFFDCDCE4);
			}
			String price = Economy.formatMilli(entry.buyMilli());
			g.text(font, price, l + imageWidth - 10 - font.width(price), rowY + 6,
					entry.buyMilli() % Economy.MILLI == 0 ? 0xFFC8C8D0 : 0xFF9FCC9F);
		}

		// 选中信息
		PriceListPayload.Entry selected = selectedId.isEmpty() ? null : PriceListPayload.LAST_MAP.get(selectedId);
		if (selected != null) {
			Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM
					.getValue(net.minecraft.resources.Identifier.parse(selected.id()));
			String name = item == null || item == net.minecraft.world.item.Items.AIR ? selected.id()
					: Component.translatable(item.getDescriptionId()).getString();
			String info = name + "  买 " + Economy.formatMilli(selected.buyMilli()) + " / 卖 "
					+ Economy.formatMilli(selected.sellMilli());
			g.text(font, info, l + 8, t + 134, 0xFFE8C878);
		} else {
			g.text(font, "点选物品后按按钮购买 · 滚轮翻页", l + 8, t + 134, 0xFF888890);
		}
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		if (y >= topPos + LIST_TOP && y < topPos + LIST_BOTTOM) {
			scroll = Math.max(0, scroll - (int) Math.signum(scrollY));
			return true;
		}
		return super.mouseScrolled(x, y, scrollX, scrollY);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double x = event.x();
		double y = event.y();
		if (event.isLeftMouse() && x >= leftPos + 4 && x < leftPos + imageWidth - 4
				&& y >= topPos + LIST_TOP && y < topPos + LIST_BOTTOM) {
			List<PriceListPayload.Entry> entries = filtered();
			int index = scroll + (int) ((y - topPos - LIST_TOP) / ROW_H);
			if (index >= 0 && index < entries.size()) {
				selectedId = entries.get(index).id();
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}
}
