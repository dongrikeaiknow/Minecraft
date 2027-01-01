package net.twinrail.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
import net.twinrail.plan.Geometry;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.Point;

/**
 * Full-screen planning map: 16x16 grid, pan and zoom, click to set start/end/forbidden cells, and buttons for
 * plan, build, pause/resume, undo. The server keeps the state; this screen just renders the last snapshot.
 */
public final class RailMapScreen extends Screen {
	public static RailMapScreen current;

	private static final int MODE_PAN = 0;
	private static final int MODE_START = 1;
	private static final int MODE_END = 2;
	private static final int MODE_FORBID = 3;
	private static final int MODE_ERASE = 4;
	private static final String[] MODE_LABELS = { "平移", "起点", "终点", "禁行", "擦除" };
	private static final int MODE_Y = 6;
	private static final int ACTION_Y = 28;
	private static final int EXTRA_Y = 50;
	private static final int TOP = 76;
	/** Actual top of the map area; moves down when the second button row wraps. */
	private int mapTop = TOP;
	/** Bottom edge of the last extra button row; the rename input goes below it. */
	private int extraBottomY = EXTRA_Y + 20;
	private static final int BOTTOM_MARGIN = 34;
	private static final double MIN_ZOOM = 4;
	private static final double MAX_ZOOM = 28;

	private MapStatePayload state;
	private final Set<Long> forbidden = new HashSet<>();
	private final Set<Long> built = new HashSet<>();
	private final Set<Long> switchCells = new HashSet<>();
	private List<Point> forward = List.of();
	private List<Point> reverse = List.of();
	private double camX;
	private double camZ;
	private double zoom = 8;
	private boolean centered;
	private boolean framed;
	private int shownLine = -1;
	private int mode = MODE_START;
	private String message = "";
	private boolean messageOk = true;

	private boolean dragging;
	private boolean panning;
	private double lastMouseX;
	private double lastMouseY;
	private long lastPaintCell = Long.MIN_VALUE;
	private final Button[] modeButtons = new Button[MODE_LABELS.length];
	private boolean renameOpen;
	private boolean directoryOpen;
	private final List<Button> directoryButtons = new ArrayList<>();
	private int panelX;
	private int panelY;
	private int panelW;
	private int panelH;
	private EditBox renameBox;
	private Button renameConfirm;
	private Button renameCancel;

	public RailMapScreen() {
		super(Component.literal("TwinRail 规划图"));
	}

