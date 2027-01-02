package net.mintbound.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.mintbound.econ.Economy;
import net.mintbound.menu.DissolverMenu;
import net.mintbound.net.ExchangePayload;

/** 钱庄界面（方块 id 仍为 dissolver）：只做货币互换，铜锭 ↔ 铁锭 ↔ 钻石 ↔ 钻石块，8:1 / 9:1 双向平价。 */
public final class DissolverScreen extends AbstractContainerScreen<DissolverMenu> {
	private static final int BTN_W = 84;
	private static final int BTN_H = 16;
	private static final int BTN_X1 = 12;
	private static final int BTN_X2 = 104;
	private static final int[] BTN_Y = { 40, 64, 88 };

	private static final String[] LABELS = {
			"8 铜锭 → 1 铁锭", "1 铁锭 → 8 铜锭",
			"8 铁锭 → 1 钻石", "1 钻石 → 8 铁锭",
			"9 钻石 → 1 钻石块", "1 钻石块 → 9 钻石",
	};
	private static final String[] FROM = {
			"minecraft:copper_ingot", "minecraft:iron_ingot",
			"minecraft:iron_ingot", "minecraft:diamond",
			"minecraft:diamond", "minecraft:diamond_block",
	};
	private static final String[] TO = {
			"minecraft:iron_ingot", "minecraft:copper_ingot",
			"minecraft:diamond", "minecraft:iron_ingot",
			"minecraft:diamond_block", "minecraft:diamond",
	};

	public DissolverScreen(DissolverMenu menu, Inventory playerInv, Component title) {
		super(menu, playerInv, title, 200, 150);
	}

	private static int btnX(int i) {
		return (i % 2 == 0) ? BTN_X1 : BTN_X2;
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g) {
		super.extractBackground(g);
		Ui.panel(g, leftPos, topPos, imageWidth, imageHeight);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor g) {
		// 26.4 的 extractContents 已对 extractLabels 做 pose.translate(leftPos, topPos)，
		// 这里坐标原点即面板左上角；鼠标坐标仍是屏幕绝对坐标，比较前先减回面板原点。
		int mx = g.mouseX() - leftPos;
		int my = g.mouseY() - topPos;
		Ui.centered(g, font, title.getString(), imageWidth / 2, 7, Ui.INK);
		String balance = "余额 " + Economy.formatZhu(Economy.balanceZhu(minecraft.player));
		Ui.centered(g, font, balance, imageWidth / 2, 24, Ui.INK_MUTED);

		for (int i = 0; i < 6; i++) {
			int x = btnX(i);
			int y = BTN_Y[i / 2];
			boolean hover = Ui.inside(mx, my, x, y, BTN_W, BTN_H);
			Ui.button(g, font, x, y, BTN_W, BTN_H, LABELS[i], hover, true);
		}
		Ui.centered(g, font, "只做货币互换 · 平价无损耗（不走 9/8 差价）", imageWidth / 2, 116, Ui.INK_MUTED);
		Ui.centered(g, font, "1 钻 = 8 铁 = 64 铜，1 铜 = 8 锱 = 64 铢", imageWidth / 2, 130, Ui.INK_MUTED);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.isLeftMouse()) {
			double x = event.x();
			double y = event.y();
			for (int i = 0; i < 6; i++) {
				int bx = leftPos + btnX(i);
				int by = topPos + BTN_Y[i / 2];
				if (Ui.inside(x, y, bx, by, BTN_W, BTN_H)) {
					ClientPacketDistributor.sendToServer(new ExchangePayload(FROM[i], TO[i]));
					return true;
				}
			}
		}
		return super.mouseClicked(event, doubleClick);
	}
}
