package net.twinrail.client;

import java.util.HashSet;
import java.util.Set;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.common.NeoForge;
import net.twinrail.data.RailStore;
import net.twinrail.network.MapActionPayload;
import net.twinrail.network.ProjectionPayload;

/**
 * Client-side world overlay:
 * - forbidden cells (red) and soft-avoid cells (yellow) are drawn as translucent 16x16 columns with an outline,
 *   so it is clear which cells are inside and which are outside;
 * - the rectangle being picked with the map item shows as an orange preview;
 * - the optional build projection shows the planned rails and bridge guardrails as translucent ghost blocks
 *   within a short radius of the camera.
 */
public final class ClientWorldOverlay {
	private static final int FORBIDDEN_RED = 0xFFFF3B3B;
	private static final int FORBIDDEN_FILL = 0x55FF3B3B;
	private static final int SOFT_YELLOW = 0xFFFFC83D;
	private static final int SOFT_FILL = 0x44FFC83D;
	private static final int PREVIEW_ORANGE = 0xFFFFB020;
	private static final int MAX_CELL_DISTANCE = 6;
	private static final int MAX_PREVIEW_DISTANCE = 8;
	private static final int MAX_PREVIEW_CELLS = 64;
	private static final int PROJ_RAIL = 0x8C3B82F6;
	private static final int PROJ_FENCE = 0x8C22C55E;
	private static final double PROJ_VISIBLE = 64.0;
	private static String dimension = "";
	private static Set<Long> forbidden = Set.of();
	private static Set<Long> soft = Set.of();
	private static boolean hasCornerA;
	private static int cornerACx;
	private static int cornerACz;

	private static boolean showForbidden = true;
	private static boolean projectionOn;
	private static ProjectionPayload projection;
	private static double lastReqX;
	private static double lastReqZ;
	private static long lastReqTime;
	private static String lastReqDim = "";

	private ClientWorldOverlay() {
	}

