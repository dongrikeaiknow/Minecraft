package net.twinrail.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.twinrail.network.LineRenamePayload;
import net.twinrail.network.MapActionPayload;
import net.twinrail.network.MapStatePayload;
import net.twinrail.plan.Point;

/**
 * Line overview map: read-mostly companion of the planning map. It shows every line in the dimension with the
 * satellite background, lets the player pick a line on the map or in the side list, and edit its formal
 * number / name. Planning tools and building stay on the planning map (button opens it).
 */
public final class RailOverviewScreen extends Screen {
	public static RailOverviewScreen current;

	/** Top of the map and side panel: below two compact button rows. */
	private static final int TOP = 54;
	private static final int MIN_ZOOM = 1;
	private static final double MAX_ZOOM = 28;
	private static final int[] LINE_COLORS = { 0xFFF97316, 0xFFC026D3, 0xFFEC4899, 0xFF94A3B8, 0xFFA16207,
			0xFF6366F1 };

	private MapStatePayload state;
	private final Map<Long, Integer> terrain = new HashMap<>();
	private final Set<Long> built = new HashSet<>();
	private final Set<Long> forbidden = new HashSet<>();
	private final Set<Long> soft = new HashSet<>();
	/** Every line in this dimension: global index, name and corner polyline. */
	private final List<Integer> lineIdx = new ArrayList<>();
	private final List<List<Point>> lineCorners = new ArrayList<>();
	private double camX;
	private double camZ;
	private double zoom = 8;
	private boolean framed;
	private int shownLine = -1;
	private String message = "";
	private boolean messageOk = true;
	private double lastMouseX;
	private double lastMouseY;
	private boolean dragging;
	private boolean panning;
	private boolean pressSelect;
	private final List<Button> listButtons = new ArrayList<>();
	private final List<Integer> listButtonLines = new ArrayList<>();
	private boolean renameOpen;
	private EditBox renameBox;
	private Button renameConfirm;
	private Button renameCancel;
	private static final int TOOL_NONE = 0;
	private static final int TOOL_SPLIT = 1;
	private static final int TOOL_CONNECT = 2;
	/** Active map tool: 0 none, 1 split (断线), 2 connect (接线). */
	private int toolMode;
	private Button splitButton;
	private Button connectButton;

	public RailOverviewScreen() {
		super(Component.literal("TwinRail 线路总览图"));
	}

	@Override
	protected void init() {
		current = this;
		clearWidgets();
		listButtons.clear();
		listButtonLines.clear();
		renameOpen = false;
		renameBox = null;
		renameConfirm = null;
		renameCancel = null;
		toolMode = TOOL_NONE;
		splitButton = null;
		connectButton = null;
		layoutButtons();
		rebuildLineButtons();
		if (state != null && !framed) {
			frameAll();
		}
	}

