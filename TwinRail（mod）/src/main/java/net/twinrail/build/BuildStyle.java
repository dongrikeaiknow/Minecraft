package net.twinrail.build;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.twinrail.data.RailStore;

/**
 * The four customizable bridge/highway components of a line: the bed under the rails (地基), the guardrail
 * fences (两侧护栏), the lamps above (上方灯) and the support pillars below (下方柱子). An empty id means the
 * built-in default: stone bricks (with cracked/mossy variation), spruce fence, copper lantern, stone bricks.
 */
public final class BuildStyle {
	private static final BlockState DEFAULT_LANTERN = Blocks.COPPER_LANTERN.weathering().unaffected().defaultBlockState();

	public static final BuildStyle DEFAULT = new BuildStyle("", "", "", "");

	public final String baseId;
	public final String fenceId;
	public final String lampId;
	public final String pillarId;
	public final BlockState base;
	public final BlockState fence;
	public final BlockState lamp;
	public final BlockState pillar;
	public final boolean baseStoneBricks;
	public final boolean pillarStoneBricks;

	private BuildStyle(String baseId, String fenceId, String lampId, String pillarId) {
		this.baseId = baseId == null ? "" : baseId;
		this.fenceId = fenceId == null ? "" : fenceId;
		this.lampId = lampId == null ? "" : lampId;
		this.pillarId = pillarId == null ? "" : pillarId;
		this.base = resolve(this.baseId, null);
		this.fence = resolve(this.fenceId, Blocks.SPRUCE_FENCE.defaultBlockState());
		this.lamp = resolve(this.lampId, DEFAULT_LANTERN);
		this.pillar = resolve(this.pillarId, null);
		this.baseStoneBricks = this.base == null;
		this.pillarStoneBricks = this.pillar == null;
	}

	public static BuildStyle from(RailStore.Style style) {
		if (style == null) {
			return DEFAULT;
		}
		return new BuildStyle(style.base, style.fence, style.lamp, style.pillar);
	}

	/** Resolves a block id; a blank id, malformed id or unknown block gives {@code fallback} (null = default). */
	private static BlockState resolve(String id, BlockState fallback) {
		if (id == null || id.isBlank()) {
			return fallback;
		}
		try {
			Block block = BuiltInRegistries.BLOCK.getValue(Identifier.parse(id.trim()));
			if (block == null || block == Blocks.AIR) {
				return fallback;
			}
			BlockState state = block.defaultBlockState();
			if (state.isAir()) {
				return fallback;
			}
			return state;
		} catch (RuntimeException e) {
			return fallback;
		}
	}

	/** Normalizes a user-entered block id ("stone_bricks" -> "minecraft:stone_bricks"); null when unusable. */
	public static String normalizeId(String raw) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		String text = raw.trim().toLowerCase();
		if (!text.contains(":")) {
			text = "minecraft:" + text;
		}
		try {
			Identifier id = Identifier.parse(text);
			Block block = BuiltInRegistries.BLOCK.getValue(id);
			if (block == null || block == Blocks.AIR || block.defaultBlockState().isAir()) {
				return null;
			}
			return id.toString();
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** True when this block is one of the four configured components (so a rebuild may replace it). */
	public boolean matchesBlock(Block block) {
		if (block == null) {
			return false;
		}
		// base/pillar stay null for the built-in default (stone bricks), which OWN_MATERIALS covers.
		return (base != null && block == base.getBlock()) || (fence != null && block == fence.getBlock())
				|| (lamp != null && block == lamp.getBlock()) || (pillar != null && block == pillar.getBlock());
	}
}
