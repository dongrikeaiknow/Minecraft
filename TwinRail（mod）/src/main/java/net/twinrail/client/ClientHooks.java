package net.twinrail.client;

import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.twinrail.network.MapActionPayload;
import net.twinrail.network.MapStatePayload;
import net.twinrail.network.ProjectionPayload;

/** Client-only entry points, kept in their own class so the server never loads screen classes. */
public final class ClientHooks {
	private ClientHooks() {
	}

	public static void openMap() {
		Minecraft.getInstance().setScreenAndShow(new RailMapScreen());
		ClientPacketDistributor.sendToServer(new MapActionPayload(MapActionPayload.REFRESH, 0, 0));
	}

	public static void openOverview() {
		Minecraft.getInstance().setScreenAndShow(new RailOverviewScreen());
		ClientPacketDistributor.sendToServer(new MapActionPayload(MapActionPayload.REFRESH, 0, 0));
	}

	public static void acceptState(MapStatePayload payload) {
		ClientWorldOverlay.acceptState(payload.dimension(), payload.forbidCx(), payload.forbidCz(),
				payload.softCx(), payload.softCz(), payload.hasCornerA(), payload.cornerACx(), payload.cornerACz());
		RailMapScreen screen = RailMapScreen.current;
		if (screen != null) {
			screen.applyState(payload);
		}
		RailOverviewScreen overview = RailOverviewScreen.current;
		if (overview != null) {
			overview.applyState(payload);
		}
	}

	public static void acceptProjection(ProjectionPayload payload) {
		ClientWorldOverlay.acceptProjection(payload);
	}
}
