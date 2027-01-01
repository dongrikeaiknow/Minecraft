package net.mintbound;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.attachment.AttachmentSyncHandler;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.attachment.IAttachmentHolder;
import net.neoforged.neoforge.attachment.IAttachmentSerializer;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.mintbound.block.DissolverBlock;
import net.mintbound.block.ReconstructorBlock;
import net.mintbound.command.MintCommands;
import net.mintbound.econ.Economy;
import net.mintbound.menu.DissolverMenu;
import net.mintbound.menu.ReconstructorMenu;
import net.mintbound.net.BuyPayload;
import net.mintbound.net.DissolvePayload;
import net.mintbound.net.PriceListPayload;

@Mod(MintboundAlchemy.MOD_ID)
public final class MintboundAlchemy {
	public static final String MOD_ID = "mintbound";

	public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
	public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);
	public static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, MOD_ID);
	public static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
			DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, MOD_ID);

	/**
	 * 玩家零头余额：不足 1 铜锭的毫铜余数（0..999，1 铜锭 = 1000 毫铜）。
	 * 买东西时按实际价格扣款，整铜锭部分从背包实体货币扣，余数记在这里；死亡不丢、登录同步到客户端用于显示。
	 */
	public static final DeferredHolder<AttachmentType<?>, AttachmentType<Integer>> FRACTION_MILLI =
			ATTACHMENTS.register("fraction_milli", () -> AttachmentType.<Integer>builder((java.util.function.Supplier<Integer>) () -> 0)
					.serialize(new IAttachmentSerializer<Integer>() {
						@Override
						public Integer read(IAttachmentHolder holder, ValueInput input) {
							return input.getIntOr("milli", 0);
						}

						@Override
						public boolean write(Integer value, ValueOutput output) {
							output.putInt("milli", value);
							return true;
						}
					})
					.sync(new AttachmentSyncHandler<Integer>() {
						@Override
						public void write(RegistryFriendlyByteBuf buf, Integer value, boolean initialSync) {
							buf.writeVarInt(value);
						}

						@Override
						public Integer read(IAttachmentHolder holder, RegistryFriendlyByteBuf buf, Integer previous) {
							return buf.readVarInt();
						}
					})
					.copyOnDeath()
					.build());

	public static final DeferredBlock<DissolverBlock> DISSOLVER = BLOCKS.registerBlock("dissolver",
			DissolverBlock::new,
			() -> BlockBehaviour.Properties.of().strength(2.0f, 6.0f).sound(BlockSoundSets.STONE));
	public static final DeferredBlock<ReconstructorBlock> RECONSTRUCTOR = BLOCKS.registerBlock("reconstructor",
			ReconstructorBlock::new,
			() -> BlockBehaviour.Properties.of().strength(2.0f, 6.0f).sound(BlockSoundSets.STONE));

	public static final DeferredItem<BlockItem> DISSOLVER_ITEM = ITEMS.registerSimpleBlockItem("dissolver", DISSOLVER);
	public static final DeferredItem<BlockItem> RECONSTRUCTOR_ITEM = ITEMS.registerSimpleBlockItem("reconstructor", RECONSTRUCTOR);

	public static final DeferredHolder<MenuType<?>, MenuType<DissolverMenu>> DISSOLVER_MENU =
			MENUS.register("dissolver", () -> IMenuTypeExtension.create(
					(int id, net.minecraft.world.entity.player.Inventory inv, net.minecraft.network.RegistryFriendlyByteBuf buf) ->
							new DissolverMenu(id, inv)));
	public static final DeferredHolder<MenuType<?>, MenuType<ReconstructorMenu>> RECONSTRUCTOR_MENU =
			MENUS.register("reconstructor", () -> IMenuTypeExtension.create(
					(int id, net.minecraft.world.entity.player.Inventory inv, net.minecraft.network.RegistryFriendlyByteBuf buf) ->
							new ReconstructorMenu(id, inv)));

	private static final ResourceKey<CreativeModeTab> TOOLS_TAB = ResourceKey.create(
			Registries.CREATIVE_MODE_TAB, Identifier.withDefaultNamespace("tools_and_utilities"));

	public MintboundAlchemy(IEventBus modBus, ModContainer container) {
		ITEMS.register(modBus);
		BLOCKS.register(modBus);
		MENUS.register(modBus);
		ATTACHMENTS.register(modBus);
		modBus.addListener(BuildCreativeModeTabContentsEvent.class, event -> {
			if (event.getTabKey().equals(TOOLS_TAB)) {
				event.accept(DISSOLVER_ITEM);
				event.accept(RECONSTRUCTOR_ITEM);
			}
		});
		modBus.addListener(RegisterPayloadHandlersEvent.class, event -> {
			PayloadRegistrar registrar = event.registrar("1");
			registrar.playToServer(DissolvePayload.TYPE, DissolvePayload.CODEC, DissolvePayload::handle);
			registrar.playToServer(BuyPayload.TYPE, BuyPayload.CODEC, BuyPayload::handle);
			registrar.playToClient(PriceListPayload.TYPE, PriceListPayload.CODEC, PriceListPayload::handle);
		});
		IEventBus bus = NeoForge.EVENT_BUS;
		bus.addListener(RegisterCommandsEvent.class, event -> MintCommands.register(event.getDispatcher()));
		bus.addListener(ServerAboutToStartEvent.class, event -> Economy.load(event.getServer()));
		bus.addListener(ServerStartedEvent.class, event -> Economy.computePrices(event.getServer()));
		if (FMLEnvironment.getDist() == net.neoforged.api.distmarker.Dist.CLIENT) {
			net.mintbound.client.MintboundClient.init(modBus);
		}
	}
}