	@Override
	public void removed() {
		if (current == this) {
			current = null;
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private int vx0() {
		return 190;
	}

	private int vy0() {
		return TOP;
	}

	private int vx1() {
		return width - 6;
	}

	/** Bottom edge of the map/side panel; the two info text lines sit below it. */
	private int vy1() {
		return height - 36;
	}

	private void layoutButtons() {
		String[] row1 = { "◀ 上一条线", "下一条线 ▶", "改名/编号", "断线", "接线" };
		int[] act1 = { 0, 1, 2, 6, 8 };
		String[] row2 = { "撤销标记", "禁行显示", "打开规划图", "回到我", "刷新" };
		int[] act2 = { 7, 9, 3, 4, 5 };
		int gap = 4;
		int bw = Math.min(118, Math.max(1, (width - 16 - gap * (row1.length - 1)) / row1.length));
		for (int row = 0; row < 2; row++) {
			String[] labels = row == 0 ? row1 : row2;
			int[] ids = row == 0 ? act1 : act2;
			int total = bw * labels.length + gap * (labels.length - 1);
			int x0 = Math.max(4, (width - total) / 2);
			int y = 6 + row * 22;
			for (int i = 0; i < labels.length; i++) {
				final int id = ids[i];
				Button b = Button.builder(Component.literal(labels[i]), button -> onButton(id))
						.bounds(x0 + i * (bw + gap), y, bw, 20).build();
				addRenderableWidget(b);
				if (id == 6) {
					splitButton = b;
				} else if (id == 8) {
					connectButton = b;
				}
			}
		}
	}

	private void onButton(int id) {
		switch (id) {
			case 0 -> send(MapActionPayload.PREV_LINE);
			case 1 -> send(MapActionPayload.NEXT_LINE);
			case 2 -> openRename();
			case 3 -> ClientHooks.openMap();
			case 4 -> centerOnPlayer();
			case 5 -> send(MapActionPayload.REFRESH);
			case 6 -> setTool(toolMode == TOOL_SPLIT ? TOOL_NONE : TOOL_SPLIT);
			case 7 -> send(MapActionPayload.UNDO_MARKS);
			case 8 -> setTool(toolMode == TOOL_CONNECT ? TOOL_NONE : TOOL_CONNECT);
			case 9 -> {
				ClientWorldOverlay.toggleForbiddenDisplay();
				this.message = "禁行/软避让显示：" + (ClientWorldOverlay.showForbidden() ? "开" : "关") + "（H 键也可切换）";
				this.messageOk = true;
			}
			default -> {
			}
		}
	}

	private void setTool(int mode) {
		toolMode = mode;
		if (splitButton != null) {
			splitButton.setMessage(Component.literal((mode == TOOL_SPLIT ? "▶ " : "") + "断线"));
		}
		if (connectButton != null) {
			connectButton.setMessage(Component.literal((mode == TOOL_CONNECT ? "▶ " : "") + "接线"));
		}
		this.message = mode == TOOL_SPLIT ? "断线：点地图上要断开的位置（Esc 或再点“断线”退出）"
				: mode == TOOL_CONNECT ? "接线：点两条线端点相接的位置，把两条线接成一条（Esc 或再点“接线”退出）"
						: "已退出工具模式";
		this.messageOk = true;
	}

	private void send(int action) {
		ClientPacketDistributor.sendToServer(new MapActionPayload(action, 0, 0));
	}

	private void rebuildLineButtons() {
		for (Button b : listButtons) {
			removeWidget(b);
		}
		listButtons.clear();
		listButtonLines.clear();
		if (state == null) {
			return;
		}
		String[] names = state.lineNames();
		int x = 8;
		int y = TOP + 24;
		int w = 174;
		int maxRows = Math.max(1, (vy1() - TOP - 26) / 20);
		for (int i = 0; i < names.length && i < maxRows; i++) {
			final int idx = i;
			String nm = names[i].length() > 15 ? names[i].substring(0, 14) + "…" : names[i];
			Button b = Button.builder(Component.literal((i == state.lineIndex() ? "▶ " : "") + nm),
					button -> sendLine(MapActionPayload.SELECT_LINE, idx, 0)).bounds(x, y, w, 18).build();
			addRenderableWidget(b);
			listButtons.add(b);
			listButtonLines.add(i);
			y += 20;
		}
	}

	private void sendLine(int action, int a, int b) {
		ClientPacketDistributor.sendToServer(new MapActionPayload(action, a, b));
	}

	private void openRename() {
		closeRename(false);
		renameOpen = true;
		if (toolMode != TOOL_NONE) {
			setTool(TOOL_NONE);
			this.message = "";
		}
		int boxW = 220;
		int btnW = 52;
		int total = boxW + 4 + btnW + 4 + btnW;
		int x = (width - total) / 2;
		int y = TOP + 6;
		renameBox = new EditBox(font, x, y, boxW, 18, Component.literal("正式编号"));
		renameBox.setMaxLength(48);
		renameBox.setValue(state == null ? "" : state.formal());
		addRenderableWidget(renameBox);
		renameConfirm = Button.builder(Component.literal("确认"), b -> closeRename(true))
				.bounds(x + boxW + 4, y, btnW, 18).build();
		addRenderableWidget(renameConfirm);
		renameCancel = Button.builder(Component.literal("取消"), b -> closeRename(false))
				.bounds(x + boxW + 8 + btnW, y, btnW, 18).build();
		addRenderableWidget(renameCancel);
		setFocused(renameBox);
		renameBox.setFocused(true);
	}

	private void closeRename(boolean save) {
		renameOpen = false;
		if (save && renameBox != null) {
			ClientPacketDistributor.sendToServer(new LineRenamePayload(renameBox.getValue().trim()));
		}
		for (GuiEventListener w : new GuiEventListener[] { renameBox, renameConfirm, renameCancel }) {
			if (w != null) {
				removeWidget(w);
			}
		}
		renameBox = null;
		renameConfirm = null;
		renameCancel = null;
		setFocused(null);
	}

	public void applyState(MapStatePayload payload) {
		boolean lineChanged = shownLine >= 0 && shownLine != payload.lineIndex();
		shownLine = payload.lineIndex();
		this.state = payload;
		if (payload.message() != null && !payload.message().isEmpty()) {
			this.message = payload.message();
			this.messageOk = payload.messageOk();
		}
		terrain.clear();
		int[] palette = payload.terrainPalette();
		for (int i = 0; i < payload.terrainCx().length; i++) {
			int idx = payload.terrainIdx()[i];
			if (idx >= 0 && idx < palette.length) {
				terrain.put(posKey(payload.terrainCx()[i], payload.terrainCz()[i]),
						(palette[idx] & 0x00FFFFFF) | 0xD8000000);
			}
		}
		built.clear();
		for (int i = 0; i < payload.builtCx().length; i++) {
			built.add(cellKey(payload.builtCx()[i], payload.builtCz()[i]));
		}
		forbidden.clear();
		for (int i = 0; i < payload.forbidCx().length; i++) {
			forbidden.add(cellKey(payload.forbidCx()[i], payload.forbidCz()[i]));
		}
		soft.clear();
		for (int i = 0; i < payload.softCx().length; i++) {
			soft.add(cellKey(payload.softCx()[i], payload.softCz()[i]));
		}
		lineIdx.clear();
		lineCorners.clear();
		List<Point> active = new ArrayList<>();
		for (int i = 0; i < payload.cornerX().length; i++) {
			active.add(new Point(payload.cornerX()[i], payload.cornerZ()[i]));
		}
		lineIdx.add(payload.lineIndex());
		lineCorners.add(active);
		int pos = 0;
		for (int k = 0; k < payload.otherIdx().length; k++) {
			int count = payload.otherCornerCounts()[k];
			List<Point> cs = new ArrayList<>(count);
			for (int j = 0; j < count; j++) {
				cs.add(new Point(payload.otherCornerX()[pos], payload.otherCornerZ()[pos]));
				pos++;
			}
			lineIdx.add(payload.otherIdx()[k]);
			lineCorners.add(cs);
		}
		rebuildLineButtons();
		if (!framed || lineChanged) {
			framed = true;
			frameAll();
		}
	}

	private void centerOnPlayer() {
		if (state == null) {
			return;
		}
		camX = state.playerCx() + 0.5;
		camZ = state.playerCz() + 0.5;
		framed = true;
	}

	private void frameAll() {
		int minCx = Integer.MAX_VALUE;
		int maxCx = Integer.MIN_VALUE;
		int minCz = Integer.MAX_VALUE;
		int maxCz = Integer.MIN_VALUE;
		for (List<Point> corners : lineCorners) {
			for (Point p : corners) {
				int cx = Math.floorDiv(p.x, 16);
				int cz = Math.floorDiv(p.z, 16);
				minCx = Math.min(minCx, cx);
				maxCx = Math.max(maxCx, cx);
				minCz = Math.min(minCz, cz);
				maxCz = Math.max(maxCz, cz);
			}
		}
		if (minCx > maxCx) {
			centerOnPlayer();
			return;
		}
		double w = maxCx - minCx + 1;
		double h = maxCz - minCz + 1;
		double vw = Math.max(1, vx1() - vx0() - 24);
		double vh = Math.max(1, vy1() - vy0() - 24);
		zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, Math.min(vw / w, vh / h)));
		camX = (minCx + maxCx + 1) / 2.0;
		camZ = (minCz + maxCz + 1) / 2.0;
	}

