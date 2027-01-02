package net.twinrail;

import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.twinrail.build.BuildService;
import net.twinrail.command.RailCommands;
import net.twinrail.data.RailStore;
import net.twinrail.data.TerrainStore;
import net.twinrail.item.MatBoxItem;
import net.twinrail.item.PlannerItem;
import net.twinrail.item.RailOverviewMapItem;
import net.twinrail.item.RailMapItem;
import net.twinrail.network.LineRenamePayload;
import net.twinrail.network.MapActionPayload;
import net.twinrail.network.MapRectPayload;
import net.twinrail.network.MapStatePayload;
import net.twinrail.network.ProjectionPayload;
import net.twinrail.network.StylePayload;
import net.twinrail.service.RailActions;

@Mod(TwinRail.MOD_ID)
public final class TwinRail {
	public static final String MOD_ID = "twinrail";

	public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
	public static final DeferredItem<PlannerItem> PLANNER = ITEMS.registerItem("planner", PlannerItem::new,
			() -> new Item.Properties().stacksTo(1));
	public static final DeferredItem<RailMapItem> RAIL_MAP = ITEMS.registerItem("rail_map", RailMapItem::new,
			() -> new Item.Properties().stacksTo(1));
	public static final DeferredItem<RailOverviewMapItem> OVERVIEW_MAP = ITEMS.registerItem("overview_map",
			RailOverviewMapItem::new, () -> new Item.Properties().stacksTo(1));
	public static final DeferredItem<MatBoxItem> MATBOX = ITEMS.registerItem("matbox", MatBoxItem::new,
			() -> new Item.Properties().stacksTo(1));
	private static final ResourceKey<CreativeModeTab> TOOLS_TAB = ResourceKey.create(
			net.minecraft.core.registries.Registries.CREATIVE_MODE_TAB, Identifier.withDefaultNamespace("tools_and_utilities"));

	private static RailStore.State state;

	public TwinRail(IEventBus modBus, ModContainer container) {
		ITEMS.register(modBus);
		modBus.addListener(BuildCreativeModeTabContentsEvent.class, event -> {
			if (event.getTabKey().equals(TOOLS_TAB)) {
				event.accept(PLANNER);
				event.accept(RAIL_MAP);
				event.accept(OVERVIEW_MAP);
				event.accept(MATBOX);
			}
		});
		modBus.addListener(RegisterPayloadHandlersEvent.class, event -> {
			PayloadRegistrar registrar = event.registrar("1");
			registrar.playToServer(MapActionPayload.TYPE, MapActionPayload.CODEC, MapActionPayload::handle);
			registrar.playToServer(LineRenamePayload.TYPE, LineRenamePayload.CODEC, LineRenamePayload::handle);
			registrar.playToClient(MapStatePayload.TYPE, MapStatePayload.CODEC, MapStatePayload::handle);
			registrar.playToServer(StylePayload.TYPE, StylePayload.CODEC, StylePayload::handle);
			registrar.playToServer(MapRectPayload.TYPE, MapRectPayload.CODEC, MapRectPayload::handle);
			registrar.playToClient(ProjectionPayload.TYPE, ProjectionPayload.CODEC, ProjectionPayload::handle);
		});
		IEventBus bus = NeoForge.EVENT_BUS;
		bus.addListener(RegisterCommandsEvent.class, event -> RailCommands.register(event.getDispatcher()));
		bus.addListener(ServerAboutToStartEvent.class, event -> {
			state = RailStore.load(event.getServer());
			TerrainStore.load(event.getServer());
			// Lines drawn in pieces that touch end-to-end are one line: chain them when the world loads.
			if (RailActions.autoChain(state) > 0) {
				RailStore.save(event.getServer(), state);
			}
			BuildService.reset();
			RailActions.resetSession();
		});
		bus.addListener(ServerStoppingEvent.class, event -> {
			BuildService.shutdown(event.getServer());
			if (state != null) {
				RailStore.save(event.getServer(), state);
			}
			TerrainStore.save(event.getServer());
		});
		bus.addListener(ServerTickEvent.Post.class, event -> {
			BuildService.tick(event.getServer());
			TerrainStore.tick(event.getServer());
		});
		// Remember the surface color of every chunk the player explores (satellite map background).
		bus.addListener(ChunkEvent.Load.class, event -> {
			if (event.getLevel() instanceof ServerLevel level) {
				LevelChunk chunk = event.getChunk();
				TerrainStore.onChunkLoad(level, chunk);
			}
		});
		bus.addListener(PlayerEvent.PlayerLoggedInEvent.class, event -> {
			if (event.getEntity() instanceof ServerPlayer serverPlayer) {
				// Sync forbidden cells so the world overlay shows them right after joining.
				MapStatePayload.send(serverPlayer, "", true);
				BuildService.onPlayerJoin(serverPlayer);
			}
		});
		bus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, event -> {
			if (event.getEntity() instanceof ServerPlayer serverPlayer) {
				BuildService.onPlayerLeave(serverPlayer);
			}
		});
		if (FMLEnvironment.getDist() == net.neoforged.api.distmarker.Dist.CLIENT) {
			net.twinrail.client.ClientWorldOverlay.register();
			net.twinrail.client.ClientKeys.register(modBus);
		}
		bus.addListener(PlayerInteractEvent.LeftClickBlock.class, event -> {
			if (!(event.getEntity() instanceof Player player) || !player.isCrouching()) {
				return;
			}
			if (player.getMainHandItem().getItem() == PLANNER.get()) {
				// Sneak + left click with the planner never breaks blocks; it undoes the last build.
				event.setCanceled(true);
				if (event.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START) {
					return;
				}
				if (event.getLevel() instanceof ServerLevel level) {
					PlannerItem.send(player, RailActions.undo(level.getServer(), level));
				}
				return;
			}
			if (player.getMainHandItem().getItem() == RAIL_MAP.get()) {
				// Sneak + left click with the map picks corner A of a forbidden rectangle.
				event.setCanceled(true);
				if (event.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START) {
					return;
				}
				if (event.getLevel() instanceof ServerLevel level && player instanceof ServerPlayer serverPlayer) {
					RailActions.Result result = RailActions.rectCornerA(level.getServer(), level, player,
							event.getPos().getX(), event.getPos().getZ());
					PlannerItem.send(player, result);
					MapStatePayload.send(serverPlayer, result.message(), result.ok());
				}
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
