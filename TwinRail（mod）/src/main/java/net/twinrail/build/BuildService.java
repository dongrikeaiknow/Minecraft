package net.twinrail.build;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.BossEvent;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.twinrail.data.RailStore;
import net.twinrail.plan.LinePlan;

/** Runs one build at a time, a couple of chunks per tick, recording every change for /rail undo. */
public final class BuildService {
	private static final int CHUNKS_PER_TICK = 2;
	private static final int PROGRESS_INTERVAL = 40;

	private static final Set<Block> PROTECTED = Set.of(Blocks.CRAFTING_TABLE, Blocks.ENCHANTING_TABLE, Blocks.ANVIL,
			Blocks.GRINDSTONE, Blocks.LOOM, Blocks.STONECUTTER, Blocks.CARTOGRAPHY_TABLE, Blocks.FLETCHING_TABLE,
			Blocks.SMITHING_TABLE, Blocks.REDSTONE_WIRE, Blocks.REDSTONE_TORCH, Blocks.REDSTONE_WALL_TORCH,
			Blocks.REDSTONE_LAMP, Blocks.REPEATER, Blocks.COMPARATOR, Blocks.LEVER, Blocks.OBSERVER, Blocks.PISTON,
			Blocks.STICKY_PISTON, Blocks.DISPENSER, Blocks.DROPPER, Blocks.NOTE_BLOCK, Blocks.JUKEBOX, Blocks.TNT);

	/** Blocks this mod itself places: inside a chunk the line already built they may be replaced when re-laying. */
	private static final Set<Block> OWN_MATERIALS = Set.of(Blocks.STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS,
			Blocks.MOSSY_STONE_BRICKS, Blocks.RAIL, Blocks.POWERED_RAIL, Blocks.REDSTONE_TORCH, Blocks.SPRUCE_FENCE,
			Blocks.OAK_SIGN, Blocks.COPPER_LANTERN.weathering().unaffected());

	private static Job job;

	private BuildService() {
	}

	private static final class Job {
		final MinecraftServer server;
		final ServerLevel level;
		final RailStore.State state;
		final RailStore.LineData line;
		final LinePlan plan;
		final Set<Long> railKeys;
		final BuildStyle style;
		/** Chunks ("cx,cz" packed) the line had already built before this job: our own blocks may be re-laid there. */
		final Set<Long> owned = new HashSet<>();
		/** Chunks built by other lines: their structure blocks are never modified by this job. */
		final Set<Long> foreignChunks = new HashSet<>();
		/** Chunks this line built before a merge with another line: their blocks stay untouched. */
		final Set<Long> frozenChunks = new HashSet<>();
		/** Chunks of the newly appended part after a merge: the only frozen chunks that may still be built on. */
		final Set<Long> freshChunks = new HashSet<>();
		final List<BuildStyle> foreignStyles = new ArrayList<>();
		/** How many writes were skipped to keep other lines' built blocks untouched. */
		int protectedSkipped;
		final Snapshot snapshot = new Snapshot();
		final List<int[]> chunks = new ArrayList<>();
		ServerBossEvent boss;
		/** Player who ordered the build; null for console/creative. Used for taking materials chunk by chunk. */
		ServerPlayer actor;
		int index;
		int changed;
		int lastProgressTick;

		Job(MinecraftServer server, ServerLevel level, RailStore.State state, RailStore.LineData line, LinePlan plan) {
			this.server = server;
			this.level = level;
			this.state = state;
			this.line = line;
			this.plan = plan;
			this.railKeys = plan.railKeys();
			this.style = BuildStyle.from(line.style);
			addChunkCells(owned, line.built);
			addChunkCells(frozenChunks, line.frozen);
			addChunkCells(freshChunks, line.fresh);
			if (line.frozenStyles != null) {
				for (RailStore.Style s : line.frozenStyles) {
					foreignStyles.add(BuildStyle.from(s));
				}
			}
			if (!frozenChunks.isEmpty()) {
				foreignStyles.add(this.style);
			}
			String dimension = level.dimension().identifier().toString();
			for (RailStore.LineData other : state.lines) {
				if (other == line || other.built == null || other.built.isEmpty()) {
					continue;
				}
				if (!other.dimension.isEmpty() && !other.dimension.equals(dimension)) {
					continue;
				}
				addChunkCells(foreignChunks, other.built);
				foreignStyles.add(BuildStyle.from(other.style));
			}
		}

