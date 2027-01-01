package net.mintbound.client;

import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.registries.DependentDeferredRegister;
import net.mintbound.MintboundAlchemy;
import net.mintbound.menu.DissolverMenu;
import net.mintbound.menu.ReconstructorMenu;

/** 仅客户端：把两个 MenuType 绑定到对应的 Screen。 */
public final class MintboundClient {
	private MintboundClient() {
	}

	public static void init(IEventBus modBus) {
		DependentDeferredRegister.MenuScreen screens = DependentDeferredRegister.createMenuScreens(MintboundAlchemy.MOD_ID);
		screens.registerScreen(MintboundAlchemy.DISSOLVER_MENU, DissolverScreen::new);
		screens.registerScreen(MintboundAlchemy.RECONSTRUCTOR_MENU, ReconstructorScreen::new);
		screens.register(modBus);
	}
}