	private static long cellKey(int cx, int cz) {
		return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
	}

	private static long posKey(int x, int z) {
		return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
	}

	private double originX() {
		return (vx0() + vx1()) / 2.0 - camX * zoom;
	}

	private double originY() {
		return (vy0() + vy1()) / 2.0 - camZ * zoom;
	}

	private boolean inViewport(double mx, double my) {
		return mx >= vx0() && mx < vx1() && my >= vy0() && my < vy1();
	}

	private int cellAtX(double mx) {
		return (int) Math.floor((mx - originX()) / zoom);
	}

	private int cellAtZ(double my) {
		return (int) Math.floor((my - originY()) / zoom);
	}

	private void fillCell(GuiGraphicsExtractor g, int cx, int cz, int color) {
		int x0 = (int) Math.floor(originX() + cx * zoom);
		int y0 = (int) Math.floor(originY() + cz * zoom);
		int x1 = (int) Math.ceil(originX() + (cx + 1) * zoom);
		int y1 = (int) Math.ceil(originY() + (cz + 1) * zoom);
		if (x1 > x0 && y1 > y0) {
			g.fill(x0, y0, x1, y1, color);
		}
	}

	private void frame(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int color) {
		g.fill(x0, y0, x1, y0 + 1, color);
		g.fill(x0, y1 - 1, x1, y1, color);
		g.fill(x0, y0, x0 + 1, y1, color);
		g.fill(x1 - 1, y0, x1, y1, color);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g) {
		g.fill(0, 0, width, height, 0xE812161C);
		drawMap(g);
		drawTexts(g);
		super.extractRenderState(g);
	}

