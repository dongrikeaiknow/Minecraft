package net.twinrail.build;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.twinrail.plan.LinePlan;

/**
 * Counts the materials a planned line will need (a dry-run of the builder against the real world, without
 * writing anything) and handles the stock in registered material boxes plus the player's inventory.
 */
public final class MaterialAudit {
	private MaterialAudit() {
	}

	/** Unique chunk coordinates touched by the plan, in the same order the builder uses. */
	public static List<int[]> chunksOf(LinePlan plan) {
		List<int[]> chunks = new ArrayList<>();
		java.util.Set<Long> seen = new java.util.HashSet<>();
		for (List<LinePlan.TrackBlock> track : List.of(plan.forward, plan.reverse)) {
			for (LinePlan.TrackBlock b : track) {
				int cx = b.x >> 4;
				int cz = b.z >> 4;
				if (seen.add(BlockPos.asLong(cx, 0, cz))) {
					chunks.add(new int[] { cx, cz });
				}
			}
		}
		return chunks;
	}

	/**
	 * Dry-runs {@link Builder#buildChunk} for the chunks from {@code fromIndex} on and counts the final non-air
	 * blocks that differ from what is already in the world. The world is only read, never modified.
	 */
	public static Map<Item, Integer> count(ServerLevel level, LinePlan plan, String lineName, List<int[]> switches,
			List<int[]> chunks, int fromIndex, net.twinrail.data.RailStore.Style style) {
		Map<Item, Integer> need = new LinkedHashMap<>();
		if (chunks.isEmpty() || fromIndex >= chunks.size()) {
			return need;
		}
		Builder.setStyle(BuildStyle.from(style));
		Builder.setRailKeys(plan.railKeys());
		Builder.setupSwitches(plan, switches);
		Builder.setupMilestones(plan, lineName);
		Builder.setupFences(plan);
		Map<Long, BlockState> overlay = new HashMap<>();
		for (int ci = Math.max(0, fromIndex); ci < chunks.size(); ci++) {
			int[] c = chunks.get(ci);
			try {
				level.getChunk(c[0], c[1], ChunkStatus.FULL, true);
				Builder.buildChunk(level, plan, plan.railKeys(), c[0], c[1], new CountingSink(c[0], c[1], overlay));
			} catch (RuntimeException e) {
				System.err.println("[twinrail] 材料试算跳过区块 " + c[0] + "," + c[1] + ": " + e);
			}
		}
		return tally(level, overlay);
	}

	/**
	 * Dry-runs one chunk right before it is built, using the builder setup already in place (the world already
	 * contains the chunks built before it), and returns the blocks this chunk will place.
	 */
	public static Map<Item, Integer> countChunk(ServerLevel level, LinePlan plan, BuildStyle style, int cx, int cz) {
		Map<Long, BlockState> overlay = new HashMap<>();
		Builder.setStyle(style);
		try {
			Builder.buildChunk(level, plan, plan.railKeys(), cx, cz, new CountingSink(cx, cz, overlay));
		} catch (RuntimeException e) {
			System.err.println("[twinrail] 材料试算跳过区块 " + cx + "," + cz + ": " + e);
		}
		return tally(level, overlay);
	}

	private static Map<Item, Integer> tally(ServerLevel level, Map<Long, BlockState> overlay) {
		Map<Item, Integer> need = new LinkedHashMap<>();
		for (Map.Entry<Long, BlockState> entry : overlay.entrySet()) {
			BlockState state = entry.getValue();
			if (state.isAir()) {
				continue;
			}
			BlockPos pos = BlockPos.of(entry.getKey());
			if (state.equals(level.getBlockState(pos))) {
				continue; // already there: costs nothing
			}
			Item item = state.getBlock().asItem();
			if (item == Items.AIR) {
				continue;
			}
			need.merge(item, 1, Integer::sum);
		}
		List<Map.Entry<Item, Integer>> sorted = new ArrayList<>(need.entrySet());
		sorted.sort(Comparator.<Map.Entry<Item, Integer>>comparingInt(Map.Entry::getValue).reversed());
		Map<Item, Integer> ordered = new LinkedHashMap<>();
		for (Map.Entry<Item, Integer> e : sorted) {
			ordered.put(e.getKey(), e.getValue());
		}
		return ordered;
	}

	private static final class CountingSink implements Builder.Sink {
		private final int cx;
		private final int cz;
		private final Map<Long, BlockState> overlay;

		CountingSink(int cx, int cz, Map<Long, BlockState> overlay) {
			this.cx = cx;
			this.cz = cz;
			this.overlay = overlay;
		}

		@Override
		public boolean inChunk(int x, int z) {
			return (x >> 4) == cx && (z >> 4) == cz;
		}

		@Override
		public void set(int x, int y, int z, BlockState state) {
			if (inChunk(x, z)) {
				overlay.put(BlockPos.asLong(x, y, z), state);
			}
		}
	}

	// ---- material boxes ----

	public static String posText(BlockPos pos) {
		return pos.getX() + "," + pos.getY() + "," + pos.getZ();
	}

