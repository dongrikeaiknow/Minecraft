package net.mintbound.client;

import java.util.List;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.mintbound.econ.Economy;
import net.mintbound.menu.DissolverMenu;
import net.mintbound.net.DissolvePayload;
import net.mintbound.net.PriceListPayload;

/** 溶解器界面：3×3 多格输入 + 合计预览 + 溶解 1 个 / 全部回收；米色木质风格。 */
public final class DissolverScreen extends AbstractContainerScreen<DissolverMenu> {
	private static final int BTN1_X = 28;
	private static final int BTN2_X = 92;
	private static final int BTN_Y = 102;
	private static final int BTN_W = 56;
	private static final int BTN_H = 16;

	public DissolverScreen(DissolverMenu menu, Inventory playerInv, Component title) {
		super(menu, playerInv, title, 176, 204);
	}

	private void send(boolean all) {
		ClientPacketDistributor.sendToServer(new DissolvePayload(all));
	}

	/** 客户端卖价查询：用服务端下发的价目表，联机时也准确。 */
	private static int sellMilli(String id) {
		PriceListPayload.Entry entry = PriceListPayload.LAST_MAP.get(id);
		return entry == null ? 0 : entry.sellMilli();
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g) {
		super.extractBackground(g);
		int l = leftPos;
		int t = topPos;
		Ui.panel(g, l, t, imageWidth, imageHeight);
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
		Ui.centered(g, font, title.getString(), imageWidth / 2, 8, Ui.INK);
		String balance = "余额 " + Economy.formatExact(Economy.balanceMilli(minecraft.player));
		g.text(font, balance, imageWidth - 8 - font.width(balance), 8, Ui.INK_MUTED, false);

		List<ItemStack> stacks = menu.inputStacks();
		Economy.Preview preview = Economy.previewDissolve(stacks, true, DissolverScreen::sellMilli);
		boolean can = preview.count() > 0;
		if (preview.count() > 0) {
			if (preview.copper() >= 1) {
				String line = "合计可回收 " + preview.copper() + " 铜锭";
				g.text(font, line, 8, 81, Ui.GOOD, false);
				if (preview.lostMilli() > 0 || preview.lostUnits() > 0) {
					g.text(font, "零头舍去", 10 + font.width(line), 81, Ui.INK_MUTED, false);
				}
			} else {
				g.text(font, "合计不足 1 铜锭，多放几格", 8, 81, Ui.BAD, false);
			}
		} else if (preview.skipped() > 0) {
			g.text(font, "物品不可回收（附魔/受损/无定价）", 8, 81, Ui.BAD, false);
		} else {
			g.text(font, "把物品放进 3×3 格子，可整批回收", 8, 81, Ui.INK_MUTED, false);
		}
		g.text(font, "货币按面值回收，其它含 " + Economy.lossPercent() + " 损耗", 8, 91, Ui.INK_MUTED, false);

		boolean hover1 = Ui.inside(mx, my, BTN1_X, BTN_Y, BTN_W, BTN_H);
		boolean hover2 = Ui.inside(mx, my, BTN2_X, BTN_Y, BTN_W, BTN_H);
		Ui.button(g, font, BTN1_X, BTN_Y, BTN_W, BTN_H, "溶解 1 个", hover1 && can, can);
		Ui.button(g, font, BTN2_X, BTN_Y, BTN_W, BTN_H, "全部回收", hover2 && can, can);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.isLeftMouse()) {
			double x = event.x();
			double y = event.y();
			if (Ui.inside(x, y, leftPos + BTN1_X, topPos + BTN_Y, BTN_W, BTN_H)) {
				if (Economy.previewDissolve(menu.inputStacks(), false, DissolverScreen::sellMilli).count() > 0) {
					send(false);
				}
				return true;
			}
			if (Ui.inside(x, y, leftPos + BTN2_X, topPos + BTN_Y, BTN_W, BTN_H)) {
				if (Economy.previewDissolve(menu.inputStacks(), true, DissolverScreen::sellMilli).count() > 0) {
					send(true);
				}
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}
}