	private void drawMap(GuiGraphicsExtractor g) {
		int l = vx0();
		int t = vy0();
		int r = vx1();
		int b = vy1();
		g.fill(l, t, r, b, 0xFF1C232C);
		double ox = originX();
		double oy = originY();
		int cx0 = (int) Math.floor((l - ox) / zoom);
		int cx1 = (int) Math.floor((r - ox) / zoom);
		int cz0 = (int) Math.floor((t - oy) / zoom);
		int cz1 = (int) Math.floor((b - oy) / zoom);
		for (Map.Entry<Long, Integer> entry : terrain.entrySet()) {
			long k = entry.getKey();
			int bcx = (int) (k >> 32);
			int bcz = (int) k;
			if (bcx >= cx0 && bcx <= cx1 && bcz >= cz0 && bcz <= cz1) {
				fillCell(g, bcx, bcz, entry.getValue());
			}
		}
		int step = zoom >= 9 ? 1 : (zoom >= 5 ? 4 : (zoom >= 2 ? 8 : 16));
		int gridColor = 0x20FFFFFF;
		for (int cx = Math.floorDiv(cx0, step) * step; cx <= cx1; cx += step) {
			int px = (int) Math.floor(ox + cx * zoom);
			if (px > l && px < r) {
				g.fill(px, t, px + 1, b, gridColor);
			}
		}
		for (int cz = Math.floorDiv(cz0, step) * step; cz <= cz1; cz += step) {
			int py = (int) Math.floor(oy + cz * zoom);
			if (py > t && py < b) {
				g.fill(l, py, r, py + 1, gridColor);
			}
		}
		// Global forbidden (red) and soft-avoid (yellow) cells, shared by every line, under the routes.
		for (long key : forbidden) {
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (cx >= cx0 && cx <= cx1 && cz >= cz0 && cz <= cz1) {
				fillCell(g, cx, cz, 0x59FF3B3B);
			}
		}
		for (long key : soft) {
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (cx >= cx0 && cx <= cx1 && cz >= cz0 && cz <= cz1) {
				fillCell(g, cx, cz, 0x4DFFC83D);
			}
		}
		// Other lines first (thin, own colors), the active line last and thicker.
		if (state != null) {
			for (int i = 0; i < lineCorners.size(); i++) {
				if (lineIdx.get(i) == state.lineIndex()) {
					continue;
				}
				int color = LINE_COLORS[Math.floorMod(lineIdx.get(i), LINE_COLORS.length)];
				drawRoute(g, lineCorners.get(i), color, 0xFF22C55E, 2);
			}
			drawRoute(g, lineCorners.get(0), 0xFF3B82F6, 0xFF22C55E, 4);
		}
		// Player cell marker: yellow frame.
		if (state != null) {
			int px0 = (int) Math.floor(ox + state.playerCx() * zoom);
			int py0 = (int) Math.floor(oy + state.playerCz() * zoom);
			int px1 = (int) Math.ceil(ox + (state.playerCx() + 1) * zoom);
			int py1 = (int) Math.ceil(oy + (state.playerCz() + 1) * zoom);
			frame(g, px0, py0, px1, py1, 0xFFFFE066);
		}
		// Line name labels near the first visible stretch of each line.
		if (state != null) {
			String[] names = state.lineNames();
			int labelY = t + 6;
			for (int i = 0; i < lineCorners.size(); i++) {
				int idx = lineIdx.get(i);
				String name = idx >= 0 && idx < names.length ? names[idx] : "";
				if (name.isEmpty()) {
					continue;
				}
				int color = idx == state.lineIndex() ? 0xFF3B82F6 : LINE_COLORS[Math.floorMod(idx, LINE_COLORS.length)];
				Point anchor = visibleAnchor(lineCorners.get(i), l, t, r, b);
				int px = anchor == null ? l + 8
						: (int) Math.round(ox + (anchor.x + 0.5) * (zoom / 16.0));
				int py = anchor == null ? labelY
						: (int) Math.round(oy + (anchor.z + 0.5) * (zoom / 16.0));
				int chipW = font.width(name) + 10;
				int x = Math.max(l + 2, Math.min(r - chipW - 2, px - chipW / 2));
				int y = Math.max(t + 2, Math.min(b - 13, py - 6));
				g.fill(x, y, x + chipW, y + 11, 0xE6121A24);
				g.fill(x, y, x + 3, y + 11, color);
				frame(g, x, y, x + chipW, y + 11, color);
				g.text(font, name, x + 6, y + 1, 0xFFF1F5F9);
				labelY += 13;
			}
		}
		frame(g, l, t, r, b, 0xFF5A6B7C);
	}

