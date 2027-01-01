package net.twinrail.data;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.LevelResource;
import net.twinrail.network.MapStatePayload;

/**
 * Persistent satellite-map colors per 16x16 chunk cell, per dimension: every explored chunk is remembered so the
 * planning map can show all explored terrain (not only the area around the player). Colors come from chunks as
 * they load in play and from a one-time background scan of the dimension's region files, cached in
 * {@code <world>/twinrail/terrain.json}.
 */
public final class TerrainStore {
	private static final Gson GSON = new GsonBuilder().create();
	private static final Map<String, Map<Long, Integer>> DIMS = new ConcurrentHashMap<>();
	private static final Map<String, Integer> NAME_COLORS = new ConcurrentHashMap<>();
	/** Dimensions whose region-file backfill has been started. */
	private static final java.util.Set<String> STARTED = ConcurrentHashMap.newKeySet();
	private static volatile boolean dirty;
	private static Path file;
	private static int tickCounter;

	private TerrainStore() {
	}

	private record Section(int y, String[] names, long[] data, int bits) {
	}

	public static void load(MinecraftServer server) {
		DIMS.clear();
		STARTED.clear();
		NAME_COLORS.clear();
		dirty = false;
		file = RailStore.dir(server).resolve("terrain.json");
		if (!Files.exists(file)) {
			return;
		}
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			Map<String, Map<String, Integer>> raw = GSON.fromJson(reader,
					new TypeToken<Map<String, Map<String, Integer>>>() {
					}.getType());
			if (raw == null) {
				return;
			}
			for (Map.Entry<String, Map<String, Integer>> dimEntry : raw.entrySet()) {
				Map<Long, Integer> cells = new ConcurrentHashMap<>();
				if (dimEntry.getValue() != null) {
					for (Map.Entry<String, Integer> cell : dimEntry.getValue().entrySet()) {
						int comma = cell.getKey().indexOf(',');
						if (comma <= 0 || cell.getValue() == null) {
							continue;
						}
						try {
							int cx = Integer.parseInt(cell.getKey().substring(0, comma).trim());
							int cz = Integer.parseInt(cell.getKey().substring(comma + 1).trim());
							cells.put(RailStore.cellKey(cx, cz), cell.getValue());
						} catch (NumberFormatException ignored) {
							// Skip malformed entries.
						}
					}
				}
				if (!cells.isEmpty()) {
					DIMS.put(dimEntry.getKey(), cells);
				}
			}
		} catch (Exception e) {
			System.err.println("[twinrail] 读取 terrain.json 失败，底图缓存按空处理: " + e);
		}
	}

	public static void save(MinecraftServer server) {
		if (!dirty || file == null) {
			return;
		}
		dirty = false;
		Map<String, Map<String, Integer>> raw = new LinkedHashMap<>();
		for (Map.Entry<String, Map<Long, Integer>> dimEntry : DIMS.entrySet()) {
			Map<String, Integer> cells = new HashMap<>();
			for (Map.Entry<Long, Integer> cell : dimEntry.getValue().entrySet()) {
				long k = cell.getKey();
				cells.put((int) (k >> 32) + "," + (int) k, cell.getValue());
			}
			raw.put(dimEntry.getKey(), cells);
		}
		try {
			Files.createDirectories(file.getParent());
			Path tmp = file.resolveSibling("terrain.json.tmp");
			try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
				GSON.toJson(raw, writer);
			}
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			dirty = true;
			System.err.println("[twinrail] 保存 terrain.json 失败: " + e);
		}
	}

	/** Periodic flush of newly explored chunks (every 30 seconds when something changed). */
	public static void tick(MinecraftServer server) {
		if (++tickCounter >= 600) {
			tickCounter = 0;
			if (dirty) {
				save(server);
			}
		}
	}

	/** Records the surface color of a chunk as it loads in play. */
	public static void onChunkLoad(ServerLevel level, LevelChunk chunk) {
		int color = sampleChunk(chunk);
		if (color == 0) {
			return;
		}
		put(level.dimension().identifier().toString(), chunk.getPos().x(), chunk.getPos().z(), color);
	}

	public static int sampleChunk(LevelChunk chunk) {
		int x = chunk.getPos().x() * 16 + 8;
		int z = chunk.getPos().z() * 16 + 8;
		int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
		if (y <= chunk.getMinY()) {
			return 0;
		}
		BlockPos pos = new BlockPos(x, y, z);
		MapColor color = chunk.getBlockState(pos).getMapColor(chunk, pos);
		return color == null ? 0 : color.calculateARGBColor(MapColor.Brightness.NORMAL);
	}

	private static void put(String dim, int cx, int cz, int color) {
		Map<Long, Integer> cells = DIMS.computeIfAbsent(dim, k -> new ConcurrentHashMap<>());
		Integer prev = cells.put(RailStore.cellKey(cx, cz), color);
		if (prev == null || prev != color) {
			dirty = true;
		}
	}

	/**
	 * Terrain colors of all explored cells of a dimension as {cx[], cz[], paletteIndex[], paletteArgb[]}, sorted by
	 * cell key. When more than {@code cap} cells are known, the ones closest to the focus cells are kept.
	 */
	public static int[][] paletteFor(String dim, int cap, int[] focusCx, int[] focusCz) {
		Map<Long, Integer> cells = DIMS.get(dim);
		if (cells == null || cells.isEmpty()) {
			return new int[][] { new int[0], new int[0], new int[0], new int[0] };
		}
		List<Long> keys = new ArrayList<>(cells.keySet());
		if (keys.size() > cap) {
			int n = Math.max(1, focusCx.length);
			keys.sort(Comparator.comparingLong(k -> {
				int cx = (int) (k >> 32);
				int cz = (int) (k & 0xFFFFFFFFL);
				long best = Long.MAX_VALUE;
				for (int i = 0; i < n; i++) {
					long dx = cx - focusCx[i];
					long dz = cz - focusCz[i];
					best = Math.min(best, dx * dx + dz * dz);
				}
				return best;
			}));
			keys = new ArrayList<>(keys.subList(0, Math.min(cap, keys.size())));
		}
		keys.sort(Comparator.naturalOrder());
		Map<Integer, Integer> palette = new LinkedHashMap<>();
		int[] cx = new int[keys.size()];
		int[] cz = new int[keys.size()];
		int[] idx = new int[keys.size()];
		for (int i = 0; i < keys.size(); i++) {
			long k = keys.get(i);
			cx[i] = (int) (k >> 32);
			cz[i] = (int) k;
			int argb = cells.get(k);
			Integer pi = palette.get(argb);
			if (pi == null) {
				pi = palette.size();
				palette.put(argb, pi);
			}
			idx[i] = pi;
		}
		int[] paletteArr = new int[palette.size()];
		for (Map.Entry<Integer, Integer> e : palette.entrySet()) {
			paletteArr[e.getValue()] = e.getKey();
		}
		return new int[][] { cx, cz, idx, paletteArr };
	}

	/** Starts the one-time background region-file scan for a dimension (no-op once started). */
	public static void ensureBackfill(MinecraftServer server, ServerLevel level) {
		String dim = level.dimension().identifier().toString();
		if (!STARTED.add(dim)) {
			return;
		}
		Path regionDir = regionDir(server, dim);
		if (regionDir == null || !Files.isDirectory(regionDir)) {
			return;
		}
		Thread thread = new Thread(() -> backfill(server, dim, regionDir), "twinrail-terrain-" + dim);
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		thread.start();
	}

	private static Path regionDir(MinecraftServer server, String dim) {
		int colon = dim.indexOf(':');
		String ns = colon < 0 ? "minecraft" : dim.substring(0, colon);
		String path = colon < 0 ? dim : dim.substring(colon + 1);
		Path root = server.getWorldPath(LevelResource.ROOT);
		Path dir = root.resolve("dimensions").resolve(ns).resolve(path).resolve("region");
		if (Files.isDirectory(dir)) {
			return dir;
		}
		if ("minecraft:overworld".equals(dim)) {
			Path legacy = root.resolve("region");
			if (Files.isDirectory(legacy)) {
				return legacy;
			}
		}
		return dir;
	}

	private static void backfill(MinecraftServer server, String dim, Path regionDir) {
		Map<Long, Integer> cells = DIMS.computeIfAbsent(dim, k -> new ConcurrentHashMap<>());
		int added = 0;
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(regionDir, "*.mca")) {
			for (Path regionFile : stream) {
				added += scanRegion(regionFile, cells);
			}
		} catch (Exception e) {
			System.err.println("[twinrail] 扫描区域文件生成底图缓存失败(" + dim + "): " + e);
		}
		if (added > 0) {
			dirty = true;
		}
		final int count = added;
		try {
			server.execute(() -> {
				if (dirty) {
					save(server);
				}
				System.out.println("[twinrail] 底图缓存已补全 " + count + " 个区块 (" + dim + ")");
				MapStatePayload.terrainUpdated(server, dim);
			});
		} catch (RuntimeException ignored) {
			// Server stopped while scanning; the cache is saved on the next start anyway.
		}
	}

	/** Reads one region file (r.X.Z.mca) and adds the colors of chunks that are not cached yet. */
	private static int scanRegion(Path regionFile, Map<Long, Integer> cells) {
		String name = regionFile.getFileName().toString();
		if (!name.startsWith("r.") || !name.endsWith(".mca")) {
			return 0;
		}
		String[] parts = name.substring(2, name.length() - 4).split("\\.");
		if (parts.length != 2) {
			return 0;
		}
		int rx;
		int rz;
		try {
			rx = Integer.parseInt(parts[0]);
			rz = Integer.parseInt(parts[1]);
		} catch (NumberFormatException e) {
			return 0;
		}
		int found = 0;
		try (RandomAccessFile raf = new RandomAccessFile(regionFile.toFile(), "r")) {
			if (raf.length() < 4096) {
				return 0;
			}
			byte[] header = new byte[4096];
			raf.readFully(header);
			for (int i = 0; i < 1024; i++) {
				int loc = ((header[i * 4] & 0xFF) << 24) | ((header[i * 4 + 1] & 0xFF) << 16)
						| ((header[i * 4 + 2] & 0xFF) << 8) | (header[i * 4 + 3] & 0xFF);
				int sector = loc >>> 8;
				if (sector == 0) {
					continue;
				}
				int cx = rx * 32 + (i & 31);
				int cz = rz * 32 + (i >> 5);
				long key = RailStore.cellKey(cx, cz);
				if (cells.containsKey(key)) {
					continue;
				}
				try {
					long offset = (long) sector * 4096L;
					if (offset + 5 > raf.length()) {
						continue;
					}
					raf.seek(offset);
					int length = raf.readInt();
					if (length < 1 || offset + 4 + length > raf.length()) {
						continue;
					}
					int compression = raf.readUnsignedByte();
					byte[] payload = new byte[length - 1];
					raf.readFully(payload);
					int color = colorFromChunk(compression, payload);
					if (color != 0 && cells.putIfAbsent(key, color) == null) {
						found++;
					}
				} catch (IOException | RuntimeException ignored) {
					// Skip a broken chunk instead of giving up on the whole region.
				}
			}
		} catch (IOException e) {
			System.err.println("[twinrail] 读取区域文件失败 " + regionFile.getFileName() + ": " + e);
		}
		return found;
	}

	private static int colorFromChunk(int compression, byte[] payload) throws IOException {
		InputStream wrapped = RegionFileVersion.fromId(compression).wrap(new ByteArrayInputStream(payload));
		CompoundTag root;
		try (DataInputStream in = new DataInputStream(wrapped)) {
			Tag tag = NbtIo.readUnnamedTag(in, NbtAccounter.unlimitedHeap());
			if (!(tag instanceof CompoundTag compound)) {
				return 0;
			}
			root = compound;
		}
		return colorFromChunkNbt(root);
	}

	/** Top-most non-air block of the chunk's center column, as an ARGB map color. */
	private static int colorFromChunkNbt(CompoundTag root) {
		ListTag list = root.getListOrEmpty("sections");
		List<Section> sections = new ArrayList<>();
		for (Tag t : list) {
			if (!(t instanceof CompoundTag sec)) {
				continue;
			}
			int y = sec.getByteOr("Y", (byte) 0);
			CompoundTag blockStates = sec.getCompoundOrEmpty("block_states");
			ListTag palette = blockStates.getListOrEmpty("palette");
			String[] names = new String[palette.size()];
			for (int i = 0; i < palette.size(); i++) {
				Tag p = palette.get(i);
				if (p instanceof CompoundTag pc) {
					names[i] = pc.getStringOr("Name", "");
				} else if (p instanceof StringTag st) {
					names[i] = st.value();
				}
			}
			long[] data = blockStates.getLongArray("data").orElse(null);
			int bits = names.length <= 1 ? 0
					: Math.max(4, 32 - Integer.numberOfLeadingZeros(names.length - 1));
			sections.add(new Section(y, names, data, bits));
		}
		sections.sort((a, b) -> Integer.compare(b.y, a.y));
		// Only the center column (x=8, z=8) is sampled: entry index = localY*256 + 8*16 + 8.
		for (Section s : sections) {
			if (s.names.length == 0 || (s.bits > 0 && (s.data == null || s.data.length == 0))) {
				continue;
			}
			for (int ly = 15; ly >= 0; ly--) {
				int idx = ly * 256 + 8 * 16 + 8;
				int pi;
				if (s.bits == 0) {
					pi = 0;
				} else {
					int perLong = 64 / s.bits;
					long v = s.data[idx / perLong];
					pi = (int) ((v >>> ((idx % perLong) * s.bits)) & ((1L << s.bits) - 1));
				}
				if (pi < 0 || pi >= s.names.length) {
					continue;
				}
				String name = s.names[pi];
				if (name == null || isAir(name)) {
					continue;
				}
				int color = blockColor(name);
				if (color != 0) {
					return color;
				}
			}
		}
		return 0;
	}

	private static boolean isAir(String name) {
		String path = name;
		int colon = name.indexOf(':');
		if (colon >= 0) {
			path = name.substring(colon + 1);
		}
		return path.equals("air") || path.equals("cave_air") || path.equals("void_air");
	}

	private static int blockColor(String name) {
		return NAME_COLORS.computeIfAbsent(name, n -> {
			Identifier id = Identifier.tryParse(n);
			if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
				return 0;
			}
			Block block = BuiltInRegistries.BLOCK.getValue(id);
			BlockState state = block.defaultBlockState();
			if (state.isAir()) {
				return 0;
			}
			MapColor color = state.getMapColor(null, BlockPos.ZERO);
			return color == null ? 0 : color.calculateARGBColor(MapColor.Brightness.NORMAL);
		});
	}
}
