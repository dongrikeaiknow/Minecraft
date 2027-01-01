package net.twinrail;

import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.twinrail.build.BuildService;
import net.twinrail.command.RailCommands;
import net.twinrail.data.RailStore;

@Mod(TwinRail.MOD_ID)
public final class TwinRail {
	public static final String MOD_ID = "twinrail";

	private static RailStore.State state;

	public TwinRail(IEventBus modBus, ModContainer container) {
		IEventBus bus = NeoForge.EVENT_BUS;
		bus.addListener(RegisterCommandsEvent.class, event -> RailCommands.register(event.getDispatcher()));
		bus.addListener(ServerAboutToStartEvent.class, event -> {
			state = RailStore.load(event.getServer());
			BuildService.reset();
		});
		bus.addListener(ServerStoppingEvent.class, event -> {
			BuildService.shutdown(event.getServer());
			if (state != null) {
				RailStore.save(event.getServer(), state);
			}
		});
		bus.addListener(ServerTickEvent.Post.class, event -> BuildService.tick(event.getServer()));
	}

	public static RailStore.State state(MinecraftServer server) {
		if (state == null) {
			state = RailStore.load(server);
		}
		return state;
	}
}
