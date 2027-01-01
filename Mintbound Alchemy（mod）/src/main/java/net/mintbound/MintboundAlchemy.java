package net.mintbound;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.mintbound.block.DissolverBlock;
import net.mintbound.block.MintTableBlock;
import net.mintbound.block.ReconstructorBlock;
import net.mintbound.command.MintCommands;
import net.mintbound.econ.Economy;

@Mod(MintboundAlchemy.MOD_ID)
public final class MintboundAlchemy {
	public static final String MOD_ID = "mintbound";

	public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
	public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);

	public static final DeferredItem<Item> COPPER_COIN = ITEMS.registerItem("copper_coin", Item::new,
			() -> new Item.Properties().stacksTo(64));
	public static final DeferredItem<Item> IRON_COIN = ITEMS.registerItem("iron_coin", Item::new,
			() -> new Item.Properties().stacksTo(64));
	public static final DeferredItem<Item> DIAMOND_COIN = ITEMS.registerItem("diamond_coin", Item::new,
			() -> new Item.Properties().stacksTo(64));

	public static final DeferredBlock<MintTableBlock> MINT_TABLE = BLOCKS.registerBlock("mint_table",
			MintTableBlock::new,
			() -> BlockBehaviour.Properties.of().strength(2.0f, 6.0f).sound(BlockSoundSets.STONE));
	public static final DeferredBlock<DissolverBlock> DISSOLVER = BLOCKS.registerBlock("dissolver",
			DissolverBlock::new,
			() -> BlockBehaviour.Properties.of().strength(2.0f, 6.0f).sound(BlockSoundSets.STONE));
	public static final DeferredBlock<ReconstructorBlock> RECONSTRUCTOR = BLOCKS.registerBlock("reconstructor",
			ReconstructorBlock::new,
			() -> BlockBehaviour.Properties.of().strength(2.0f, 6.0f).sound(BlockSoundSets.STONE));

	public static final DeferredItem<BlockItem> MINT_TABLE_ITEM = ITEMS.registerSimpleBlockItem("mint_table", MINT_TABLE);
	public static final DeferredItem<BlockItem> DISSOLVER_ITEM = ITEMS.registerSimpleBlockItem("dissolver", DISSOLVER);
	public static final DeferredItem<BlockItem> RECONSTRUCTOR_ITEM = ITEMS.registerSimpleBlockItem("reconstructor", RECONSTRUCTOR);

	private static final ResourceKey<CreativeModeTab> TOOLS_TAB = ResourceKey.create(
			Registries.CREATIVE_MODE_TAB, Identifier.withDefaultNamespace("tools_and_utilities"));

	public MintboundAlchemy(IEventBus modBus, ModContainer container) {
		ITEMS.register(modBus);
		BLOCKS.register(modBus);
		modBus.addListener(BuildCreativeModeTabContentsEvent.class, event -> {
			if (event.getTabKey().equals(TOOLS_TAB)) {
				event.accept(COPPER_COIN);
				event.accept(IRON_COIN);
				event.accept(DIAMOND_COIN);
				event.accept(MINT_TABLE_ITEM);
				event.accept(DISSOLVER_ITEM);
				event.accept(RECONSTRUCTOR_ITEM);
			}
		});
		IEventBus bus = NeoForge.EVENT_BUS;
		bus.addListener(RegisterCommandsEvent.class, event -> MintCommands.register(event.getDispatcher()));
		bus.addListener(ServerAboutToStartEvent.class, event -> Economy.load(event.getServer()));
	}
}