	/** First corner block of the line that falls inside the viewport, or null. */
	private Point visibleAnchor(List<Point> corners, int l, int t, int r, int b) {
		double scale = zoom / 16.0;
		for (Point p : corners) {
			int px = (int) Math.round(originX() + (p.x + 0.5) * scale);
			int py = (int) Math.round(originY() + (p.z + 0.5) * scale);
			if (px >= l && px <= r && py >= t && py <= b) {
				return p;
			}
		}
		return null;
	}

	/** Draws one line as an orthogonal polyline from its corners (block coordinates); built cells are green. */
	private void drawRoute(GuiGraphicsExtractor g, List<Point> corners, int color, int builtColor, int thickness) {
		if (corners == null || corners.size() < 2) {
			return;
		}
		List<Point> cs = new ArrayList<>();
		for (Point p : corners) {
			if (cs.isEmpty() || !cs.get(cs.size() - 1).equals(p)) {
				cs.add(p);
			}
		}
		int l = vx0();
		int t = vy0();
		int r = vx1();
		int b = vy1();
		double scale = zoom / 16.0;
		for (int i = 0; i + 1 < cs.size(); i++) {
			Point a = cs.get(i);
			Point c = cs.get(i + 1);
			int sx = Integer.signum(c.x - a.x);
			int sz = Integer.signum(c.z - a.z);
			int len = Math.abs(c.x - a.x) + Math.abs(c.z - a.z);
			if (len <= 0 || (sx != 0 && sz != 0)) {
				continue;
			}
			if (i > 0) {
				Point prev = cs.get(i - 1);
				if (Integer.signum(a.x - prev.x) == -sx && Integer.signum(a.z - prev.z) == -sz) {
					continue;
				}
			}
			int runStart = 0;
			boolean runBuilt = builtCell(a.x, a.z);
			for (int k = 1; k <= len; k++) {
				boolean cur = k < len && builtCell(a.x + sx * k, a.z + sz * k);
				if (k == len || cur != runBuilt) {
					int c2 = runBuilt ? builtColor : color;
					drawRun(g, a, sx, sz, runStart, k, scale, c2, thickness, l, t, r, b);
					runStart = k;
					runBuilt = cur;
				}
			}
		}
	}

	private boolean builtCell(int x, int z) {
		return built.contains(cellKey(x >> 4, z >> 4));
	}

