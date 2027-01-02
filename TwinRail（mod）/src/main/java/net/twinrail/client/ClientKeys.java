package net.twinrail.client;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyMapping;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Client key bindings: H toggles the forbidden / soft-avoid cell overlay in the world. */
public final class ClientKeys {
	public static final KeyMapping TOGGLE_FORBIDDEN = new KeyMapping("key.twinrail.toggle_forbidden",
			InputConstants.KEY_H, KeyMapping.Category.MISC);

	private ClientKeys() {
	}

	public static void register(IEventBus modBus) {
		modBus.addListener(RegisterKeyMappingsEvent.class, event -> event.register(TOGGLE_FORBIDDEN));
		NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> {
			while (TOGGLE_FORBIDDEN.consumeClick()) {
				ClientWorldOverlay.toggleForbiddenDisplay();
			}
		});
	}
}
