package net.twinrail.client;

import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.twinrail.network.MapActionPayload;
import net.twinrail.network.MapStatePayload;

/** Client-only entry points, kept in their own class so the server never loads screen classes. */
public final class ClientHooks {
	private ClientHooks() {
	}

	public static void openMap() {
		Minecraft.getInstance().setScreenAndShow(new RailMapScreen());
		ClientPacketDistributor.sendToServer(new MapActionPayload(MapActionPayload.REFRESH, 0, 0));
	}

	public static void acceptState(MapStatePayload payload) {
		ClientWorldOverlay.acceptState(payload.dimension(), payload.forbidCx(), payload.forbidCz(),
				payload.hasCornerA(), payload.cornerACx(), payload.cornerACz());
		RailMapScreen screen = RailMapScreen.current;
		if (screen != null) {
			screen.applyState(payload);
		}
	}
}
