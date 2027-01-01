package net.twinrail.client;

import java.util.HashSet;
import java.util.Set;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.twinrail.TwinRail;
import net.twinrail.data.RailStore;

/**
 * Client-side world overlay: draws the active line's forbidden cells as red chunk-column outlines, plus an orange
 * preview of the rectangle being picked with the map item (sneak+left-click corner A, then aim at corner B).
 */
public final class ClientWorldOverlay {
	private static final int FORBIDDEN_RED = 0xFFFF3B3B;
	private static final int PREVIEW_ORANGE = 0xFFFFB020;
	private static final int MAX_CELL_DISTANCE = 6;
	private static final int MAX_PREVIEW_DISTANCE = 8;
	private static final int MAX_PREVIEW_CELLS = 64;
	private static String dimension = "";
	private static Set<Long> forbidden = Set.of();
	private static boolean hasCornerA;
	private static int cornerACx;
	private static int cornerACz;

	private ClientWorldOverlay() {
	}

	public static void register() {
		NeoForge.EVENT_BUS.addListener(SubmitCustomGeometryEvent.class, ClientWorldOverlay::onSubmit);
	}

	public static void acceptState(String dim, int[] cx, int[] cz, boolean cornerASet, int acx, int acz) {
		Set<Long> cells = new HashSet<>();
		for (int i = 0; i < cx.length && i < cz.length; i++) {
			cells.add(RailStore.cellKey(cx[i], cz[i]));
		}
		dimension = dim == null ? "" : dim;
		forbidden = cells;
		hasCornerA = cornerASet;
		cornerACx = acx;
		cornerACz = acz;
	}

	private static void onSubmit(SubmitCustomGeometryEvent event) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		if (level == null || !dimension.equals(level.dimension().identifier().toString())) {
			return;
		}
		if (forbidden.isEmpty() && !hasCornerA) {
			return;
		}
		Vec3 camera = event.getLevelRenderState().cameraRenderState.pos;
		int camCx = Math.floorDiv((int) Math.floor(camera.x), 16);
		int camCz = Math.floorDiv((int) Math.floor(camera.z), 16);
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		PoseStack pose = event.getPoseStack();
		SubmitNodeCollector collector = event.getSubmitNodeCollector();
		double height = level.getMaxY() + 1 - level.getMinY();
		for (long key : forbidden) {
			int cx = (int) (key >> 32);
			int cz = (int) key;
			if (Math.abs(cx - camCx) > MAX_CELL_DISTANCE || Math.abs(cz - camCz) > MAX_CELL_DISTANCE) {
				continue;
			}
			outline(pose, collector, level, camera, width, height, cx, cz, FORBIDDEN_RED);
		}
		drawCornerAPreview(minecraft, pose, collector, level, camera, width, height, camCx, camCz);
	}

	/** While holding the map item after picking corner A, outlines the cells between A and the aimed cell. */
	private static void drawCornerAPreview(Minecraft minecraft, PoseStack pose, SubmitNodeCollector collector,
			ClientLevel level, Vec3 camera, float width, double height, int camCx, int camCz) {
		if (!hasCornerA || minecraft.player == null) {
			return;
		}
		LocalPlayer player = minecraft.player;
		if (player.getMainHandItem().getItem() != TwinRail.RAIL_MAP.get()
				&& player.getOffhandItem().getItem() != TwinRail.RAIL_MAP.get()) {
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