	@Override
	protected void init() {
		current = this;
		clearWidgets();
		renameOpen = false;
		renameBox = null;
		directoryOpen = false;
		directoryButtons.clear();
		renameConfirm = null;
		renameCancel = null;
		modeButtons[0] = addButton("平移", MODE_PAN);
		modeButtons[1] = addButton("起点", MODE_START);
		modeButtons[2] = addButton("终点", MODE_END);
		modeButtons[3] = addButton("禁行", MODE_FORBID);
		modeButtons[4] = addButton("擦除", MODE_ERASE);
		layoutModeButtons();
		layoutActionButtons();
		layoutExtraButtons();
		updateModeButtons();
		if (state != null && !centered) {
			recenterOnPlayer();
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

	private Button addButton(String label, int mode) {
		Button b = Button.builder(Component.literal(label), button -> setMode(mode))
				.bounds(0, MODE_Y, 50, 20).build();
		addRenderableWidget(b);
		return b;
	}

	private void setMode(int newMode) {
		mode = newMode;
		updateModeButtons();
	}

	private void updateModeButtons() {
		for (int i = 0; i < modeButtons.length; i++) {
			if (modeButtons[i] != null) {
				modeButtons[i].setMessage(Component.literal((mode == i ? "▶ " : "") + MODE_LABELS[i]));
			}
		}
	}

	private void layoutModeButtons() {
		int gap = 3;
		int count = modeButtons.length;
		int bw = Math.min(80, (width - 16 - gap * (count - 1)) / count);
		int total = bw * count + gap * (count - 1);
		int x = (width - total) / 2;
		for (Button b : modeButtons) {
			if (b != null) {
				b.setX(x);
				b.setWidth(bw);
				x += bw + gap;
			}
		}
	}

	private void layoutActionButtons() {
		String[] labels = { "重新规划", "开始施工", "暂停/继续", "撤销", "清空禁行", "清空起终点", "回到我", "刷新" };
		int[] actions = { MapActionPayload.PLAN, MapActionPayload.BUILD, -1, MapActionPayload.UNDO,
				MapActionPayload.CLEAR_FORBID, MapActionPayload.CLEAR_POS, -2, MapActionPayload.REFRESH };
		int gap = 3;
		int count = labels.length;
		int bw = Math.min(90, (width - 16 - gap * (count - 1)) / count);
		int total = bw * count + gap * (count - 1);
		int x = (width - total) / 2;
		for (int i = 0; i < count; i++) {
			final int action = actions[i];
			Button b = Button.builder(Component.literal(labels[i]), button -> onAction(action))
					.bounds(x, ACTION_Y, bw, 20).build();
			addRenderableWidget(b);
			x += bw + gap;
		}
	}

	/** Second action row: switch lines and mark a 3x3 / 5x5 square of forbidden cells around the player. */
	/** Lays out the second button row; wraps onto further rows when the window is too narrow. */
	private void layoutExtraButtons() {
		String[] labels = { "◀ 上一条线", "下一条线 ▶", "目录" };
		int[] actions = { MapActionPayload.PREV_LINE, MapActionPayload.NEXT_LINE, -4 };
		int[] widths = { 96, 96, 60 };
		int gap = 4;
		int maxX = width - 8;
		int rowStart = 0;
		int y = EXTRA_Y;
		int rows = 0;
		while (rowStart < labels.length) {
			int end = rowStart;
			int rowW = 0;
			while (end < labels.length) {
				int w = widths[end] + (end > rowStart ? gap : 0);
				if (end > rowStart && rowW + w > maxX) {
					break;
				}
				rowW += w;
				end++;
			}
			int x = (width - rowW) / 2;
			for (int k = rowStart; k < end; k++) {
				final int action = actions[k];
				Button b = Button.builder(Component.literal(labels[k]), button -> send(action, 0, 0))
						.bounds(x, y, widths[k], 20).build();
				addRenderableWidget(b);
				x += widths[k] + gap;
			}
			rowStart = end;
			y += 22;
			rows++;
		}
		extraBottomY = y - 22 + 20;
		mapTop = TOP + (rows - 1) * 22;
	}

	private void onAction(int action) {
		if (action == -2) {
			recenterOnPlayer();
			return;
		}
		if (action == -3) {
			openRename();
			return;
		}
		if (action == -4) {
			if (directoryOpen) {
				closeDirectory();
			} else {
				openDirectory();
			}
			return;
		}
		if (action == -1) {
			String status = state == null ? "" : state.status();
			if ("BUILDING".equals(status)) {
				send(MapActionPayload.PAUSE, 0, 0);
			} else if ("STOPPED".equals(status)) {
				send(MapActionPayload.RESUME, 0, 0);
			} else {
				this.message = "现在没有可暂停或继续的施工";
				this.messageOk = false;
			}
			return;
		}
		send(action, 0, 0);
	}

	private void send(int action, int cx, int cz) {
		ClientPacketDistributor.sendToServer(new MapActionPayload(action, cx, cz));
	}

	/** Opens the directory panel: rename and the rarer forbid helpers live here, common buttons stay outside. */
	private void openDirectory() {
		if (renameOpen) {
			closeRename(false);
		}
		closeDirectory();
		directoryOpen = true;
		String[] labels = { "✏ 改名当前线路", "以我为中心 3×3 禁行", "以我为中心 5×5 禁行", "关闭" };
		int w = 200;
		panelW = w + 24;
		panelX = (width - panelW) / 2;
		panelY = EXTRA_Y + 24;
		int y = panelY + 8;
		for (int i = 0; i < labels.length; i++) {
			final int idx = i;
			Button b = Button.builder(Component.literal(labels[i]), button -> onDirectoryAction(idx))
					.bounds((width - w) / 2, y, w, 20).build();
			directoryButtons.add(b);
			addRenderableWidget(b);
			y += 22;
		}
		panelH = y - panelY + 4;
	}

	private void onDirectoryAction(int idx) {
		switch (idx) {
			case 0 -> {
				closeDirectory();
				openRename();
			}
			case 1 -> send(MapActionPayload.FORBID_3X3, 0, 0);
			case 2 -> send(MapActionPayload.FORBID_5X5, 0, 0);
			default -> closeDirectory();
		}
	}

	private void closeDirectory() {
		directoryOpen = false;
		for (Button b : directoryButtons) {
			removeWidget(b);
		}
		directoryButtons.clear();
	}

	/** Opens the rename input row: an edit box plus confirm and cancel buttons. */
	private void openRename() {
		closeRename(false);
		closeDirectory();
		renameOpen = true;
		int boxW = 200;
		int btnW = 46;
		int total = boxW + 4 + btnW + 4 + btnW;
		int x = (width - total) / 2;
		int y = extraBottomY + 22;
		renameBox = new EditBox(font, x, y, boxW, 18, Component.literal("线路名字"));
		renameBox.setMaxLength(24);
		renameBox.setValue(state != null ? state.name() : "");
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
			String name = renameBox.getValue().trim();
			if (!name.isEmpty()) {
				ClientPacketDistributor.sendToServer(new LineRenamePayload(name));
			}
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

	private void recenterOnPlayer() {
		if (state == null) {
			return;
		}
		camX = state.playerCx() + 0.5;
		camZ = state.playerCz() + 0.5;
		centered = true;
	}

	public void applyState(MapStatePayload payload) {
		boolean lineChanged = shownLine >= 0 && shownLine != payload.lineIndex();
		shownLine = payload.lineIndex();
		this.state = payload;
		if (payload.message() != null && !payload.message().isEmpty()) {
			this.message = payload.message();
			this.messageOk = payload.messageOk();
		}
		forbidden.clear();
		for (int i = 0; i < payload.forbidCx().length; i++) {
			forbidden.add(cellKey(payload.forbidCx()[i], payload.forbidCz()[i]));
		}
		built.clear();
		for (int i = 0; i < payload.builtCx().length; i++) {
			built.add(cellKey(payload.builtCx()[i], payload.builtCz()[i]));
		}
		switchCells.clear();
		for (int i = 0; i < payload.switchBx().length; i++) {
			switchCells.add(cellKey(payload.switchBx()[i], payload.switchBz()[i]));
		}
		List<Point> corners = new ArrayList<>();
		for (int i = 0; i < payload.cornerX().length; i++) {
			corners.add(new Point(payload.cornerX()[i], payload.cornerZ()[i]));
		}
		if (corners.size() >= 2) {
			forward = Geometry.blocks(corners);
			List<Point> left = Geometry.offsetLeft(corners, LinePlan.TRACK_GAP);
			reverse = left.size() >= 2 ? Geometry.blocks(left) : List.of();
		} else {
			forward = List.of();
			reverse = List.of();
		}
		if (!framed || lineChanged) {
			framed = true;
			if (forward.isEmpty() && reverse.isEmpty()) {
				recenterOnPlayer();
			} else {
				frameRoute();
			}
		}
	}

	/** Fits the planned route of the active line into the viewport (used when the map is opened). */
	private void frameRoute() {
		int minCx = Integer.MAX_VALUE;
		int maxCx = Integer.MIN_VALUE;
		int minCz = Integer.MAX_VALUE;
		int maxCz = Integer.MIN_VALUE;
		for (List<Point> blocks : List.of(forward, reverse)) {
			for (Point p : blocks) {
				int cx = Math.floorDiv(p.x, 16);
				int cz = Math.floorDiv(p.z, 16);
				minCx = Math.min(minCx, cx);
				maxCx = Math.max(maxCx, cx);
				minCz = Math.min(minCz, cz);
				maxCz = Math.max(maxCz, cz);
			}
		}
		if (minCx > maxCx) {
			recenterOnPlayer();
			return;
		}
		double w = maxCx - minCx + 1;
		double h = maxCz - minCz + 1;
		double vw = Math.max(1, vx1() - vx0() - 24);
		double vh = Math.max(1, vy1() - vy0() - 24);
		zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, Math.min(vw / w, vh / h)));
		camX = (minCx + maxCx + 1) / 2.0;
		camZ = (minCz + maxCz + 1) / 2.0;
		centered = true;
	}

	private static long cellKey(int cx, int cz) {
		return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
	}

	private int vx0() {
		return 6;
	}

	private int vy0() {
		return mapTop;
	}

	private int vx1() {
		return width - 6;
	}

	private int vy1() {
		return height - BOTTOM_MARGIN;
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

	private void fillCell(GuiGraphicsExtractor g, int cx, int cz, int color, int inset) {
		int x0 = (int) Math.floor(originX() + cx * zoom) + inset;
		int y0 = (int) Math.floor(originY() + cz * zoom) + inset;
		int x1 = (int) Math.ceil(originX() + (cx + 1) * zoom) - inset;
		int y1 = (int) Math.ceil(originY() + (cz + 1) * zoom) - inset;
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
		g.fill(0, 0, width, height, 0xD012161C);
		drawMap(g);
		drawTexts(g);
		// Widgets (buttons) draw on top of the map.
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

		// Grid lines: every cell when zoomed in, coarser lines when zoomed far out.
		int step = zoom >= 9 ? 1 : (zoom >= 5 ? 4 : 8);
		int gridColor = 0x28FFFFFF;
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

		// Forbidden cells.
		for (long key : forbidden) {
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (cx >= cx0 && cx <= cx1 && cz >= cz0 && cz <= cz1) {
				fillCell(g, cx, cz, 0x99B03030, 0);
			}
		}

		// Built chunks: green background so constructed parts of the line stand out.
		for (long key : built) {
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (cx >= cx0 && cx <= cx1 && cz >= cz0 && cz <= cz1) {
				fillCell(g, cx, cz, 0x5534D399, 0);
			}
		}

		// Start and end cells.
		if (state != null) {
			if (state.hasStart()) {
				drawCellMarker(g, state.startCx(), state.startCz(), 0xFF2FBF5A, 0x552FBF5A);
			}
			if (state.hasEnd()) {
				drawCellMarker(g, state.endCx(), state.endCz(), 0xFFD64545, 0x55D64545);
			}
		}

		// Planned route, block by block; built blocks turn green, the rest stay blue (forward) and cyan (reverse).
		drawRoute(g, forward, 0xFF3B82F6, 0xFF93C5FD, 0xFF22C55E, 0xFF86EFAC);
		drawRoute(g, reverse, 0xFF22D3EE, 0xFF67E8F9, 0xFF4ADE80, 0xFFBBF7D0);

		// Switch-friendly straight flat runs: bright lime squares along the forward route.
		if (zoom >= 6 && !switchCells.isEmpty()) {
			double scale = zoom / 16.0;
			int size = Math.max(2, (int) Math.ceil(scale));
			for (long key : switchCells) {
				int bx = (int) (key >> 32);
				int bz = (int) key;
				int px = (int) Math.floor(ox + bx * scale);
				int py = (int) Math.floor(oy + bz * scale);
				if (px < l - 1 || px > r || py < t - 1 || py > b) {
					continue;
				}
				g.fill(px, py, px + size, py + size, 0xFFA3E635);
			}
		}

		// Direction arrows along the forward route (start -> end), one every 64 blocks.
		if (zoom >= 6 && forward.size() >= 2) {
			double scale = zoom / 16.0;
			for (int i = 32; i < forward.size() - 1; i += 64) {
				Point p = forward.get(i);
				Point q = forward.get(i + 1);
				int dx = Integer.compare(q.x, p.x);
				int dz = Integer.compare(q.z, p.z);
				if (dx == 0 && dz == 0) {
					continue;
				}
				int px = (int) Math.round(ox + p.x * scale);
				int py = (int) Math.round(oy + p.z * scale);
				if (px < l + 8 || px > r - 8 || py < t + 8 || py > b - 8) {
					continue;
				}
				drawArrow(g, px, py, dx, dz, 0xFFEAF2FA);
			}
		}

		// Player cell marker: yellow frame.
		if (state != null) {
			int px0 = (int) Math.floor(ox + state.playerCx() * zoom);
			int py0 = (int) Math.floor(oy + state.playerCz() * zoom);
			int px1 = (int) Math.ceil(ox + (state.playerCx() + 1) * zoom);
			int py1 = (int) Math.ceil(oy + (state.playerCz() + 1) * zoom);
			frame(g, px0, py0, px1, py1, 0xFFFFE066);
		}

		// Hover cell highlight.
		int mx = g.mouseX();
		int my = g.mouseY();
		if (inViewport(mx, my)) {
			int hx = cellAtX(mx);
			int hz = cellAtZ(my);
			fillCell(g, hx, hz, 0x30FFFFFF, 0);
			int x0 = (int) Math.floor(ox + hx * zoom);
			int y0 = (int) Math.floor(oy + hz * zoom);
			int x1 = (int) Math.ceil(ox + (hx + 1) * zoom);
			int y1 = (int) Math.ceil(oy + (hz + 1) * zoom);
			frame(g, x0, y0, x1, y1, 0xCCFFFFFF);
		}

		// Viewport frame.
		frame(g, l, t, r, b, 0xFF5A6B7C);
	}

	private void drawCellMarker(GuiGraphicsExtractor g, int cx, int cz, int border, int fill) {
		fillCell(g, cx, cz, fill, 0);
		int x0 = (int) Math.floor(originX() + cx * zoom);
		int y0 = (int) Math.floor(originY() + cz * zoom);
		int x1 = (int) Math.ceil(originX() + (cx + 1) * zoom);
		int y1 = (int) Math.ceil(originY() + (cz + 1) * zoom);
		frame(g, x0, y0, x1, y1, border);
		frame(g, x0 + 1, y0 + 1, x1 - 1, y1 - 1, border);
	}

	private void drawRoute(GuiGraphicsExtractor g, List<Point> blocks, int colorDark, int colorLight, int builtDark,
			int builtLight) {
		if (blocks.isEmpty()) {
			return;
		}
		int l = vx0();
		int t = vy0();
		int r = vx1();
		int b = vy1();
		double ox = originX();
		double oy = originY();
		double scale = zoom / 16.0;
		int size = Math.max(1, (int) Math.ceil(scale));
		for (int i = 0; i < blocks.size(); i++) {
			Point p = blocks.get(i);
			int px = (int) Math.floor(ox + p.x * scale);
			int py = (int) Math.floor(oy + p.z * scale);
			if (px < l - 1 || px > r || py < t - 1 || py > b) {
				continue;
			}
			boolean isBuilt = built.contains(cellKey(p.x >> 4, p.z >> 4));
			int color = i == 0 || i == blocks.size() - 1 ? (isBuilt ? builtLight : colorLight)
					: (isBuilt ? builtDark : colorDark);
			g.fill(px, py, px + size, py + size, color);
		}
	}

	/** Small axis-aligned arrow whose tip sits at (tipX, tipY) pointing along (dx, dz). */
	private void drawArrow(GuiGraphicsExtractor g, int tipX, int tipY, int dx, int dz, int color) {
		if (dx != 0) {
			int x0 = Math.min(tipX - dx * 7, tipX - dx);
			int x1 = Math.max(tipX - dx * 7, tipX - dx) + 1;
			g.fill(x0, tipY, x1, tipY + 1, color);
			for (int k = 0; k <= 2; k++) {
				g.fill(tipX - dx * k, tipY - k, tipX - dx * k + 1, tipY + k + 1, color);
			}
		} else {
			int y0 = Math.min(tipY - dz * 7, tipY - dz);
			int y1 = Math.max(tipY - dz * 7, tipY - dz) + 1;
			g.fill(tipX, y0, tipX + 1, y1, color);
			for (int k = 0; k <= 2; k++) {
				g.fill(tipX - k, tipY - dz * k, tipX + k + 1, tipY - dz * k + 1, color);
			}
		}
	}

	private void drawTexts(GuiGraphicsExtractor g) {
		int line1 = vy1() + 4;
		int line2 = vy1() + 16;
		if (directoryOpen) {
			g.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xE8101820);
			g.fill(panelX, panelY, panelX + panelW, panelY + 1, 0xFF4A5A6A);
			g.fill(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, 0xFF4A5A6A);
			g.fill(panelX, panelY, panelX + 1, panelY + panelH, 0xFF4A5A6A);
			g.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, 0xFF4A5A6A);
		}
		if (renameOpen) {
			g.text(font, "输入新名字：回车确认，Esc 取消", (width - 260) / 2, extraBottomY + 8, 0xFFFFE066);
		}
		if (state == null) {
			g.text(font, "正在读取线路数据…" + (renameOpen ? "（输入新名字：回车确认，Esc 取消）" : ""), 8, line1,
					0xFFB8C4D0);
			return;
		}
		int mx = g.mouseX();
		int my = g.mouseY();
		String hover = "";
		if (inViewport(mx, my)) {
			int hx = cellAtX(mx);
			int hz = cellAtZ(my);
			boolean bad = forbidden.contains(cellKey(hx, hz));
			boolean done = built.contains(cellKey(hx, hz));
			hover = " | 悬停 格(" + hx + ", " + hz + ") 区域 x=" + hx * 16 + ".." + (hx * 16 + 15) + " z=" + hz * 16
					+ ".." + (hz * 16 + 15) + (bad ? " [禁行]" : "") + (done ? " [已建]" : "");
		}
		String head = "线路 " + (state.lineIndex() + 1) + "/" + state.lineCount() + " " + state.name() + " ["
				+ state.status() + "] 禁行 " + forbidden.size() + " 格 已建 " + built.size() + " 格" + hover;
		g.text(font, head, 8, line1, 0xFFE6EDF3);

		String second;
		int color;
		if (!message.isEmpty()) {
			second = message;
			color = messageOk ? 0xFF8BE28B : 0xFFFF8B8B;
		} else if (!state.summary().isEmpty()) {
			second = state.summary();
			color = 0xFFB8C4D0;
		} else {
			second = "左键：按模式点格 / 拖刷；右键平移（禁行模式右键快擦）；滚轮缩放；[ ] 切线路；绿底=已建；亮绿=可接岔";
			color = 0xFF8A9BAC;
		}
		g.text(font, second, 8, line2, color);
	}

