package net.twinrail.build;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.twinrail.data.RailStore;

/** Original block states of everything the builder touched, for /rail undo. */
public final class Snapshot {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public static final class Entry {
		public int x;
		public int y;
		public int z;
		public String state;

		public Entry() {
		}

		Entry(int x, int y, int z, String state) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.state = state;
		}
	}

	public static final class Data {
		public int version = 1;
		public String line = "";
		public String lineCode = "";
		public String dimension = "";
		public List<Entry> entries = new ArrayList<>();
	}

	private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>();
	public String line = "";
	public String lineCode = "";
	public String dimension = "";

	public int size() {
		return entries.size();
	}

	/** Adds all entries of another snapshot without overwriting entries already recorded here. */
	public void copyFrom(Snapshot other) {
		for (Map.Entry<Long, Entry> e : other.entries.entrySet()) {
			entries.putIfAbsent(e.getKey(), e.getValue());
		}
	}

	public boolean contains(BlockPos pos) {
		return entries.containsKey(pos.asLong());
	}

	/** Records the state before its first change; later changes to the same block keep the original. */
	public void record(BlockPos pos, BlockState oldState) {
		long key = pos.asLong();
		if (!entries.containsKey(key)) {
			entries.put(key, new Entry(pos.getX(), pos.getY(), pos.getZ(), NbtUtils.writeBlockState(oldState).toString()));
		}
	}

	public static Snapshot load(MinecraftServer server) {
		Path path = RailStore.backupPath(server);
		if (!Files.exists(path)) {
			return null;
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			Data data = GSON.fromJson(reader, Data.class);
			if (data == null || data.entries == null) {
				return null;
			}
			Snapshot s = new Snapshot();
			s.line = data.line == null ? "" : data.line;
			s.lineCode = data.lineCode == null ? "" : data.lineCode;
			s.dimension = data.dimension == null ? "" : data.dimension;
			for (Entry e : data.entries) {
				long key = BlockPos.asLong(e.x, e.y, e.z);
				s.entries.put(key, e);
			}
			return s;
		} catch (Exception e) {
			return null;
		}
	}

	public void save(MinecraftServer server) {
		Path path = RailStore.backupPath(server);
		try {
			Files.createDirectories(path.getParent());
			Data data = new Data();
			data.line = line;
			data.lineCode = lineCode;
			data.dimension = dimension;
			data.entries.addAll(entries.values());
			Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
			try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
				GSON.toJson(data, writer);
			}
			Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			// Undo data is best effort; the builder reports its own progress separately.
		}
	}

	/** Moves an older undo file aside so a new build starts with a clean backup. */
	public static void archiveExisting(MinecraftServer server) {
		Path path = RailStore.backupPath(server);
		if (!Files.exists(path)) {
			return;
		}
		try {
			Files.move(path, path.resolveSibling("backup.prev.json"), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException ignored) {
		}
	}

	public static void delete(MinecraftServer server) {
		try {
			Files.deleteIfExists(RailStore.backupPath(server));
		} catch (IOException ignored) {
		}
	}

	/** Restores every recorded block. Returns how many blocks were put back. */
	public int restore(ServerLevel level) {
		HolderGetter<Block> blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
		int count = 0;
		int lastCx = Integer.MIN_VALUE;
		int lastCz = Integer.MIN_VALUE;
		for (Entry e : entries.values()) {
			int cx = e.x >> 4;
			int cz = e.z >> 4;
			if (cx != lastCx || cz != lastCz) {
				level.getChunk(cx, cz, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, true);
				lastCx = cx;
				lastCz = cz;
			}
			try {
				CompoundTag tag = TagParser.parseCompoundFully(e.state);
				BlockState state = NbtUtils.readBlockState(blocks, tag);
				BlockPos pos = new BlockPos(e.x, e.y, e.z);
				level.setBlock(pos, state, Builder.WRITE);
				count++;
			} catch (Exception ignored) {
				// Skip a malformed entry instead of aborting the whole undo.
			}
		}
		return count;
	}
}
