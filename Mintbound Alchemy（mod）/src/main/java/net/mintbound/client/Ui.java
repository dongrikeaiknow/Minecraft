package net.mintbound.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** 界面公共绘制：米色面板 + 木质边框 + 绿芽点缀（参照用户提供的材质包风格自制）。 */
final class Ui {
	static final int WOOD_DARK = 0xFF5B3E28;
	static final int WOOD = 0xFF8A643C;
	static final int WOOD_LIGHT = 0xFFB58B5A;
	static final int PANEL = 0xFFEDE4CF;
	static final int PANEL_HI = 0xFFF8F1E0;
	static final int PANEL_LO = 0xFFDDD0B4;
	static final int INK = 0xFF3E2F1E;
	static final int INK_MUTED = 0xFF7A6A52;
	static final int GOOD = 0xFF4E7A2E;
	static final int BAD = 0xFF9B3B2E;

	private Ui() {
	}

	/** 整块窗口：木框 + 米色内板 + 角落小绿芽。 */
	static void panel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
		g.fill(x, y, x + w, y + h, WOOD_DARK);
		g.fill(x + 1, y + 1, x + w - 1, y + h - 1, WOOD);
		g.fill(x + 2, y + 2, x + w - 2, y + h - 2, WOOD_LIGHT);
		g.fill(x + 3, y + 3, x + w - 3, y + h - 3, WOOD);
		g.fill(x + 4, y + 4, x + w - 4, y + h - 4, PANEL);
		g.fill(x + 4, y + 4, x + w - 4, y + 5, PANEL_HI);
		g.fill(x + 4, y + h - 5, x + w - 4, y + h - 4, PANEL_LO);
		sprout(g, x + 2, y + 2);
		sprout(g, x + w - 5, y + h - 5);
	}

	/** 小绿芽点缀（6×6 像素）。 */
	private static void sprout(GuiGraphicsExtractor g, int x, int y) {
		g.fill(x + 2, y + 2, x + 5, y + 5, 0xFF6FA84F);
		g.fill(x + 4, y + 1, x + 6, y + 3, 0xFF9CCF6A);
		g.fill(x + 1, y + 4, x + 3, y + 6, 0xFF9CCF6A);
	}

	/** 物品格背景（x,y 为 16×16 物品图标左上角）。 */
	static void slot(GuiGraphicsExtractor g, int x, int y) {
		g.fill(x - 1, y - 1, x + 17, y + 17, 0xFF9C855E);
		g.fill(x, y, x + 16, y + 16, 0xFFE1D6BD);
		g.fill(x, y, x + 16, y + 1, 0xFFC6B694);
		g.fill(x, y, x + 1, y + 16, 0xFFC6B694);
		g.fill(x + 1, y + 15, x + 16, y + 16, 0xFFF7F0DF);
		g.fill(x + 15, y + 1, x + 16, y + 16, 0xFFF7F0DF);
	}

	/** 普通按钮；hovered/enabled 控制配色。 */
	static void button(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, String label,
			boolean hovered, boolean enabled) {
		int face = !enabled ? 0xFFD8CFBC : (hovered ? 0xFFF7E7BF : 0xFFEADBB8);
		g.fill(x, y, x + w, y + h, WOOD_DARK);
		g.fill(x + 1, y + 1, x + w - 1, y + h - 1, face);
		g.fill(x + 1, y + 1, x + w - 1, y + 2, 0xFFFFF6E0);
		g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, 0xFFC9B68E);
		int color = enabled ? INK : 0xFF9A8E7A;
		g.text(font, label, x + (w - font.width(label)) / 2, y + (h - 8) / 2, color, false);
	}

	static void centered(GuiGraphicsExtractor g, Font font, String text, int cx, int y, int color) {
		g.text(font, text, cx - font.width(text) / 2, y, color, false);
	}

	static boolean inside(double mx, double my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	/** 小三角（翻页箭头）。dir=-1 左，+1 右。 */
	static void arrow(GuiGraphicsExtractor g, int x, int y, int dir, int color) {
		for (int i = 0; i < 5; i++) {
			if (dir < 0) {
				g.fill(x + 4 - i, y + i, x + 5 - i, y + 9 - i, color);
			} else {
				g.fill(x + i, y + i, x + i + 1, y + 9 - i, color);
			}
		}
	}
}
