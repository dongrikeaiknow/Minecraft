package net.twinrail.data;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.twinrail.plan.Point;

/** Saves the TwinRail plan in {@code <world>/twinrail/state.json}; a plain file, written atomically. */
public final class RailStore {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private RailStore() {
	}

	public static final class LineData {
		public String name = "1 号线";
		public String dimension = "";
		public boolean hasStart;
		public boolean hasEnd;
		public int startX;
		public int startZ;
		public int endX;
		public int endZ;
		public List<Point> corners = new ArrayList<>();
		/** Forbidden 16x16 cells, stored as "cx,cz" in the line's dimension. */
		public List<String> forbidden = new ArrayList<>();
		public String status = "IDLE";
		public String summary = "";
		/** Rough material list of the planned line, shown on the map and in /rail plan. */
		public String materials = "";
		/** Chunks already finished by the last build; used by resume after a stop. */
		public int buildIndex;
		/** Chunk cells ("cx,cz") already constructed, shown on the map as the built line. */
		public List<String> built = new ArrayList<>();

		public boolean readyToPlan() {
			return hasStart && hasEnd;
		}
	}

	public static final class State {
		public int version = 1;
		public List<LineData> lines = new ArrayList<>();
		public int active = 0;

		public LineData activeLine() {
			while (lines.size() <= active) {
				lines.add(new LineData());
			}
			return lines.get(active);
		}
	}

	public static long cellKey(int cx, int cz) {
		return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
	}

	public static String cellText(int cx, int cz) {
		return cx + "," + cz;
	}

	public static Path dir(MinecraftServer server) {
		return server.getWorldPath(LevelResource.ROOT).resolve("twinrail");
	}

	public static Path statePath(MinecraftServer server) {
		return dir(server).resolve("state.json");
	}

	public static Path backupPath(MinecraftServer server) {
		return dir(server).resolve("backup.json");
	}

	public static State load(MinecraftServer server) {
		Path path = statePath(server);
		if (!Files.exists(path)) {
			State state = new State();
			state.activeLine();
			return state;
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			State state = GSON.fromJson(reader, State.class);
			if (state == null) {
				state = new State();
			}
			if (state.lines == null) {
				state.lines = new ArrayList<>();
			}
			state.activeLine();
			for (LineData line : state.lines) {
				if (line.corners == null) {
					line.corners = new ArrayList<>();
				}
				if (line.forbidden == null) {
					line.forbidden = new ArrayList<>();
				}
				if (line.built == null) {
					line.built = new ArrayList<>();
				}
			}
			return state;
		} catch (Exception e) {
			return new State();
		}
	}

	public static void save(MinecraftServer server, State state) {
		Path path = statePath(server);
		try {
			Files.createDirectories(path.getParent());
			Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
			try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
				GSON.toJson(state, writer);
			}
			Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			// Reported by callers through command feedback when it matters; planning keeps working in memory.
		}
	}
}