		/** True when the old block is this mod's own track structure inside a chunk the line already built. */
		boolean owns(int x, int y, int z, BlockState old) {
			return owned.contains(RailStore.cellKey(x >> 4, z >> 4))
					&& (OWN_MATERIALS.contains(old.getBlock()) || style.matchesBlock(old.getBlock()));
		}

		/** True when the old block belongs to another line's built structure and must not be changed. */
		boolean foreign(int x, int y, int z, BlockState old) {
			long cell = RailStore.cellKey(x >> 4, z >> 4);
			if (!foreignChunks.contains(cell) && !frozenChunks.contains(cell)) {
				return false;
			}
			Block block = old.getBlock();
			if (block == Blocks.AIR) {
				return false;
			}
			if (OWN_MATERIALS.contains(block) || old.is(BlockTags.RAILS) || old.is(BlockTags.FENCES)
					|| old.is(BlockTags.WALLS) || block instanceof FenceBlock || block instanceof WallBlock
					|| block instanceof IronBarsBlock || block instanceof LanternBlock
					|| old.is(BlockTags.STANDING_SIGNS) || old.is(BlockTags.WALL_SIGNS)) {
				return true;
			}
			for (BuildStyle other : foreignStyles) {
				if (other.matchesBlock(block)) {
					return true;
				}
			}
			return false;
		}
	}

	/** Parses "cx,cz" chunk entries into cell keys, skipping malformed ones. */
	private static void addChunkCells(Set<Long> out, List<String> cells) {
		if (cells == null) {
			return;
		}
		for (String text : cells) {
			int comma = text.indexOf(',');
			if (comma <= 0) {
				continue;
			}
			try {
				out.add(RailStore.cellKey(Integer.parseInt(text.substring(0, comma).trim()),
						Integer.parseInt(text.substring(comma + 1).trim())));
			} catch (NumberFormatException ignored) {
				// Skip malformed entries.
			}
		}
	}

	private static final class Protected extends RuntimeException {
		final BlockPos pos;
		final BlockState state;

		Protected(BlockPos pos, BlockState state) {
			super(null, null, false, false);
			this.pos = pos;
			this.state = state;
		}
	}

	public static boolean isRunning() {
		return job != null;
	}

	/** Progress text for /rail status, or null when idle. */
	public static String progress() {
		if (job == null) {
			return null;
		}
		return "施工中 " + job.index + "/" + job.chunks.size() + " 区块，已改动 " + job.changed + " 格";
	}

	public static void reset() {
		job = null;
	}

	/** Starts building; returns null on success or a message explaining why it could not start. */
	public static String start(MinecraftServer server, ServerLevel level, RailStore.State state,
			RailStore.LineData line, LinePlan plan) {
		return start(server, level, state, line, plan, null);
	}

	/** Starts building; a survival actor has to own the required materials (material boxes first, then backpack). */
	public static String start(MinecraftServer server, ServerLevel level, RailStore.State state,
			RailStore.LineData line, LinePlan plan, ServerPlayer actor) {
		if (job != null) {
			return "已经在施工了（/rail status 查看进度，/rail stop 停止）";
		}
		Job j = new Job(server, level, state, line, plan);
		if (!collectChunks(j)) {
			return "线路上没有可放置的方块";
		}
		String materialError = checkMaterials(level, line, plan, j.chunks, 0, actor);
		if (materialError != null) {
			return materialError;
		}
		j.actor = actor;
		j.snapshot.line = line.displayName();
		j.snapshot.lineCode = line.code == null ? "" : line.code;
		j.snapshot.dimension = level.dimension().identifier().toString();
		Snapshot.archiveExisting(server);
		line.buildIndex = 0;
		return begin(server, level, state, line, j, 0);
	}

	/** Continues a stopped build from the last finished chunk, reusing the existing backup. */
	public static String resume(MinecraftServer server, ServerLevel level, RailStore.State state,
			RailStore.LineData line, LinePlan plan) {
		return resume(server, level, state, line, plan, null);
	}