	private void drawRun(GuiGraphicsExtractor g, Point a, int sx, int sz, int t0, int t1, double scale, int color,
			int thickness, int l, int t, int r, int b) {
		double x0 = originX() + (a.x + 0.5 + sx * t0) * scale;
		double z0 = originY() + (a.z + 0.5 + sz * t0) * scale;
		double x1 = originX() + (a.x + 0.5 + sx * t1) * scale;
		double z1 = originY() + (a.z + 0.5 + sz * t1) * scale;
		int half = thickness / 2;
		if (sz == 0) {
			int px0 = Math.max((int) Math.round(Math.min(x0, x1)), l);
			int px1 = Math.min((int) Math.round(Math.max(x0, x1)) + 1, r);
			int py = (int) Math.round(z0) - half;
			int ya = Math.max(py, t);
			int yb = Math.min(py + thickness, b);
			if (px1 > px0 && yb > ya) {
				g.fill(px0, ya, px1, yb, color);
			}
		} else {
			int py0 = Math.max((int) Math.round(Math.min(z0, z1)), t);
			int py1 = Math.min((int) Math.round(Math.max(z0, z1)) + 1, b);
			int px = (int) Math.round(x0) - half;
			int xa = Math.max(px, l);
			int xb = Math.min(px + thickness, r);
			if (py1 > py0 && xb > xa) {
				g.fill(xa, py0, xb, py1, color);
			}
		}
	}

	private void drawTexts(GuiGraphicsExtractor g) {
		// Side panel background.
		g.fill(6, TOP, 184, vy1(), 0xE6101820);
		frame(g, 6, TOP, 184, vy1(), 0xFF4A5A6A);
		g.text(font, "线路总览（点线路切换/改名）", 12, TOP + 6, 0xFFFFE066);
		if (state == null) {
			g.text(font, "正在读取线路数据…", 12, TOP + 28, 0xFFB8C4D0);
			return;
		}
		// Bottom info strip under the map, so long text never covers the map or gets clipped.
		g.fill(vx0(), vy1(), vx1(), height - 4, 0xE6101820);
		frame(g, vx0(), vy1(), vx1(), height - 4, 0xFF4A5A6A);
		String head = "当前：" + state.name() + "  [" + state.status() + "]  共 " + state.lineCount() + " 条线";
		if (toolMode == TOOL_SPLIT) {
			head += "  工具：断线";
		} else if (toolMode == TOOL_CONNECT) {
			head += "  工具：接线";
		} else if (renameOpen) {
			head += "  输入正式名（例：1 号线；留空=只显示自动编号）：回车确认，Esc 取消";
		}
		g.text(font, fitText(head, vx1() - vx0() - 10), vx0() + 5, vy1() + 5, 0xFFE6EDF3);
		String second = !message.isEmpty() ? message : (!state.summary().isEmpty() ? state.summary()
				: "滚轮缩放 · 左键拖动平移 · 点线路切换并改名；断线/接线用顶部按钮再点地图；规划与施工请点“打开规划图”");
		g.text(font, fitText(second, vx1() - vx0() - 10), vx0() + 5, vy1() + 17,
				!message.isEmpty() ? (messageOk ? 0xFF8BE28B : 0xFFFF8B8B) : 0xFF8A9BAC);
	}

	/** Truncates a text with an ellipsis so it fits the given pixel width. */
	private String fitText(String text, int maxWidth) {
		if (text == null || font.width(text) <= maxWidth) {
			return text == null ? "" : text;
		}
		String s = text;
		while (s.length() > 1 && font.width(s + "…") > maxWidth) {
			s = s.substring(0, s.length() - 1);
		}
		return s + "…";
	}

