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
import net.twinrail.network.MapRectPayload;
import net.twinrail.network.MapStatePayload;
import net.twinrail.network.StylePayload;
import net.twinrail.plan.Geometry;
import net.twinrail.plan.LinePlan;
import net.twinrail.plan.Point;
import net.twinrail.service.RailActions;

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
	private static final int MODE_SWITCH = 4;
	private static final int MODE_WAYPOINT = 5;
	private static final int MODE_SOFT = 6;
	private static final int MODE_SPLIT = 7;
	private static final int MODE_RECT = 8;
	private static final String[] MODE_LABELS = { "平移", "起点", "终点", "禁行/撤销", "道岔", "途经", "软避", "断线",
			"框禁" };
	private static final int ROW1_Y = 6;
	private static final int ROW2_Y = 28;
	private static final int ROW3_Y = 50;
	private static final int TOP = 76;
	/** Actual top of the map area; moves down when the second button row wraps. */
	private int mapTop = TOP;
	/** Bottom edge of the last extra button row; the rename input goes below it. */
	private int extraBottomY = ROW3_Y + 20;
	private static final int BOTTOM_MARGIN = 34;
	private static final double MIN_ZOOM = 1;
	private static final double MAX_ZOOM = 28;
	/** Colors for other lines on the map (by global line index), chosen to not clash with blue/cyan/green. */
	private static final int[] LINE_COLORS = { 0xFFF97316, 0xFFC026D3, 0xFFEC4899, 0xFF94A3B8, 0xFFA16207,
			0xFF6366F1 };

	private MapStatePayload state;
	private final Set<Long> forbidden = new HashSet<>();
	private final Set<Long> built = new HashSet<>();
	private final Set<Long> switchCells = new HashSet<>();
	private final Set<Long> soft = new HashSet<>();
	private final Set<Long> autoSoft = new HashSet<>();
	/** Junction / break marks in the current dimension: route block points and the 16x16 cells they sit in. */
	private final Set<Long> junctionPoints = new HashSet<>();
	private final Set<Long> junctionCells = new HashSet<>();
	private final List<int[]> waypoints = new ArrayList<>();
	private final Map<Long, Integer> swRes = new HashMap<>();
	private List<Point> alt1 = List.of();
	private List<Point> alt2 = List.of();
	private final Map<Long, Integer> terrain = new HashMap<>();
	private List<Point> forward = List.of();
	private List<Point> reverse = List.of();
	/** Corner polyline of the active route, kept for the screen-space double-track drawing. */
	private List<Point> routeCorners = List.of();
	/** Other lines in this dimension: global index, forward and reverse block lists, for multi-line drawing. */
	private final List<Integer> otherIdxList = new ArrayList<>();
	private final List<List<Point>> otherFwd = new ArrayList<>();
	private final List<List<Point>> otherRev = new ArrayList<>();
	/** Corner polylines of the other lines, parallel to {@link #otherIdxList}. */
	private final List<List<Point>> otherCorners = new ArrayList<>();
	/** Line clicked on the map: set before SELECT_LINE, opens rename once the switch is confirmed. */
	private int pendingRenameLine = -1;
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
	/** "框禁" tool: the cell where the rectangle drag started, and whether a rectangle drag is in progress. */
	private int rectStartCx;
	private int rectStartCz;
	private boolean rectSelecting;
	private final Button[] modeButtons = new Button[MODE_LABELS.length];
	private final List<Button> actionButtons = new ArrayList<>();
	private final List<String> actionLabels = new ArrayList<>();
	/** Armed dangerous button (clear forbidden / clear start-end): the next click on it really fires. */
	private int armedAction = -1;
	private Button armedButton;
	private String armedOriginal;
	/** Directory's "clear all material boxes" button waits for a second click. */
	private Button armedBoxButton;
	private boolean renameOpen;
	private boolean directoryOpen;
	private final List<Button> directoryButtons = new ArrayList<>();
	/** Section captions inside the directory panel ("工具", "线路", "更多") with their y positions. */
	private final List<Object[]> sectionTitles = new ArrayList<>();
	private int panelX;
	private int panelY;
	private int panelW;
	private int panelH;
	private EditBox renameBox;
	private Button renameConfirm;
	private Button renameCancel;
	private boolean coordOpen;
	private EditBox coordBox;
	private Button coordStart;
	private Button coordEnd;
	private Button coordCancel;
	private boolean styleOpen;
	private EditBox[] styleBoxes;
	private Button styleConfirm;
	private Button styleReset;
	private Button styleCancel;
	private int styleX;
	private int styleY;
	private int styleW;
	private int styleH;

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
		coordOpen = false;
		closeStylePanel(false);
		coordBox = null;
		coordStart = null;
		coordEnd = null;
		coordCancel = null;
		styleOpen = false;
		styleBoxes = null;
		styleConfirm = null;
		styleReset = null;
		styleCancel = null;
		modeButtons[0] = addButton("平移", MODE_PAN);
		modeButtons[1] = addButton("起点", MODE_START);
		modeButtons[2] = addButton("终点", MODE_END);
		modeButtons[3] = addButton("禁行/撤销", MODE_FORBID);
		modeButtons[4] = addButton("道岔", MODE_SWITCH);
		modeButtons[5] = addButton("途经", MODE_WAYPOINT);
		modeButtons[6] = addButton("软避", MODE_SOFT);
		modeButtons[7] = addButton("断线", MODE_SPLIT);
		modeButtons[8] = addButton("框禁", MODE_RECT);
		layoutModeButtons();
		layoutActionButtons();
		layoutExtraButtons();
		updateModeButtons();
		armedAction = -1;
		armedButton = null;
		armedOriginal = null;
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
				.bounds(0, ROW1_Y, 50, 20).build();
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

	/** Second button row: plan, build, pause, undo and the clear helpers. */
	private void layoutActionButtons() {
		String[] labels = { "重新规划", "开始施工", "暂停/继续", "撤销", "清空禁行", "清空起终点", "回到我", "刷新",
				"投影" };
		int[] actions = { MapActionPayload.PLAN, MapActionPayload.BUILD, -1, MapActionPayload.UNDO,
				MapActionPayload.CLEAR_FORBID, MapActionPayload.CLEAR_POS, -2, MapActionPayload.REFRESH, -5 };
		int gap = 3;
		int count = labels.length;
		int bw = Math.min(90, (width - 16 - gap * (count - 1)) / count);
		int total = bw * count + gap * (count - 1);
		int x = (width - total) / 2;
		actionButtons.clear();
		actionLabels.clear();
		for (int i = 0; i < count; i++) {
			final int action = actions[i];
			final String label = labels[i];
			Button b = Button.builder(Component.literal(label), button -> onActionButton(action, button, label))
					.bounds(x, ROW2_Y, bw, 20).build();
			addRenderableWidget(b);
			actionButtons.add(b);
			actionLabels.add(label);
			x += bw + gap;
		}
	}

	/** Clearing forbidden cells or start/end wipes lots of marking work, so they ask for a second click. */
	private void onActionButton(int action, Button button, String label) {
		if (armedAction != action && (action == MapActionPayload.CLEAR_FORBID || action == MapActionPayload.CLEAR_POS)) {
			if (armedButton != null) {
				armedButton.setMessage(Component.literal(armedOriginal));
			}
			armedAction = action;
			armedButton = button;
			armedOriginal = label;
			button.setMessage(Component.literal("再点确认!"));
			this.message = "危险操作：再点一次按钮才真正执行";
			this.messageOk = true;
			return;
		}
		if (armedButton != null) {
			armedButton.setMessage(Component.literal(armedOriginal));
		}
		armedAction = -1;
		armedButton = null;
		armedOriginal = null;
		onAction(action);
	}

	/** Third button row: switch lines and open the directory (line list and the rarer helpers). */
	private void layoutExtraButtons() {
		String[] labels = { "◀ 上一条线", "下一条线 ▶", "目录", "总览图" };
		int[] actions = { MapActionPayload.PREV_LINE, MapActionPayload.NEXT_LINE, -4, -6 };
		int[] widths = { 96, 96, 60, 60 };
		int gap = 4;
		int maxX = width - 8;
		int rowStart = 0;
		int y = ROW3_Y;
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
				Button b = Button.builder(Component.literal(labels[k]), button -> onAction(action))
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
		if (action == -6) {
			ClientHooks.openOverview();
			return;
		}
		if (action == -5) {
			ClientWorldOverlay.toggleProjection();
			this.message = "施工投影：" + (ClientWorldOverlay.projectionOn() ? "开（只显示视距内的轨道与桥面护栏，P 键切换）"
					: "关（P 键切换）");
			this.messageOk = true;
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

	/** Opens the directory panel: the line list (click to switch & rename) and the rarer helpers live here. */
	private void openDirectory() {
		if (renameOpen) {
			closeRename(false);
		}
		if (coordOpen) {
			closeCoord(false);
		}
		closeDirectory();
		directoryOpen = true;
		int w = 220;
		int gap = 3;
		int contentX = (width - w) / 2;
		panelW = w + 24;
		panelX = contentX - 12;
		panelY = extraBottomY + 6;
		int y = panelY + 6;
		// Lines: one button per line; clicking one makes it the line that plan/build edit.
		sectionTitles.add(new Object[] { "线路（点一条，修的就是它）", y });
		y += 14;
		String[] names = state == null ? new String[0] : state.lineNames();
		for (int i = 0; i < names.length; i++) {
			String nm = names[i].length() > 14 ? names[i].substring(0, 13) + "…" : names[i];
			final int idx = i;
			Button b = Button.builder(Component.literal((i == state.lineIndex() ? "▶ " : "") + (i + 1) + ". " + nm),
					button -> onDirectoryAction(8, idx)).bounds(contentX, y, w, 18).build();
			directoryButtons.add(b);
			addRenderableWidget(b);
			y += 20;
		}
		// A fresh blank line so a new route does not overwrite the one being planned/built.
		Button newLine = Button.builder(Component.literal("＋ 新建线路（空白线，自动编号）"), button -> onDirectoryAction(9, 0))
				.bounds(contentX, y, w, 18).build();
		directoryButtons.add(newLine);
		addRenderableWidget(newLine);
		y += 20;
		// Rare helpers, kept from the old directory.
		y += 2;
		sectionTitles.add(new Object[] { "更多", y });
		y += 14;
		int halfW = (w - gap) / 2;
		Button b3 = Button.builder(Component.literal("以我为中心 3×3 禁行"), button -> onDirectoryAction(2, 1))
				.bounds(contentX, y, halfW, 18).build();
		directoryButtons.add(b3);
		addRenderableWidget(b3);
		Button b5 = Button.builder(Component.literal("5×5 禁行"), button -> onDirectoryAction(2, 2))
				.bounds(contentX + halfW + gap, y, halfW, 18).build();
		directoryButtons.add(b5);
		addRenderableWidget(b5);
		y += 20;
		String[][] moreItems = { { "✏ 改名当前线路", "0", "0" }, { "⌨ 坐标设起终点", "1", "0" },
				{ "把范围内水面标为软避让", "3", "0" }, { "清空途经点", "4", "0" }, { "清空软避让", "5", "0" },
				{ "📋 材料清单（精确试算）", "12", "0" }, { "📦 登记起点 16 格内的箱子", "10", "0" },
				{ "🧱 构件方块（地基/护栏/灯/柱子）", "13", "0" } };
		for (String[] item : moreItems) {
			final int type = Integer.parseInt(item[1]);
			final int arg = Integer.parseInt(item[2]);
			Button b = Button.builder(Component.literal(item[0]), button -> onDirectoryAction(type, arg))
					.bounds(contentX, y, w, 18).build();
			directoryButtons.add(b);
			addRenderableWidget(b);
			y += 20;
		}
		armedBoxButton = null;
		Button clearBoxes = Button.builder(Component.literal("🗑 清除全部材料箱"), button -> {
			if (armedBoxButton != button) {
				if (armedBoxButton != null) {
					armedBoxButton.setMessage(Component.literal("🗑 清除全部材料箱"));
				}
				armedBoxButton = button;
				button.setMessage(Component.literal("再点确认清除全部材料箱!"));
				this.message = "危险操作：再点一次才清除全部材料箱（只清登记，不动箱子）";
				this.messageOk = true;
				return;
			}
			armedBoxButton = null;
			// keep the directory open so the refreshed state is visible
			send(MapActionPayload.CLEAR_MATERIAL_BOX, 0, 0);
		}).bounds(contentX, y, w, 18).build();
		directoryButtons.add(clearBoxes);
		addRenderableWidget(clearBoxes);
		y += 20;
		int candidates = state == null ? 0
				: (state.alt1X().length > 0 ? 1 : 0) + (state.alt2X().length > 0 ? 1 : 0);
		for (int i = 0; i <= candidates; i++) {
			final int arg = i;
			Button b = Button.builder(Component.literal(i == 0 ? "方案一（当前主路线）"
					: RailActions.planName(i)), button -> onDirectoryAction(6, arg)).bounds(contentX, y, w, 18).build();
			directoryButtons.add(b);
			addRenderableWidget(b);
			y += 20;
		}
		Button close = Button.builder(Component.literal("关闭"), button -> closeDirectory())
				.bounds(contentX, y, w, 18).build();
		directoryButtons.add(close);
		addRenderableWidget(close);
		y += 20;
		panelH = y - panelY + 6;
		// Keep the panel on screen: shift it and its content up when it would run past the bottom.
		if (panelY + panelH > height - 4) {
			int shift = panelY + panelH - (height - 4);
			int target = Math.max(2, panelY - shift);
			shift = panelY - target;
			panelY = target;
			for (Button b : directoryButtons) {
				b.setY(b.getY() - shift);
			}
			for (int i = 0; i < sectionTitles.size(); i++) {
				Object[] t = sectionTitles.get(i);
				t[1] = (int) t[1] - shift;
			}
		}
	}

	private void onDirectoryAction(int type, int arg) {
		switch (type) {
			case 0 -> {
				closeDirectory();
				openRename();
			}
			case 1 -> {
				closeDirectory();
				openCoordInput();
			}
			case 2 -> send(arg == 1 ? MapActionPayload.FORBID_3X3 : MapActionPayload.FORBID_5X5, 0, 0);
			case 3 -> send(MapActionPayload.WATER_SOFT, 0, 0);
			case 4 -> send(MapActionPayload.CLEAR_WAYPOINTS, 0, 0);
			case 5 -> send(MapActionPayload.CLEAR_SOFT, 0, 0);
			case 6 -> send(MapActionPayload.SELECT_ROUTE, arg, 0);
			case 10 -> send(MapActionPayload.NEAR_MATERIAL_BOX, 0, 0);
			case 12 -> send(MapActionPayload.MATERIAL_REPORT, 0, 0);
			case 13 -> {
				closeDirectory();
				openStylePanel();
			}
			case 8 -> {
				closeDirectory();
				send(MapActionPayload.SELECT_LINE, arg, 0);
			}
			case 9 -> {
				closeDirectory();
				send(MapActionPayload.NEW_LINE, 0, 0);
			}
			default -> closeDirectory();
		}
	}

	/** Opens the four-field panel for the customizable bridge components (foundation, fence, lamp, pillar). */
	private void openStylePanel() {
		closeStylePanel(false);
		closeRename(false);
		closeCoord(false);
		styleOpen = true;
		styleW = 380;
		styleX = (width - styleW) / 2;
		styleY = extraBottomY + 30;
		styleH = 6 + 16 + 4 * 22 + 4 + 20 + 6;
		String[] labels = { "轨下地基", "两侧护栏", "上方灯", "下方柱子" };
		String[] values = state == null ? new String[4]
				: new String[] { state.styleBase(), state.styleFence(), state.styleLamp(), state.stylePillar() };
		styleBoxes = new EditBox[4];
		for (int i = 0; i < 4; i++) {
			EditBox box = new EditBox(font, styleX + 84, styleY + 22 + i * 22, styleW - 96, 18,
					Component.literal(labels[i]));
			box.setMaxLength(120);
			box.setHint(Component.literal("留空 = 默认方块，例 minecraft:stone_bricks"));
			box.setValue(values[i] == null ? "" : values[i]);
			addRenderableWidget(box);
			styleBoxes[i] = box;
		}
		int by = styleY + 22 + 4 * 22 + 4;
		styleConfirm = Button.builder(Component.literal("保存构件"), b -> saveStyle())
				.bounds(styleX + 12, by, 110, 18).build();
		addRenderableWidget(styleConfirm);
		styleReset = Button.builder(Component.literal("恢复默认"), b -> {
			for (EditBox eb : styleBoxes) {
				if (eb != null) {
					eb.setValue("");
				}
			}
		}).bounds(styleX + 128, by, 90, 18).build();
		addRenderableWidget(styleReset);
		styleCancel = Button.builder(Component.literal("取消"), b -> closeStylePanel(false))
				.bounds(styleX + 224, by, 70, 18).build();
		addRenderableWidget(styleCancel);
		setFocused(styleBoxes[0]);
		styleBoxes[0].setFocused(true);
	}

	private void saveStyle() {
		if (styleBoxes == null) {
			return;
		}
		ClientPacketDistributor.sendToServer(new StylePayload(styleBoxes[0].getValue().trim(),
				styleBoxes[1].getValue().trim(), styleBoxes[2].getValue().trim(), styleBoxes[3].getValue().trim()));
		closeStylePanel(false);
	}

	private void closeStylePanel(boolean unused) {
		styleOpen = false;
		if (styleBoxes != null) {
			for (EditBox eb : styleBoxes) {
				if (eb != null) {
					removeWidget(eb);
				}
			}
		}
		styleBoxes = null;
		for (GuiEventListener w : new GuiEventListener[] { styleConfirm, styleReset, styleCancel }) {
			if (w != null) {
				removeWidget(w);
			}
		}
		styleConfirm = null;
		styleReset = null;
		styleCancel = null;
		setFocused(null);
	}

	private void closeDirectory() {
		directoryOpen = false;
		armedBoxButton = null;
		for (Button b : directoryButtons) {
			removeWidget(b);
		}
		directoryButtons.clear();
		sectionTitles.clear();
	}

	/** Opens the rename input row: an edit box plus confirm and cancel buttons. */
	private void openRename() {
		closeRename(false);
		closeDirectory();
		closeCoord(false);
		renameOpen = true;
		int boxW = 200;
		int btnW = 46;
		int total = boxW + 4 + btnW + 4 + btnW;
		int x = (width - total) / 2;
		int y = extraBottomY + 22;
		renameBox = new EditBox(font, x, y, boxW, 18, Component.literal("正式编号"));
		renameBox.setMaxLength(24);
		renameBox.setValue(state != null ? state.formal() : "");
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

	/** Opens the coordinate input row: type "x z" in block coordinates, Enter sets the start. */
	private void openCoordInput() {
		closeCoord(false);
		coordOpen = true;
		int boxW = 160;
		int btnW = 60;
		int total = boxW + 4 + btnW + 4 + btnW + 4 + 46;
		int x = (width - total) / 2;
		int y = extraBottomY + 22;
		coordBox = new EditBox(font, x, y, boxW, 18, Component.literal("x z"));
		coordBox.setMaxLength(32);
		coordBox.setHint(Component.literal("例: 1024 -352"));
		addRenderableWidget(coordBox);
		coordStart = Button.builder(Component.literal("设起点"), b -> sendCoord(true))
				.bounds(x + boxW + 4, y, btnW, 18).build();
		addRenderableWidget(coordStart);
		coordEnd = Button.builder(Component.literal("设终点"), b -> sendCoord(false))
				.bounds(x + boxW + 8 + btnW, y, btnW, 18).build();
		addRenderableWidget(coordEnd);
		coordCancel = Button.builder(Component.literal("取消"), b -> closeCoord(false))
				.bounds(x + boxW + 12 + btnW * 2, y, 46, 18).build();
		addRenderableWidget(coordCancel);
		setFocused(coordBox);
		coordBox.setFocused(true);
	}

	private void sendCoord(boolean start) {
		if (coordBox == null) {
			return;
		}
		String[] parts = coordBox.getValue().trim().split("[,\\s]+");
		if (parts.length < 2) {
			this.message = "请输入两个数字：方块坐标 x z";
			this.messageOk = false;
			return;
		}
		try {
			int x = Integer.parseInt(parts[0]);
			int z = Integer.parseInt(parts[1]);
			send(start ? MapActionPayload.SET_START : MapActionPayload.SET_END, Math.floorDiv(x, 16),
					Math.floorDiv(z, 16));
			closeCoord(false);
		} catch (NumberFormatException e) {
			this.message = "坐标没看懂：" + coordBox.getValue();
			this.messageOk = false;
		}
	}

	private void closeCoord(boolean apply) {
		coordOpen = false;
		for (GuiEventListener w : new GuiEventListener[] { coordBox, coordStart, coordEnd, coordCancel }) {
			if (w != null) {
				removeWidget(w);
			}
		}
		coordBox = null;
		coordStart = null;
		coordEnd = null;
		coordCancel = null;
		setFocused(null);
	}

	private void closeRename(boolean save) {
		renameOpen = false;
		if (save && renameBox != null) {
			// Blank clears the formal name (the line then shows only its default code).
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
		soft.clear();
		for (int i = 0; i < payload.softCx().length; i++) {
			soft.add(cellKey(payload.softCx()[i], payload.softCz()[i]));
		}
		autoSoft.clear();
		for (int i = 0; i < payload.autoCx().length; i++) {
			autoSoft.add(cellKey(payload.autoCx()[i], payload.autoCz()[i]));
		}
		waypoints.clear();
		for (int i = 0; i < payload.waypointCx().length; i++) {
			waypoints.add(new int[] { payload.waypointCx()[i], payload.waypointCz()[i] });
		}
		junctionPoints.clear();
		junctionCells.clear();
		for (int i = 0; i < payload.junctionX().length; i++) {
			junctionPoints.add(posKey(payload.junctionX()[i], payload.junctionZ()[i]));
			junctionCells.add(cellKey(Math.floorDiv(payload.junctionX()[i], 16),
					Math.floorDiv(payload.junctionZ()[i], 16)));
		}
		swRes.clear();
		for (int i = 0; i < payload.swResX().length; i++) {
			swRes.put(posKey(payload.swResX()[i], payload.swResZ()[i]), payload.swResSide()[i]);
		}
		alt1 = toPoints(payload.alt1X(), payload.alt1Z());
		alt2 = toPoints(payload.alt2X(), payload.alt2Z());
		otherIdxList.clear();
		otherFwd.clear();
		otherRev.clear();
		otherCorners.clear();
		int opos = 0;
		for (int li = 0; li < payload.otherIdx().length; li++) {
			List<Point> cs = new ArrayList<>(payload.otherCornerCounts()[li]);
			for (int k = 0; k < payload.otherCornerCounts()[li]; k++) {
				cs.add(new Point(payload.otherCornerX()[opos], payload.otherCornerZ()[opos]));
				opos++;
			}
			List<Point> fblocks = safeBlocks(cs);
			List<Point> left = safeOffset(cs);
			List<Point> rblocks = safeBlocks(left);
			otherIdxList.add(payload.otherIdx()[li]);
			otherFwd.add(fblocks);
			otherRev.add(rblocks);
			// A line whose corners cannot be expanded is skipped instead of breaking the whole map.
			otherCorners.add(fblocks.size() >= 2 ? cs : List.of());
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
		List<Point> corners = new ArrayList<>();
		for (int i = 0; i < payload.cornerX().length; i++) {
			corners.add(new Point(payload.cornerX()[i], payload.cornerZ()[i]));
		}
		routeCorners = List.of();
		if (corners.size() >= 2) {
			List<Point> f = safeBlocks(corners);
			List<Point> r = safeBlocks(safeOffset(corners));
			if (f.size() >= 2) {
				forward = f;
				reverse = r;
				routeCorners = corners;
			} else {
				forward = List.of();
				reverse = List.of();
			}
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
		// A line was clicked on the map: once the server confirms the switch, open its rename box.
		if (pendingRenameLine >= 0) {
			if (payload.lineIndex() == pendingRenameLine) {
				pendingRenameLine = -1;
				openRename();
			} else if (!payload.message().isEmpty() && !payload.messageOk()) {
				pendingRenameLine = -1; // switch rejected (e.g. building in progress), drop the rename request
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

	/** Key for a block position (used for switch reservations and terrain colors). */
	private static long posKey(int x, int z) {
		return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
	}

	private static List<Point> toPoints(int[] x, int[] z) {
		List<Point> out = new ArrayList<>(x.length);
		for (int i = 0; i < x.length; i++) {
			out.add(new Point(x[i], z[i]));
		}
		return out;
	}

	/** Expands corners to blocks, returning an empty list instead of throwing on a non-orthogonal route. */
	private static List<Point> safeBlocks(List<Point> corners) {
		try {
			return Geometry.blocks(corners);
		} catch (RuntimeException e) {
			return List.of();
		}
	}

	/** Offsets corners to the left, or an empty list when the route cannot be offset. */
	private static List<Point> safeOffset(List<Point> corners) {
		try {
			return Geometry.offsetLeft(corners, LinePlan.TRACK_GAP);
		} catch (RuntimeException e) {
			return List.of();
		}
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

		// Satellite background (v4): map colors of already generated chunks, drawn under everything.
		for (Map.Entry<Long, Integer> entry : terrain.entrySet()) {
			long k = entry.getKey();
			int bcx = (int) (k >> 32);
			int bcz = (int) k;
			if (bcx >= cx0 && bcx <= cx1 && bcz >= cz0 && bcz <= cz1) {
				fillCell(g, bcx, bcz, entry.getValue(), 0);
			}
		}

		// Grid lines: every cell when zoomed in, coarser lines when zoomed far out.
		int step = zoom >= 9 ? 1 : (zoom >= 5 ? 4 : (zoom >= 2 ? 8 : 16));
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

		// Soft-avoid cells (v4): yellow = player-marked, pale yellow = suggested water.
		for (long key : soft) {
			int scx = (int) (key >> 32);
			int scz = (int) key;
			if (scx >= cx0 && scx <= cx1 && scz >= cz0 && scz <= cz1) {
				fillCell(g, scx, scz, 0x8CC8A018, 0);
			}
		}
		for (long key : autoSoft) {
			int acx = (int) (key >> 32);
			int acz = (int) key;
			if (acx >= cx0 && acx <= cx1 && acz >= cz0 && acz <= cz1) {
				fillCell(g, acx, acz, 0x4CC8B030, 0);
			}
		}

		// Start and end cells of the active line.
		if (state != null) {
			if (state.hasStart()) {
				drawCellMarker(g, state.startCx(), state.startCz(), 0xFF2FBF5A, 0x552FBF5A);
			}
			if (state.hasEnd()) {
				drawCellMarker(g, state.endCx(), state.endCz(), 0xFFD64545, 0x55D64545);
			}
		}

		// Waypoint cells (v4): orange frames with the passing order.
		for (int i = 0; i < waypoints.size(); i++) {
			int[] w = waypoints.get(i);
			if (w[0] < cx0 || w[0] > cx1 || w[1] < cz0 || w[1] > cz1) {
				continue;
			}
			int wx0 = (int) Math.floor(ox + w[0] * zoom);
			int wy0 = (int) Math.floor(oy + w[1] * zoom);
			int wx1 = (int) Math.ceil(ox + (w[0] + 1) * zoom);
			int wy1 = (int) Math.ceil(oy + (w[1] + 1) * zoom);
			frame(g, wx0, wy0, wx1, wy1, 0xFFFF9C42);
			frame(g, wx0 + 1, wy0 + 1, wx1 - 1, wy1 - 1, 0xFFFF9C42);
			if (zoom >= 7) {
				g.text(font, String.valueOf(i + 1), wx0 + 3, wy0 + 2, 0xFFFFD08A);
			}
		}

		// Alternate candidate routes (v4): thin dim gray and dim violet lines under the tracks.
		drawAltLine(g, alt1, 0x9C9AA7B4);
		drawAltLine(g, alt2, 0x9CC084FC);

		// Other lines: each in its own color (dimmer than the active line), reverse track semi-transparent.
		for (int i = 0; i < otherCorners.size(); i++) {
			int oc = LINE_COLORS[Math.floorMod(otherIdxList.get(i), LINE_COLORS.length)];
			drawRouteTracks(g, otherCorners.get(i), oc, (oc & 0x00FFFFFF) | 0xA8000000, 0xFF22C55E);
		}

		// Active line: two separate parallel track lines by direction; built stretches turn green.
		drawRouteTracks(g, routeCorners, 0xFF3B82F6, 0xFF22D3EE, 0xFF22C55E);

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

		// Reserved junctions (v3): amber block marker with a white center dot.
		if (zoom >= 6 && !swRes.isEmpty()) {
			double scale = zoom / 16.0;
			int size = Math.max(2, (int) Math.ceil(scale));
			for (Map.Entry<Long, Integer> entry : swRes.entrySet()) {
				long k = entry.getKey();
				int bx = (int) (k >> 32);
				int bz = (int) k;
				int px = (int) Math.floor(ox + bx * scale);
				int py = (int) Math.floor(oy + bz * scale);
				if (px < l - 1 || px > r || py < t - 1 || py > b) {
					continue;
				}
				g.fill(px, py, px + size, py + size, 0xFFFFB020);
				g.fill(px + size / 2 - 1, py + size / 2 - 1, px + size / 2 + 1, py + size / 2 + 1, 0xFFFFFFFF);
			}
		}

		// Junction / break marks: magenta diamond with a white core, drawn on top of the tracks.
		if (!junctionPoints.isEmpty()) {
			double scale = zoom / 16.0;
			for (long key : junctionPoints) {
				int bx = (int) (key >> 32);
				int bz = (int) key;
				int px = (int) Math.round(originX() + (bx + 0.5) * scale);
				int py = (int) Math.round(originY() + (bz + 0.5) * scale);
				if (px < l - 6 || px > r + 6 || py < t - 6 || py > b + 6) {
					continue;
				}
				g.fill(px - 5, py - 1, px + 6, py + 2, 0xFFFF4FD8);
				g.fill(px - 1, py - 5, px + 2, py + 6, 0xFFFF4FD8);
				g.fill(px - 2, py - 2, px + 3, py + 3, 0xFFFFFFFF);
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

		// "框禁" rectangle drag preview: translucent box from the start cell to the hovered cell.
		int mx = g.mouseX();
		int my = g.mouseY();
		if (mode == MODE_RECT && rectSelecting && inViewport(mx, my)) {
			int rcx = cellAtX(mx);
			int rcz = cellAtZ(my);
			int x0 = (int) Math.floor(ox + Math.min(rectStartCx, rcx) * zoom);
			int z0 = (int) Math.floor(oy + Math.min(rectStartCz, rcz) * zoom);
			int x1 = (int) Math.ceil(ox + (Math.max(rectStartCx, rcx) + 1) * zoom);
			int z1 = (int) Math.ceil(oy + (Math.max(rectStartCz, rcz) + 1) * zoom);
			int rx0 = Math.max(x0, l);
			int rz0 = Math.max(z0, t);
			int rx1 = Math.min(x1, r);
			int rz1 = Math.min(z1, b);
			if (rx1 > rx0 && rz1 > rz0) {
				g.fill(rx0, rz0, rx1, rz1, 0x33FF7043);
				frame(g, rx0, rz0, rx1, rz1, 0xFFFF7043);
			}
		}

		// Hover cell highlight.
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

		// Line name labels (active line and other lines), drawn on top so each route is identifiable.
		drawLineLabels(g);

		// Viewport frame.
		frame(g, l, t, r, b, 0xFF5A6B7C);
	}

	/** Line name labels drawn on the map: one chip per line (active plus every other drawn line). */
	private void drawLineLabels(GuiGraphicsExtractor g) {
		List<int[]> placed = new ArrayList<>();
		if (state != null && forward.size() >= 2) {
			drawLineChip(g, state.name(), forward, 0xFF3B82F6, placed);
		}
		for (int i = 0; i < otherFwd.size(); i++) {
			if (otherFwd.get(i).size() < 2) {
				continue;
			}
			int idx = otherIdxList.get(i);
			String name = state != null && idx >= 0 && idx < state.lineNames().length ? state.lineNames()[idx] : "";
			if (name.isEmpty()) {
				continue;
			}
			drawLineChip(g, name, otherFwd.get(i), LINE_COLORS[Math.floorMod(idx, LINE_COLORS.length)], placed);
		}
	}

	/**
	 * Draws a small name chip on the line's visible stretch (not necessarily its global middle, which is often
	 * off-screen when zoomed in), nudging it until it covers neither another chip nor leaves the viewport.
	 */
	private void drawLineChip(GuiGraphicsExtractor g, String name, List<Point> blocks, int color,
			List<int[]> placed) {
		if (name == null || name.isEmpty() || blocks.isEmpty()) {
			return;
		}
		double scale = zoom / 16.0;
		int pad = 6;
		int chipW = font.width(name) + pad + 4;
		int chipH = 11;
		int l = vx0();
		int t = vy0();
		int r = vx1();
		int b = vy1();
		int first = -1;
		int last = -1;
		for (int i = 0; i < blocks.size(); i++) {
			Point p = blocks.get(i);
			int px = (int) Math.round(originX() + (p.x + 0.5) * scale);
			int py = (int) Math.round(originY() + (p.z + 0.5) * scale);
			if (px >= l && px <= r && py >= t && py <= b) {
				if (first < 0) {
					first = i;
				}
				last = i;
			}
		}
		if (first < 0) {
			return; // the line is not visible in the current view
		}
		int span = last - first;
		double[] fractions = { 0.5, 0.35, 0.65, 0.2, 0.8, 0.1, 0.9 };
		int[] dyShifts = { -chipH / 2, -chipH / 2 - 13, -chipH / 2 + 13 };
		int fallbackX = -1;
		int fallbackY = -1;
		for (double f : fractions) {
			int idx = first + (int) Math.round(span * f);
			Point p = blocks.get(Math.max(0, Math.min(blocks.size() - 1, idx)));
			int px = (int) Math.round(originX() + (p.x + 0.5) * scale);
			int py = (int) Math.round(originY() + (p.z + 0.5) * scale);
			if (px < l || px > r || py < t || py > b) {
				continue;
			}
			for (int dy : dyShifts) {
				int x = Math.max(l + 2, Math.min(r - chipW - 2, px - chipW / 2));
				int y = Math.max(t + 2, Math.min(b - chipH - 2, py + dy));
				if (fallbackX < 0) {
					fallbackX = x;
					fallbackY = y;
				}
				boolean hits = false;
				for (int[] q : placed) {
					if (x < q[0] + q[2] + 2 && x + chipW + 2 > q[0] && y < q[1] + q[3] + 2 && y + chipH + 2 > q[1]) {
						hits = true;
						break;
					}
				}
				if (!hits) {
					placed.add(new int[] { x, y, chipW, chipH });
					paintLineChip(g, name, x, y, chipW, chipH, color);
					return;
				}
			}
		}
		if (fallbackX >= 0) {
			placed.add(new int[] { fallbackX, fallbackY, chipW, chipH });
			paintLineChip(g, name, fallbackX, fallbackY, chipW, chipH, color);
		}
	}

	private void paintLineChip(GuiGraphicsExtractor g, String name, int x, int y, int w, int h, int color) {
		g.fill(x, y, x + w, y + h, 0xE6121A24);
		g.fill(x, y, x + 3, y + h, color);
		frame(g, x, y, x + w, y + h, color);
		g.text(font, name, x + 6, y + 1, 0xFFF1F5F9);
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

	/**
	 * Draws a planned double track from its corner polyline: two parallel lines with a screen-space gap that
	 * stays visible at every zoom (the real 2-block gap would be 1px or less when zoomed out and the two
	 * directions would paint over each other). The forward track runs on the right of travel, the reverse
	 * track on the left, matching where the builder lays them. Built stretches turn green.
	 */
	private void drawRouteTracks(GuiGraphicsExtractor g, List<Point> corners, int fwdColor, int revColor,
			int builtColor) {
		if (corners == null || corners.size() < 2) {
			return;
		}
		List<Point> cs = new ArrayList<>();
		for (Point p : corners) {
			if (cs.isEmpty() || !cs.get(cs.size() - 1).equals(p)) {
				cs.add(p);
			}
		}
		int m = cs.size();
		if (m < 2) {
			return;
		}
		int n = m - 1;
		int[] dx = new int[n];
		int[] dz = new int[n];
		int[] len = new int[n];
		for (int i = 0; i < n; i++) {
			Point a = cs.get(i);
			Point b = cs.get(i + 1);
			int sx = Integer.signum(b.x - a.x);
			int sz = Integer.signum(b.z - a.z);
			if (sx != 0 && sz != 0) {
				return; // not an orthogonal route: leave it undrawn rather than drawing something wrong
			}
			len[i] = Math.abs(b.x - a.x) + Math.abs(b.z - a.z);
			if (len[i] <= 0) {
				return;
			}
			if (i > 0 && sx == -dx[i - 1] && sz == -dz[i - 1]) {
				return; // a 180-degree fold cannot be drawn as two clean parallel tracks
			}
			dx[i] = sx;
			dz[i] = sz;
		}
		double scale = zoom / 16.0;
		double h = Math.max(2.0, scale); // px from the centreline to each track centre
		int thickness = zoom >= 20 ? 3 : 2;
		int l = vx0();
		int t = vy0();
		int r = vx1();
		int b = vy1();
		double[] px = new double[m];
		double[] pz = new double[m];
		for (int j = 0; j < m; j++) {
			Point p = cs.get(j);
			px[j] = originX() + (p.x + 0.5) * scale;
			pz[j] = originY() + (p.z + 0.5) * scale;
		}
		// Screen-space left normal of each segment: world left of (dx, dz) maps to (dz, -dx) on screen.
		double[] lx = new double[n];
		double[] ly = new double[n];
		for (int i = 0; i < n; i++) {
			lx[i] = dz[i];
			ly[i] = -dx[i];
		}
		double[] leftX = new double[m];
		double[] leftY = new double[m];
		double[] rightX = new double[m];
		double[] rightY = new double[m];
		for (int j = 0; j < m; j++) {
			double shiftX;
			double shiftY;
			if (j == 0) {
				shiftX = lx[0] * h;
				shiftY = ly[0] * h;
			} else if (j == m - 1) {
				shiftX = lx[n - 1] * h;
				shiftY = ly[n - 1] * h;
			} else if (dx[j - 1] == dx[j] && dz[j - 1] == dz[j]) {
				shiftX = lx[j] * h;
				shiftY = ly[j] * h;
			} else {
				// Right-angle corner: the two offset lines meet at corner + (n_prev + n_next) * h.
				shiftX = (lx[j - 1] + lx[j]) * h;
				shiftY = (ly[j - 1] + ly[j]) * h;
			}
			leftX[j] = px[j] + shiftX;
			leftY[j] = pz[j] + shiftY;
			rightX[j] = px[j] - shiftX;
			rightY[j] = pz[j] - shiftY;
		}
		for (int i = 0; i < n; i++) {
			int ax = cs.get(i).x;
			int az = cs.get(i).z;
			int total = len[i];
			int runStart = 0;
			boolean runBuilt = builtCell(ax, az);
			for (int k = 1; k <= total; k++) {
				boolean cur = k < total && builtCell(ax + dx[i] * k, az + dz[i] * k);
				if (k == total || cur != runBuilt) {
					int color = runBuilt ? builtColor : revColor;
					drawTrackRun(g, leftX[i], leftY[i], dx[i], dz[i], runStart, k, scale, color, thickness,
							l, t, r, b);
					color = runBuilt ? builtColor : fwdColor;
					drawTrackRun(g, rightX[i], rightY[i], dx[i], dz[i], runStart, k, scale, color, thickness,
							l, t, r, b);
					runStart = k;
					runBuilt = cur;
				}
			}
		}
	}

	/** True when the 16x16 cell containing this block was already built. */
	private boolean builtCell(int x, int z) {
		return built.contains(cellKey(x >> 4, z >> 4));
	}

	/** One straight stretch of a track line between block offsets t0 and t1 along (dx, dz) from a vertex. */
	private void drawTrackRun(GuiGraphicsExtractor g, double vx, double vy, int dx, int dz, int t0, int t1,
			double scale, int color, int thickness, int l, int t, int r, int b) {
		double a = t0 * scale;
		double c = t1 * scale;
		if (dz == 0) {
			double x0 = vx + dx * a;
			double x1 = vx + dx * c;
			int px0 = (int) Math.round(Math.min(x0, x1));
			int px1 = (int) Math.round(Math.max(x0, x1));
			int py = (int) Math.round(vy - thickness / 2.0);
			int xa = Math.max(px0, l);
			int xb = Math.min(px1 + 1, r);
			int ya = Math.max(py, t);
			int yb = Math.min(py + thickness, b);
			if (xb > xa && yb > ya) {
				g.fill(xa, ya, xb, yb, color);
			}
		} else {
			double y0 = vy + dz * a;
			double y1 = vy + dz * c;
			int py0 = (int) Math.round(Math.min(y0, y1));
			int py1 = (int) Math.round(Math.max(y0, y1));
			int px = (int) Math.round(vx - thickness / 2.0);
			int xa = Math.max(px, l);
			int xb = Math.min(px + thickness, r);
			int ya = Math.max(py0, t);
			int yb = Math.min(py1 + 1, b);
			if (xb > xa && yb > ya) {
				g.fill(xa, ya, xb, yb, color);
			}
		}
	}

	/** Continuous track line: joins adjacent grid points with a thin bar; built stretches turn green. */
	private void drawTrackLine(GuiGraphicsExtractor g, List<Point> blocks, int color, int builtColor, int lineWidth) {
		if (blocks.size() < 2) {
			return;
		}
		double scale = zoom / 16.0;
		int half = lineWidth / 2;
		int l = vx0();
		int t = vy0();
		int r = vx1();
		int b = vy1();
		for (int i = 0; i + 1 < blocks.size(); i++) {
			Point p = blocks.get(i);
			Point q = blocks.get(i + 1);
			double ax = originX() + (p.x + 0.5) * scale;
			double ay = originY() + (p.z + 0.5) * scale;
			double bx = originX() + (q.x + 0.5) * scale;
			double by = originY() + (q.z + 0.5) * scale;
			int c = built.contains(cellKey(p.x >> 4, p.z >> 4)) ? builtColor : color;
			if (ay == by) { // horizontal run
				int y = (int) Math.round(ay) - half;
				int x0 = Math.max((int) Math.min(ax, bx), l);
				int x1 = Math.min((int) Math.max(ax, bx) + 1, r);
				if (x1 > x0 && y + lineWidth > t && y < b) {
					g.fill(x0, Math.max(y, t), x1, Math.min(y + lineWidth, b), c);
				}
			} else { // vertical run
				int x = (int) Math.round(ax) - half;
				int y0 = Math.max((int) Math.min(ay, by), t);
				int y1 = Math.min((int) Math.max(ay, by) + 1, b);
				if (y1 > y0 && x + lineWidth > l && x < r) {
					g.fill(Math.max(x, l), y0, Math.min(x + lineWidth, r), y1, c);
				}
			}
		}
	}

	/** Thin dim line for an alternate candidate route. */
	private void drawAltLine(GuiGraphicsExtractor g, List<Point> blocks, int color) {
		drawTrackLine(g, blocks, color, color, 1);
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

	/** Screen-space distance (px) from the point to the nearest segment of a block list; MAX_VALUE if none. */
	private double hitTestRoute(List<Point> blocks, double mx, double my) {
		double best = Double.MAX_VALUE;
		double scale = zoom / 16.0;
		for (int i = 0; i + 1 < blocks.size(); i++) {
			Point p = blocks.get(i);
			Point q = blocks.get(i + 1);
			double x0 = originX() + (p.x + 0.5) * scale;
			double y0 = originY() + (p.z + 0.5) * scale;
			double x1 = originX() + (q.x + 0.5) * scale;
			double y1 = originY() + (q.z + 0.5) * scale;
			if (mx < Math.min(x0, x1) - 8 || mx > Math.max(x0, x1) + 8 || my < Math.min(y0, y1) - 8
					|| my > Math.max(y0, y1) + 8) {
				continue;
			}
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
			if (d < best) {
				best = d;
			}
		}
		return best;
	}

	/** Global index of the line nearest to the screen point (within a few px), or -1. */
	private int hitTestLine(double mx, double my) {
		if (state == null) {
			return -1;
		}
		double best = 7;
		int hit = -1;
		double d = Math.min(hitTestRoute(forward, mx, my), hitTestRoute(reverse, mx, my));
		if (d < best) {
			best = d;
			hit = state.lineIndex();
		}
		for (int i = 0; i < otherFwd.size(); i++) {
			d = Math.min(hitTestRoute(otherFwd.get(i), mx, my), hitTestRoute(otherRev.get(i), mx, my));
			if (d < best) {
				best = d;
				hit = otherIdxList.get(i);
			}
		}
		return hit;
	}

	/** Clicking a line selects it; if it is another line, wait for the switch, then open rename. */
	private void clickLine(int globalIdx) {
		if (globalIdx == state.lineIndex()) {
			openRename();
		} else {
			pendingRenameLine = globalIdx;
			send(MapActionPayload.SELECT_LINE, globalIdx, 0);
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
			for (Object[] t : sectionTitles) {
				g.text(font, (String) t[0], panelX + 12, (int) t[1] + 5, 0xFFFFE066);
			}
		}
		if (styleOpen) {
			g.fill(styleX, styleY, styleX + styleW, styleY + styleH, 0xF0101820);
			frame(g, styleX, styleY, styleX + styleW, styleY + styleH, 0xFF4A5A6A);
			g.text(font, "构件方块：留空用默认；写方块 id（如 minecraft:stone_bricks），保存后重算材料", styleX + 10,
					styleY + 5, 0xFFFFE066);
			String[] labels = { "轨下地基", "两侧护栏", "上方灯", "下方柱子" };
			for (int i = 0; i < 4; i++) {
				g.text(font, labels[i], styleX + 14, styleY + 27 + i * 22, 0xFFE6EDF3);
			}
		}
		if (renameOpen) {
			g.text(font, "输入正式编号（留空=只用默认编号）：回车确认，Esc 取消", (width - 330) / 2, extraBottomY + 8,
					0xFFFFE066);
		}
		if (coordOpen) {
			g.text(font, "输入方块坐标 x z：回车或“设起点”，Esc 取消", (width - 300) / 2, extraBottomY + 8, 0xFFFFE066);
		}
		if (state == null) {
			g.text(font, "正在读取线路数据…" + (renameOpen ? "（输入正式编号：回车确认，Esc 取消）" : ""), 8, line1,
					0xFFB8C4D0);
			return;
		}
		int mx = g.mouseX();
		int my = g.mouseY();
		String hover = "";
		if (inViewport(mx, my)) {
			int hx = cellAtX(mx);
			int hz = cellAtZ(my);
			long key = cellKey(hx, hz);
			boolean bad = forbidden.contains(key);
			boolean done = built.contains(key);
			boolean isSoft = soft.contains(key);
			boolean isAuto = autoSoft.contains(key);
			int wp = -1;
			for (int i = 0; i < waypoints.size(); i++) {
				if (waypoints.get(i)[0] == hx && waypoints.get(i)[1] == hz) {
					wp = i;
					break;
				}
			}
			String sw = "";
			for (Map.Entry<Long, Integer> entry : swRes.entrySet()) {
				long k = entry.getKey();
				int bx = (int) (k >> 32);
				int bz = (int) k;
				if ((bx >> 4) == hx && (bz >> 4) == hz) {
					sw = " [道岔" + (entry.getValue() > 0 ? "右" : "左") + "开口]";
					break;
				}
			}
			hover = " | 悬停 格(" + hx + ", " + hz + ") 区域 x=" + hx * 16 + ".." + (hx * 16 + 15) + " z=" + hz * 16
					+ ".." + (hz * 16 + 15) + (bad ? " [禁行]" : "") + (isSoft ? " [软避让]" : "")
					+ (isAuto ? " [水面建议]" : "") + (done ? " [已建]" : "")
					+ (wp >= 0 ? " [途经" + (wp + 1) + "]" : "") + sw
					+ (junctionCells.contains(key) ? " [联络线/断开点]" : "");
			int hit = hitTestLine(mx, my);
			if (hit >= 0 && state.lineNames().length > hit) {
				hover += " [线路:" + state.lineNames()[hit] + (mode == MODE_PAN ? " — 点击可选中并改名]" : "]");
			}
		}
		String head = "线路 " + (state.lineIndex() + 1) + "/" + state.lineCount() + " " + state.name()
				+ "（修这条） 工具:" + MODE_LABELS[mode] + " [" + state.status() + "] 禁行 " + forbidden.size()
				+ " 软避 " + soft.size() + " 途经 " + waypoints.size()
				+ " 道岔 " + swRes.size() + " 已建 " + built.size() + " 格" + hover;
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
			second = "左键按模式点格（禁行/撤销：点空格标记、点已标记格撤销；框禁：拖一个矩形一次圈一片；平移点线路=选中并改名；"
					+ "断线点线路=断开并标联络线）；P 或“投影”按钮开关施工投影；目录里有材料清单与构件方块；"
					+ "绿线=已建 黄=软避让 淡黄=水面建议 橙框=途经 琥珀=道岔 亮绿=可接岔 灰/紫=方案二/三 粉菱=联络线";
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
		if (renameOpen || directoryOpen || coordOpen || styleOpen) {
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
			} else if (mode == MODE_SOFT || mode == MODE_WAYPOINT) {
				paintCell(cx, cz); // toggle off
			} else {
				beginPan(mx, my);
			}
			return true;
		}
		if (event.isLeftMouse()) {
			if (mode == MODE_PAN) {
				int hit = hitTestLine(mx, my);
				if (hit >= 0) {
					clickLine(hit);
				} else {
					beginPan(mx, my);
				}
				return true;
			}
			if (mode == MODE_SPLIT) {
				// Split the line under the click and mark a junction there.
				send(MapActionPayload.SPLIT_LINE, cx, cz);
				return true;
			}
			if (mode == MODE_RECT) {
				rectStartCx = cx;
				rectStartCz = cz;
				rectSelecting = true;
				dragging = true;
				panning = false;
				lastMouseX = mx;
				lastMouseY = my;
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
			case MODE_SWITCH -> send(MapActionPayload.TOGGLE_SWITCH, cx, cz);
			case MODE_WAYPOINT -> send(MapActionPayload.TOGGLE_WAYPOINT, cx, cz);
			case MODE_SOFT -> send(MapActionPayload.TOGGLE_SOFT, cx, cz);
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
		if (mode == MODE_RECT && rectSelecting) {
			return true;
		}
		if (mode == MODE_FORBID && inViewport(mx, my)) {
			int cx = cellAtX(mx);
			int cz = cellAtZ(my);
			long key = cellKey(cx, cz);
			if (key != lastPaintCell) {
				lastPaintCell = key;
				send(MapActionPayload.FORBID, cx, cz);
			}
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (rectSelecting) {
			rectSelecting = false;
			dragging = false;
			double mx = event.x();
			double my = event.y();
			if (inViewport(mx, my)) {
				int bx = cellAtX(mx);
				int bz = cellAtZ(my);
				ClientPacketDistributor.sendToServer(new MapRectPayload(MapRectPayload.FORBID, rectStartCx,
						rectStartCz, bx, bz));
			}
			return true;
		}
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
		if (styleOpen) {
			int key = event.key();
			if (key == 256) { // Esc: cancel
				closeStylePanel(false);
				return true;
			}
			if (key == 257) { // Enter: save
				saveStyle();
				return true;
			}
			if (super.keyPressed(event)) {
				return true;
			}
			return true;
		}
		if (coordOpen) {
			int key = event.key();
			if (key == 256) { // Esc: cancel
				closeCoord(false);
				return true;
			}
			if (key == 257) { // Enter: set the start point
				sendCoord(true);
				return true;
			}
			if (super.keyPressed(event)) {
				return true;
			}
			return true;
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
		if (key >= 49 && key <= 57) { // 1..9: switch mode
			setMode(key - 49);
			return true;
		}
		if (key == 80) { // P: toggle the build projection
			ClientWorldOverlay.toggleProjection();
			this.message = "施工投影：" + (ClientWorldOverlay.projectionOn() ? "开" : "关");
			this.messageOk = true;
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