	public static String resume(MinecraftServer server, ServerLevel level, RailStore.State state,
			RailStore.LineData line, LinePlan plan, ServerPlayer actor) {
		if (job != null) {
			return "已经在施工了（/rail status 查看进度，/rail stop 停止）";
		}
		Snapshot snapshot = Snapshot.load(server);
		if (snapshot == null || snapshot.size() == 0) {
			return "找不到上次施工的备份，无法续建；请 /rail undo 或重新 /rail build";
		}
		String dimension = level.dimension().identifier().toString();
		if (!snapshot.dimension.isEmpty() && !snapshot.dimension.equals(dimension)) {
			return "备份在另一个维度，无法续建";
		}
		Job j = new Job(server, level, state, line, plan);
		j.snapshot.line = snapshot.line;
		j.snapshot.lineCode = snapshot.lineCode;
		j.snapshot.dimension = snapshot.dimension;
		j.snapshot.copyFrom(snapshot);
		if (!collectChunks(j)) {
			return "线路上没有可放置的方块";
		}
		int from = Math.max(0, Math.min(line.buildIndex, j.chunks.size()));
		String materialError = checkMaterials(level, line, plan, j.chunks, from, actor);
		if (materialError != null) {
			return materialError;
		}
		j.actor = actor;
		for (int i = 0; i < from; i++) {
			recordBuilt(line, j.chunks.get(i));
		}
		return begin(server, level, state, line, j, from);
	}

	/**
	 * Survival gate: counts the blocks still to be placed (dry-run from the given chunk index), compares them
	 * with the registered material boxes plus the player's backpack, and takes the items when everything is there.
	 * Creative players (or console actors) skip the check. Returns null when the build may start.
	 */
	private static String checkMaterials(ServerLevel level, RailStore.LineData line, LinePlan plan,
			List<int[]> chunks, int fromIndex, ServerPlayer actor) {
		if (actor == null || actor.hasInfiniteMaterials()) {
			return null;
		}
		if (line.materialBoxes == null) {
			line.materialBoxes = new ArrayList<>();
		}
		Map<Item, Integer> need = MaterialAudit.count(level, plan, line.displayName(), parseSwitches(line), chunks,
				fromIndex, line.style);
		if (need.isEmpty()) {
			return null;
		}
		Map<Item, Integer> boxes = MaterialAudit.countBoxes(level, line.materialBoxes);
		Map<Item, Integer> inventory = MaterialAudit.countInventory(actor);
		String missing = MaterialAudit.missingText(need, boxes, inventory);
		if (!missing.isEmpty()) {
			return "材料不足，还没开工：" + missing + "。补齐到背包或材料箱后再试（已登记材料箱 "
					+ line.materialBoxes.size() + " 个；/rail materials 可看完整清单）";
		}
		return null;
	}

	/**
	 * Pays for one chunk right before building it: counts what this chunk will place (dry-run), checks it against
	 * material boxes + the actor's backpack and takes the items. Returns an error message or null.
	 */
	private static String payForChunk(Job j, int cx, int cz) {
		if (j.actor == null || j.actor.hasInfiniteMaterials()) {
			return null;
		}
		Map<Item, Integer> need = MaterialAudit.countChunk(j.level, j.plan, j.style, cx, cz);
		if (need.isEmpty()) {
			return null;
		}
		if (j.line.materialBoxes == null) {
			j.line.materialBoxes = new ArrayList<>();
		}
		Map<Item, Integer> boxes = MaterialAudit.countBoxes(j.level, j.line.materialBoxes);
		Map<Item, Integer> inventory = MaterialAudit.countInventory(j.actor);
		String missing = MaterialAudit.missingText(need, boxes, inventory);
		if (!missing.isEmpty()) {
			return missing;
		}
		MaterialAudit.take(j.level, j.actor, j.line.materialBoxes, need);
		return null;
	}

	private static void recordBuilt(RailStore.LineData line, int[] chunk) {
		if (line.built == null) {
			line.built = new ArrayList<>();
		}
		String cell = RailStore.cellText(chunk[0], chunk[1]);
		if (!line.built.contains(cell)) {
			line.built.add(cell);
		}
	}