	public static void register() {
		NeoForge.EVENT_BUS.addListener(SubmitCustomGeometryEvent.class, ClientWorldOverlay::onSubmit);
		NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, ClientWorldOverlay::onClientTick);
	}

	public static boolean projectionOn() {
		return projectionOn;
	}

	/** Turns the forbidden / soft-avoid cell overlay in the world on/off (H key by default). */
	public static void toggleForbiddenDisplay() {
		showForbidden = !showForbidden;
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player != null) {
			minecraft.player.sendOverlayMessage(Component.literal(
					"TwinRail 禁行/软避让显示：" + (showForbidden ? "开" : "关") + "（H 键切换）"));
		}
	}

	public static boolean showForbidden() {
		return showForbidden;
	}

	/** Turns the build projection on/off and asks the server for the blocks around the player. */
	public static void toggleProjection() {
		projectionOn = !projectionOn;
		Minecraft minecraft = Minecraft.getInstance();
		if (projectionOn) {
			requestProjection(minecraft);
			if (minecraft.player != null) {
				minecraft.player.sendOverlayMessage(Component.literal("TwinRail 施工投影：开（只显示视距内的轨道与桥面护栏）"));
			}
		} else {
			projection = null;
			if (minecraft.player != null) {
				minecraft.player.sendOverlayMessage(Component.literal("TwinRail 施工投影：关"));
			}
		}
	}

	private static void requestProjection(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null) {
			return;
		}
		lastReqX = player.getX();
		lastReqZ = player.getZ();
		lastReqTime = minecraft.level.getGameTime();
		lastReqDim = minecraft.level.dimension().identifier().toString();
		ClientPacketDistributor.sendToServer(new MapActionPayload(MapActionPayload.PROJECTION, 0, 0));
	}

	private static void onClientTick(ClientTickEvent.Post event) {
		if (!projectionOn) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null) {
			return;
		}
		long now = minecraft.level.getGameTime();
		if (now - lastReqTime < 10) {
			return;
		}
		double dx = player.getX() - lastReqX;
		double dz = player.getZ() - lastReqZ;
		if (!lastReqDim.equals(minecraft.level.dimension().identifier().toString())
				|| dx * dx + dz * dz > 12 * 12) {
			requestProjection(minecraft);
		}
	}

	public static void acceptProjection(ProjectionPayload payload) {
		if (projectionOn) {
			projection = payload;
		}
	}

	public static void acceptState(String dim, int[] forbidCx, int[] forbidCz, int[] softCx, int[] softCz,
			boolean cornerASet, int acx, int acz) {
		Set<Long> cells = new HashSet<>();
		for (int i = 0; i < forbidCx.length && i < forbidCz.length; i++) {
			cells.add(RailStore.cellKey(forbidCx[i], forbidCz[i]));
		}
		Set<Long> softCells = new HashSet<>();
		for (int i = 0; i < softCx.length && i < softCz.length; i++) {
			softCells.add(RailStore.cellKey(softCx[i], softCz[i]));
		}
		dimension = dim == null ? "" : dim;
		forbidden = cells;
		soft = softCells;
		hasCornerA = cornerASet;
		cornerACx = acx;
		cornerACz = acz;
	}

	private static boolean hasProjection(ClientLevel level) {
		return projectionOn && projection != null && projection.x().length > 0
				&& dimension.equals(level.dimension().identifier().toString());
	}

	private static void onSubmit(SubmitCustomGeometryEvent event) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		if (level == null || !dimension.equals(level.dimension().identifier().toString())) {
			return;
		}
		boolean shown = hasProjection(level);
		boolean cells = showForbidden && (!forbidden.isEmpty() || !soft.isEmpty() || hasCornerA);
		if (!cells && !shown) {
			return;
		}
		Vec3 camera = event.getLevelRenderState().cameraRenderState.pos;
		int camCx = Math.floorDiv((int) Math.floor(camera.x), 16);
		int camCz = Math.floorDiv((int) Math.floor(camera.z), 16);
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		PoseStack pose = event.getPoseStack();
		SubmitNodeCollector collector = event.getSubmitNodeCollector();
		double height = level.getMaxY() + 1 - level.getMinY();
		if (shown) {
			drawProjection(collector, pose, camera, level);
		}
		if (!cells) {
			return;
		}
		drawCellFills(collector, pose, camera, level, camCx, camCz);
		for (long key : forbidden) {
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (Math.abs(cx - camCx) > MAX_CELL_DISTANCE || Math.abs(cz - camCz) > MAX_CELL_DISTANCE) {
				continue;
			}
			outline(pose, collector, level, camera, width, height, cx, cz, FORBIDDEN_RED);
		}
		for (long key : soft) {
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (Math.abs(cx - camCx) > MAX_CELL_DISTANCE || Math.abs(cz - camCz) > MAX_CELL_DISTANCE) {
				continue;
			}
			outline(pose, collector, level, camera, width, height, cx, cz, SOFT_YELLOW);
		}
		drawCornerAPreview(minecraft, pose, collector, level, camera, width, height, camCx, camCz);
	}

	/** Translucent columns for forbidden (red) and soft-avoid (yellow) cells near the camera. */
	private static void drawCellFills(SubmitNodeCollector collector, PoseStack pose, Vec3 camera, ClientLevel level,
			int camCx, int camCz) {
		if (forbidden.isEmpty() && soft.isEmpty()) {
			return;
		}
		double y0 = level.getMinY();
		double y1 = level.getMaxY() + 1;
		collector.submitCustomGeometry(pose, RenderTypes.debugFilledBox(), (p, vc) -> {
			for (long key : forbidden) {
				int cx = (int) (key >> 32);
				int cz = (int) key;
				if (Math.abs(cx - camCx) > MAX_CELL_DISTANCE || Math.abs(cz - camCz) > MAX_CELL_DISTANCE) {
					continue;
				}
				box(vc, p, cx * 16 - camera.x, y0 - camera.y, cz * 16 - camera.z, cx * 16 + 16 - camera.x,
						y1 - camera.y, cz * 16 + 16 - camera.z, FORBIDDEN_FILL);
			}
			for (long key : soft) {
				int cx = (int) (key >> 32);
				int cz = (int) key;
				if (Math.abs(cx - camCx) > MAX_CELL_DISTANCE || Math.abs(cz - camCz) > MAX_CELL_DISTANCE) {
					continue;
				}
				box(vc, p, cx * 16 - camera.x, y0 - camera.y, cz * 16 - camera.z, cx * 16 + 16 - camera.x,
						y1 - camera.y, cz * 16 + 16 - camera.z, SOFT_FILL);
			}
		});
	}

	/** Ghost blocks of the planned rails / bridge guardrails around the camera. */
	private static void drawProjection(SubmitNodeCollector collector, PoseStack pose, Vec3 camera, ClientLevel level) {
		ProjectionPayload data = projection;
		collector.submitCustomGeometry(pose, RenderTypes.debugFilledBox(), (p, vc) -> {
			for (int i = 0; i < data.x().length; i++) {
				double x = data.x()[i];
				double y = data.y()[i];
				double z = data.z()[i];
				double dx = x + 0.5 - camera.x;
				double dy = y + 0.5 - camera.y;
				double dz = z + 0.5 - camera.z;
				if (dx * dx + dy * dy + dz * dz > PROJ_VISIBLE * PROJ_VISIBLE) {
					continue;
				}
				int color = data.kind()[i] == 0 ? PROJ_RAIL : PROJ_FENCE;
				box(vc, p, x + 0.02 - camera.x, y + 0.02 - camera.y, z + 0.02 - camera.z, x + 0.98 - camera.x,
						y + 0.98 - camera.y, z + 0.98 - camera.z, color);
			}
		});
	}

	/** Emits a translucent box (all six faces, both windings so it shows from inside and outside). */
	private static void box(VertexConsumer vc, PoseStack.Pose p, double x0, double y0, double z0, double x1,
			double y1, double z1, int color) {
		// bottom / top
		quad(vc, p, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, color);
		quad(vc, p, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, color);
		// north / south
		quad(vc, p, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0, color);
		quad(vc, p, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, color);
		// west / east
		quad(vc, p, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, color);
		quad(vc, p, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1, color);
	}

	/** One quad emitted in both windings. */
	private static void quad(VertexConsumer vc, PoseStack.Pose p, double ax, double ay, double az, double bx,
			double by, double bz, double cx, double cy, double cz, double dx, double dy, double dz, int color) {
		vc.addVertex(p, (float) ax, (float) ay, (float) az).setColor(color);
		vc.addVertex(p, (float) bx, (float) by, (float) bz).setColor(color);
		vc.addVertex(p, (float) cx, (float) cy, (float) cz).setColor(color);
		vc.addVertex(p, (float) dx, (float) dy, (float) dz).setColor(color);
		vc.addVertex(p, (float) dx, (float) dy, (float) dz).setColor(color);
		vc.addVertex(p, (float) cx, (float) cy, (float) cz).setColor(color);
		vc.addVertex(p, (float) bx, (float) by, (float) bz).setColor(color);
		vc.addVertex(p, (float) ax, (float) ay, (float) az).setColor(color);
	}

	/** While holding the map item after picking corner A, outlines the cells between A and the aimed cell. */
	private static void drawCornerAPreview(Minecraft minecraft, PoseStack pose, SubmitNodeCollector collector,
			ClientLevel level, Vec3 camera, float width, double height, int camCx, int camCz) {
		if (!hasCornerA || minecraft.player == null) {
			return;
		}
		LocalPlayer player = minecraft.player;
		boolean holdsMap = player.getMainHandItem().getItem() == net.twinrail.TwinRail.RAIL_MAP.get()
				|| player.getOffhandItem().getItem() == net.twinrail.TwinRail.RAIL_MAP.get();
		boolean holdsPlanner = player.getMainHandItem().getItem() == net.twinrail.TwinRail.PLANNER.get()
				|| player.getOffhandItem().getItem() == net.twinrail.TwinRail.PLANNER.get();
		if (!holdsMap && !holdsPlanner) {
			return;
		}
		if (!(minecraft.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return;
		}
		BlockPos pos = hit.getBlockPos();
		int tx = Math.floorDiv(pos.getX(), 16);
		int tz = Math.floorDiv(pos.getZ(), 16);
		int x0 = Math.min(cornerACx, tx);
		int x1 = Math.max(cornerACx, tx);
		int z0 = Math.min(cornerACz, tz);
		int z1 = Math.max(cornerACz, tz);
		// Large rectangles only outline their border cells so the preview stays light.
		boolean borderOnly = (long) (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_PREVIEW_CELLS;
		for (int cx = x0; cx <= x1; cx++) {
			for (int cz = z0; cz <= z1; cz++) {
				if (borderOnly && cx != x0 && cx != x1 && cz != z0 && cz != z1) {
					continue;
				}
				if (Math.abs(cx - camCx) > MAX_PREVIEW_DISTANCE || Math.abs(cz - camCz) > MAX_PREVIEW_DISTANCE) {
					continue;
				}
				outline(pose, collector, level, camera, width, height, cx, cz, PREVIEW_ORANGE);
			}
		}
	}

	private static void outline(PoseStack pose, SubmitNodeCollector collector, ClientLevel level, Vec3 camera,
			float width, double height, int cx, int cz, int color) {
		pose.pushPose();
		pose.translate(cx * 16.0 - camera.x, level.getMinY() - camera.y, cz * 16.0 - camera.z);
		collector.submitShapeOutline(pose, Shapes.create(new AABB(0.0, 0.0, 0.0, 16.0, height, 16.0)),
				RenderTypes.lines(), color, width, false);
		pose.popPose();
	}
}