	// ---- Input ----

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		if (renameOpen || directoryOpen) {
			return true;
		}
		double mx = event.x();
		double my = event.y();
		if (!inViewport(mx, my)) {
			return false;
		}
		int cx = cellAtX(mx);
		int cz = cellAtZ(my);
		// 26.4 numbers mouse buttons 1=left, 2=middle, 3=right; use the named helpers instead of raw ids.
		if (event.isMiddleMouse()) {
			// Middle click always pans.
			beginPan(mx, my);
			return true;
		}
		if (event.isRightMouse()) {
			if (mode == MODE_FORBID) {
				send(MapActionPayload.ERASE, cx, cz);
			} else {
				beginPan(mx, my);
			}
			return true;
		}
		if (event.isLeftMouse()) {
			if (mode == MODE_PAN) {
				beginPan(mx, my);
				return true;
			}
			paintCell(cx, cz);
			dragging = true;
			panning = false;
			lastPaintCell = cellKey(cx, cz);
			lastMouseX = mx;
			lastMouseY = my;
			return true;
		}
		return false;
	}

	private void beginPan(double mx, double my) {
		dragging = true;
		panning = true;
		lastMouseX = mx;
		lastMouseY = my;
	}

	private void paintCell(int cx, int cz) {
		switch (mode) {
			case MODE_START -> send(MapActionPayload.SET_START, cx, cz);
			case MODE_END -> send(MapActionPayload.SET_END, cx, cz);
			case MODE_FORBID -> send(MapActionPayload.FORBID, cx, cz);
			case MODE_ERASE -> send(MapActionPayload.ERASE, cx, cz);
			default -> {
			}
		}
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
		if (panning) {
			camX -= (mx - lastMouseX) / zoom;
			camZ -= (my - lastMouseY) / zoom;
			lastMouseX = mx;
			lastMouseY = my;
			return true;
		}
		if ((mode == MODE_FORBID || mode == MODE_ERASE) && inViewport(mx, my)) {
			int cx = cellAtX(mx);
			int cz = cellAtZ(my);
			long key = cellKey(cx, cz);
			if (key != lastPaintCell) {
				lastPaintCell = key;
				send(mode == MODE_FORBID ? MapActionPayload.FORBID : MapActionPayload.ERASE, cx, cz);
			}
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		dragging = false;
		panning = false;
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

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (directoryOpen) {
			if (event.key() == 256) { // Esc closes the panel
				closeDirectory();
				return true;
			}
			return true; // swallow the rest while the panel is open
		}
		if (renameOpen) {
			int key = event.key();
			if (key == 256) { // Esc: cancel, do not close the whole screen
				closeRename(false);
				return true;
			}
			if (key == 257) { // Enter: confirm
				closeRename(true);
				return true;
			}
			if (super.keyPressed(event)) {
				return true;
			}
			return true;
		}
		if (super.keyPressed(event)) {
			return true;
		}
		int key = event.key();
		if (key == 82) { // R: recenter on the player
			recenterOnPlayer();
			return true;
		}
		if (key >= 49 && key <= 53) { // 1..5: switch mode
			setMode(key - 49);
			return true;
		}
		if (key == 91) { // [ : previous line
			send(MapActionPayload.PREV_LINE, 0, 0);
			return true;
		}
		if (key == 93) { // ] : next line
			send(MapActionPayload.NEXT_LINE, 0, 0);
			return true;
		}
		return false;
	}
}