	private static boolean collectChunks(Job j) {
		Set<Long> seen = new HashSet<>();
		for (List<LinePlan.TrackBlock> track : List.of(j.plan.forward, j.plan.reverse)) {
			for (LinePlan.TrackBlock b : track) {
				int cx = b.x >> 4;
				int cz = b.z >> 4;
				long cell = RailStore.cellKey(cx, cz);
				if (j.frozenChunks.contains(cell) && !j.freshChunks.contains(cell)) {
					continue; // built before the merge, no new blocks belong here
				}
				long key = BlockPos.asLong(cx, 0, cz);
				if (seen.add(key)) {
					j.chunks.add(new int[] { cx, cz });
				}
			}
		}
		return !j.chunks.isEmpty();
	}

	private static String begin(MinecraftServer server, ServerLevel level, RailStore.State state,
			RailStore.LineData line, Job j, int startIndex) {
		j.index = startIndex;
		j.lastProgressTick = server.getTickCount();
		line.status = "BUILDING";
		RailStore.save(server, state);
		Builder.setRailKeys(j.railKeys);
		Builder.setStyle(j.style);
		Builder.setupSwitches(j.plan, parseSwitches(line));
		Builder.setupMilestones(j.plan, line.displayName());
		Builder.setupFences(j.plan);
		j.boss = new ServerBossEvent(UUID.randomUUID(), Component.literal(bossTitle(j)),
				BossEvent.BossBarColor.BLUE, BossEvent.BossBarOverlay.PROGRESS);
		j.boss.setProgress(progressOf(j));
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			j.boss.addPlayer(player);
		}
		job = j;
		return null;
	}

	private static String bossTitle(Job j) {
		return "TwinRail 施工中：" + j.line.displayName() + "（" + j.index + "/" + j.chunks.size() + " 区块）";
	}

	/** Parses the line's reserved switches into {@code [x, z, side]} triples for the builder. */
	private static List<int[]> parseSwitches(RailStore.LineData line) {
		List<int[]> out = new ArrayList<>();
		for (String text : line.switches) {
			String[] parts = text.split(",");
			if (parts.length != 3) {
				continue;
			}
			try {
				out.add(new int[] { Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
						Integer.parseInt(parts[2].trim()) });
			} catch (NumberFormatException ignored) {
				// Skip malformed entries.
			}
		}
		return out;
	}

	private static float progressOf(Job j) {
		return j.chunks.isEmpty() ? 0.0F : Math.min(1.0F, j.index / (float) j.chunks.size());
	}

	private static void updateBoss(Job j) {
		if (j.boss == null) {
			return;
		}
		j.boss.setProgress(progressOf(j));
		j.boss.setName(Component.literal(bossTitle(j)));
	}

	/** Removes the boss bar from every player and forgets it. */
	private static void clearBoss(Job j) {
		if (j.boss != null) {
			j.boss.removeAllPlayers();
			j.boss.setVisible(false);
			j.boss = null;
		}
	}

	/** Adds a player who joined while a build is running to the boss bar. */
	public static void onPlayerJoin(ServerPlayer player) {
		Job j = job;
		if (j != null && j.boss != null && j.server == player.level().getServer()) {
			j.boss.addPlayer(player);
		}
	}

	/** Drops a player who left while a build is running from the boss bar. */
	public static void onPlayerLeave(ServerPlayer player) {
		Job j = job;
		if (j != null && j.boss != null) {
			j.boss.removePlayer(player);
		}
	}

	public static void tick(MinecraftServer server) {
		Job j = job;
		if (j == null || j.server != server) {
			return;
		}
		int before = j.index;
		int budget = CHUNKS_PER_TICK;
		while (budget-- > 0 && j.index < j.chunks.size()) {
			int[] c = j.chunks.get(j.index);
			int cx = c[0];
			int cz = c[1];
			j.level.getChunk(cx, cz, ChunkStatus.FULL, true);
			String shortage = payForChunk(j, cx, cz);
			if (shortage != null) {
				stop(server, "材料不足：" + shortage);
				return;
			}
			try {
				Builder.buildChunk(j.level, j.plan, j.railKeys, cx, cz, new Sink(j, cx, cz));
			} catch (Protected p) {
				fail(server, j, p);
				return;
			}
			j.index++;
			recordBuilt(j.line, c);
		}
		if (j.index >= j.chunks.size()) {
			finish(server, j);
			return;
		}
		if (j.index != before) {
			updateBoss(j);
		}
		if (server.getTickCount() - j.lastProgressTick >= PROGRESS_INTERVAL) {
			j.lastProgressTick = server.getTickCount();
			if (j.boss != null) {
				Set<ServerPlayer> shown = new HashSet<>(j.boss.getPlayers());
				for (ServerPlayer player : server.getPlayerList().getPlayers()) {
					if (!shown.contains(player)) {
						j.boss.addPlayer(player);
					}
				}
			}
			updateBoss(j);
			overlay(server, "TwinRail " + j.index + "/" + j.chunks.size() + " 区块，已改动 " + j.changed + " 格");
		}
	}

	/** Stops the current build, keeping what was built and its backup. Returns false when nothing was running. */
	public static boolean stop(MinecraftServer server, String reason) {
		Job j = job;
		if (j == null) {
			return false;
		}
		job = null;
		clearBoss(j);
		j.snapshot.save(server);
		j.line.status = "STOPPED";
		j.line.buildIndex = j.index;
		RailStore.save(server, j.state);
		if (reason != null) {
			broadcast(server, "TwinRail 已暂停施工（" + reason + "）：完成 " + j.index + "/" + j.chunks.size()
					+ " 区块，改动 " + j.changed + " 格；/rail resume 继续，/rail undo 可撤销已施工部分");
		}
		return true;
	}

	public static void shutdown(MinecraftServer server) {
		stop(server, null);
	}

	private static void finish(MinecraftServer server, Job j) {
		job = null;
		clearBoss(j);
		j.snapshot.save(server);
		j.line.status = "DONE";
		j.line.buildIndex = 0;
		RailStore.save(server, j.state);
		broadcast(server, "TwinRail 施工完成：" + j.line.displayName() + "，" + j.plan.stats.summary() + "；改动 " + j.changed
				+ " 格" + (j.protectedSkipped > 0 ? "；保护其他已建线路方块 " + j.protectedSkipped + " 处未改动" : "")
				+ "，备份已保存，/rail undo 可整体撤销");
	}

	private static void fail(MinecraftServer server, Job j, Protected p) {
		job = null;
		clearBoss(j);
		j.snapshot.save(server);
		j.line.status = "BLOCKED";
		j.line.buildIndex = j.index;
		RailStore.save(server, j.state);
		broadcast(server, "TwinRail 施工暂停：在 (" + p.pos.getX() + ", " + p.pos.getY() + ", " + p.pos.getZ()
				+ ") 遇到受保护的方块 " + p.state.getBlock().getName().getString() + "。已施工部分保留，/rail undo 可撤销；"
				+ "移开挡住的东西后先 /rail undo 再重新 /rail build");
	}

	private static void broadcast(MinecraftServer server, String text) {
		server.getPlayerList().broadcastSystemMessage(Component.literal(text), false);
	}

	private static void overlay(MinecraftServer server, String text) {
		Component c = Component.literal(text);
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			p.sendOverlayMessage(c);
		}
	}

	private static final class Sink implements Builder.Sink {
		private final Job job;
		private final int cx;
		private final int cz;

		Sink(Job job, int cx, int cz) {
			this.job = job;
			this.cx = cx;
			this.cz = cz;
		}

		@Override
		public boolean inChunk(int x, int z) {
			return (x >> 4) == cx && (z >> 4) == cz;
		}

		@Override
		public void set(int x, int y, int z, BlockState state) {
			if (!inChunk(x, z)) {
				return;
			}
			BlockPos pos = new BlockPos(x, y, z);
			BlockState old = job.level.getBlockState(pos);
			if (old == state) {
				return;
			}
			if (job.foreign(x, y, z, old)) {
				job.protectedSkipped++;
				return;
			}
			if ((old.hasBlockEntity() || old.is(BlockTags.DOORS) || old.is(BlockTags.BEDS) || old.is(BlockTags.BANNERS)
					|| old.is(BlockTags.STANDING_SIGNS) || old.is(BlockTags.WALL_SIGNS)
					|| old.is(BlockTags.CEILING_HANGING_SIGNS) || old.is(BlockTags.RAILS)
					|| PROTECTED.contains(old.getBlock())) && !job.owns(x, y, z, old)) {
				throw new Protected(pos, old);
			}
			job.snapshot.record(pos, old);
			if (job.level.setBlock(pos, state, Builder.WRITE)) {
				job.changed++;
			}
		}
	}
}