	// ---- Input ----

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		if (renameOpen) {
			return true;
		}
		double mx = event.x();
		double my = event.y();
		if (!inViewport(mx, my)) {
			return false;
		}
		if (event.isLeftMouse() || event.isMiddleMouse()) {
			dragging = true;
			panning = false;
			pressSelect = event.isLeftMouse();
			lastMouseX = mx;
			lastMouseY = my;
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		if (super.mouseDragged(event, dragX, dragY)) {
			return true;
		}
		if (!dragging) {
			return false;
		}
		double mx = event.x();
		double my = event.y();
		if (!panning && (Math.abs(mx - lastMouseX) > 3 || Math.abs(my - lastMouseY) > 3)) {
			panning = true;
		}
		if (panning) {
			camX -= (mx - lastMouseX) / zoom;
			camZ -= (my - lastMouseY) / zoom;
			lastMouseX = mx;
			lastMouseY = my;
		}
		return true;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (dragging && pressSelect && !panning) {
			if (toolMode != TOOL_NONE) {
				int cx = cellAtX(event.x());
				int cz = cellAtZ(event.y());
				boolean connect = toolMode == TOOL_CONNECT;
				sendLine(connect ? MapActionPayload.CONNECT_LINE : MapActionPayload.SPLIT_LINE, cx, cz);
				setTool(TOOL_NONE);
				this.message = connect ? "已发送接线请求，请查看下方提示" : "已发送断线请求，请查看下方提示";
			} else {
				int hit = hitTestLine(event.x(), event.y());
				if (hit >= 0 && state != null && hit != state.lineIndex()) {
					sendLine(MapActionPayload.SELECT_LINE, hit, 0);
				}
			}
		}
		dragging = false;
		panning = false;
		pressSelect = false;
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
			return true;
		}
		if (!inViewport(mouseX, mouseY) || scrollY == 0) {
			return false;
		}
		double wx = camX + (mouseX - (vx0() + vx1()) / 2.0) / zoom;
		double wz = camZ + (mouseY - (vy0() + vy1()) / 2.0) / zoom;
		double factor = scrollY > 0 ? 1.2 : 1 / 1.2;
		zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom * factor));
		camX = wx - (mouseX - (vx0() + vx1()) / 2.0) / zoom;
		camZ = wz - (mouseY - (vy0() + vy1()) / 2.0) / zoom;
		return true;
	}

	private int hitTestLine(double mx, double my) {
		if (state == null) {
			return -1;
		}
		double best = 7;
		int hit = -1;
		for (int i = 0; i < lineCorners.size(); i++) {
			double d = distanceToRoute(lineCorners.get(i), mx, my);
			if (d < best) {
				best = d;
				hit = lineIdx.get(i);
			}
		}
		return hit;
	}

	private double distanceToRoute(List<Point> corners, double mx, double my) {
		if (corners.size() < 2) {
			return Double.MAX_VALUE;
		}
		double scale = zoom / 16.0;
		double best = Double.MAX_VALUE;
		for (int i = 0; i + 1 < corners.size(); i++) {
			Point p = corners.get(i);
			Point q = corners.get(i + 1);
			double x0 = originX() + (p.x + 0.5) * scale;
			double y0 = originY() + (p.z + 0.5) * scale;
			double x1 = originX() + (q.x + 0.5) * scale;
			double y1 = originY() + (q.z + 0.5) * scale;
			double d;
			if (y0 == y1) {
				double dx = mx >= Math.min(x0, x1) && mx <= Math.max(x0, x1) ? 0
						: Math.min(Math.abs(mx - x0), Math.abs(mx - x1));
				d = Math.hypot(dx, Math.abs(my - y0));
			} else {
				double dy = my >= Math.min(y0, y1) && my <= Math.max(y0, y1) ? 0
						: Math.min(Math.abs(my - y0), Math.abs(my - y1));
				d = Math.hypot(Math.abs(mx - x0), dy);
			}
			best = Math.min(best, d);
		}
		return best;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (renameOpen) {
			int key = event.key();
			if (key == 256) {
				closeRename(false);
				return true;
			}
			if (key == 257) {
				closeRename(true);
				return true;
			}
			super.keyPressed(event);
			return true;
		}
		if (super.keyPressed(event)) {
			return true;
		}
		int key = event.key();
		if (key == 256 && toolMode != TOOL_NONE) {
			setTool(TOOL_NONE);
			return true;
		}
		if (key == 82) {
			centerOnPlayer();
			return true;
		}
		if (key == 91) {
			send(MapActionPayload.PREV_LINE);
			return true;
		}
		if (key == 93) {
			send(MapActionPayload.NEXT_LINE);
			return true;
		}
		return false;
	}
}