	/** Parses "x,y,z"; returns null when malformed. */
	public static BlockPos parsePos(String text) {
		if (text == null) {
			return null;
		}
		String[] parts = text.split(",");
		if (parts.length != 3) {
			return null;
		}
		try {
			return new BlockPos(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
					Integer.parseInt(parts[2].trim()));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static Container containerAt(ServerLevel level, String text) {
		BlockPos pos = parsePos(text);
		if (pos == null || !level.isLoaded(pos)) {
			return null;
		}
		BlockEntity be = level.getBlockEntity(pos);
		return be instanceof Container container ? container : null;
	}

	/** Total content of all registered material boxes. */
	public static Map<Item, Integer> countBoxes(ServerLevel level, List<String> boxes) {
		Map<Item, Integer> counts = new LinkedHashMap<>();
		if (boxes == null) {
			return counts;
		}
		for (String text : boxes) {
			Container container = containerAt(level, text);
			if (container == null) {
				continue;
			}
			for (int i = 0; i < container.getContainerSize(); i++) {
				ItemStack stack = container.getItem(i);
				if (!stack.isEmpty()) {
					counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
				}
			}
		}
		return counts;
	}

	/** Total content of the player's inventory. */
	public static Map<Item, Integer> countInventory(ServerPlayer player) {
		Map<Item, Integer> counts = new LinkedHashMap<>();
		if (player == null) {
			return counts;
		}
		Container inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (!stack.isEmpty()) {
				counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		return counts;
	}

	/**
	 * Takes the needed items: material boxes first, then the player's inventory. Callers must make sure the stock
	 * is enough beforehand (see {@link #describe}).
	 */
	public static void take(ServerLevel level, ServerPlayer player, List<String> boxes, Map<Item, Integer> need) {
		for (Map.Entry<Item, Integer> entry : need.entrySet()) {
			int remaining = entry.getValue();
			if (remaining <= 0) {
				continue;
			}
			if (boxes != null) {
				for (String text : boxes) {
					if (remaining <= 0) {
						break;
					}
					Container container = containerAt(level, text);
					if (container == null) {
						continue;
					}
					boolean changed = false;
					for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
						ItemStack stack = container.getItem(i);
						if (stack.isEmpty() || stack.getItem() != entry.getKey()) {
							continue;
						}
						int n = Math.min(remaining, stack.getCount());
						container.removeItem(i, n);
						remaining -= n;
						changed = true;
					}
					if (changed) {
						container.setChanged();
					}
				}
			}
			if (remaining > 0 && player != null) {
				Container inventory = player.getInventory();
				for (int i = 0; i < inventory.getContainerSize() && remaining > 0; i++) {
					ItemStack stack = inventory.getItem(i);
					if (stack.isEmpty() || stack.getItem() != entry.getKey()) {
						continue;
					}
					int n = Math.min(remaining, stack.getCount());
					inventory.removeItem(i, n);
					remaining -= n;
				}
				player.containerMenu.broadcastChanges();
			}
		}
	}

	/** Human-readable list: need / box stock / backpack stock / missing, only for items that are missing. */
	public static String missingText(Map<Item, Integer> need, Map<Item, Integer> boxes, Map<Item, Integer> inv) {
		StringBuilder text = new StringBuilder();
		for (Map.Entry<Item, Integer> entry : need.entrySet()) {
			Item item = entry.getKey();
			int required = entry.getValue();
			int have = boxes.getOrDefault(item, 0) + inv.getOrDefault(item, 0);
			if (have >= required) {
				continue;
			}
			if (text.length() > 0) {
				text.append("、");
			}
			text.append(itemName(item)).append(" 缺 ").append(required - have).append("（需 ").append(required)
					.append("，箱 ").append(boxes.getOrDefault(item, 0)).append(" / 包 ")
					.append(inv.getOrDefault(item, 0)).append("）");
		}
		return text.toString();
	}

	/** Full material report: every needed item with need / box / backpack / missing. */
	public static String reportText(Map<Item, Integer> need, Map<Item, Integer> boxes, Map<Item, Integer> inv) {
		if (need.isEmpty()) {
			return "材料清单：没有需要新放置的方块（可能都已经铺好了）";
		}
		StringBuilder text = new StringBuilder("材料清单：");
		boolean first = true;
		int lines = 0;
		for (Map.Entry<Item, Integer> entry : need.entrySet()) {
			Item item = entry.getKey();
			int required = entry.getValue();
			int box = boxes.getOrDefault(item, 0);
			int bag = inv.getOrDefault(item, 0);
			int missing = Math.max(0, required - box - bag);
			if (!first) {
				text.append("；");
			}
			first = false;
			text.append(itemName(item)).append(" ").append(required).append("（箱 ").append(box).append(" / 包 ")
					.append(bag);
			if (missing > 0) {
				text.append(" / 缺 ").append(missing);
			}
			text.append("）");
			lines++;
			if (lines >= 12) {
				int more = need.size() - lines;
				if (more > 0) {
					text.append("……共 ").append(need.size()).append(" 种");
				}
				break;
			}
		}
		return text.toString();
	}

	public static String itemName(Item item) {
		return new ItemStack(item).getHoverName().getString();
	}
}
