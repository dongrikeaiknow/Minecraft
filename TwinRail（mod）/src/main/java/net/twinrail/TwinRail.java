package net.twinrail;

import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.twinrail.build.BuildService;
import net.twinrail.command.RailCommands;
import net.twinrail.data.RailStore;
import net.twinrail.item.PlannerItem;
import net.twinrail.service.RailActions;

@Mod(TwinRail.MOD_ID)
public final class TwinRail {
	public static final String MOD_ID = "twinrail";

	public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
	public static final DeferredItem<PlannerItem> PLANNER = ITEMS.registerItem("planner", PlannerItem::new,
			() -> new Item.Properties().stacksTo(1));
	private static final ResourceKey<CreativeModeTab> TOOLS_TAB = ResourceKey.create(
			net.minecraft.core.registries.Registries.CREATIVE_MODE_TAB, Identifier.withDefaultNamespace("tools_and_utilities"));

	private static RailStore.State state;

	public TwinRail(IEventBus modBus, ModContainer container) {
		ITEMS.register(modBus);
		modBus.addListener(BuildCreativeModeTabContentsEvent.class, event -> {
			if (event.getTabKey().equals(TOOLS_TAB)) {
				event.accept(PLANNER);
			}
		});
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
		bus.addListener(PlayerInteractEvent.LeftClickBlock.class, event -> {
			if (!(event.getEntity() instanceof Player player) || !player.isCrouching()
					|| player.getMainHandItem().getItem() != PLANNER.get()) {
				return;
			}
			// Sneak + left click with the planner never breaks blocks; it undoes the last build.
			event.setCanceled(true);
			if (event.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START) {
				return;
			}
			if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
				PlannerItem.send(player, RailActions.undo(level.getServer(), level));
			}
		});
	}

	public static RailStore.State state(MinecraftServer server) {
		if (state == null) {
			state = RailStore.load(server);
		}
		return state;
	}
}
