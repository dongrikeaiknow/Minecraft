package net.twinrail.client;

import java.util.HashSet;
import java.util.Set;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.twinrail.data.RailStore;

/** Draws the active line's forbidden cells as red chunk-column outlines in the world (client only). */
public final class ClientWorldOverlay {
	private static final int RED = 0xFFFF3B3B;
	private static final int MAX_CELL_DISTANCE = 6;
	private static String dimension = "";
	private static Set<Long> forbidden = Set.of();

	private ClientWorldOverlay() {
	}

	public static void register() {
		NeoForge.EVENT_BUS.addListener(SubmitCustomGeometryEvent.class, ClientWorldOverlay::onSubmit);
	}

	public static void acceptForbidden(String dim, int[] cx, int[] cz) {
		if (cx.length == 0) {
			dimension = "";
			forbidden = Set.of();
			return;
		}
		Set<Long> cells = new HashSet<>();
		for (int i = 0; i < cx.length && i < cz.length; i++) {
			cells.add(RailStore.cellKey(cx[i], cz[i]));
		}
		dimension = dim == null ? "" : dim;
		forbidden = cells;
	}

	private static void onSubmit(SubmitCustomGeometryEvent event) {
		if (forbidden.isEmpty()) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		if (level == null || !dimension.equals(level.dimension().identifier().toString())) {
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
			double x0 = cx * 16.0 - camera.x;
			double y0 = level.getMinY() - camera.y;
			double z0 = cz * 16.0 - camera.z;
			pose.pushPose();
			pose.translate(x0, y0, z0);
			collector.submitShapeOutline(pose, Shapes.create(new AABB(0.0, 0.0, 0.0, 16.0, height, 16.0)),
					RenderTypes.lines(), RED, width, false);
			pose.popPose();
		}
	}
}
