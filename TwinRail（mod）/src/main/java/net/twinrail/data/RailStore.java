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

	/** The four customizable components of a line: foundation, guardrail, lamp and support pillar block ids. */
	public static final class Style {
		public String base = "";
		public String fence = "";
		public String lamp = "";
		public String pillar = "";
	}

	/** One marker state (start/end + all mark lists) saved before a mark edit, so the marks can be undone. */
	public static final class Marks {
		public boolean hasStart;
		public boolean hasEnd;
		public int startX;
		public int startZ;
		public int endX;
		public int endZ;
		public List<String> forbidden = new ArrayList<>();
		public List<String> soft = new ArrayList<>();
		public List<String> waypoints = new ArrayList<>();
		public List<String> switches = new ArrayList<>();
		public List<String> materialBoxes = new ArrayList<>();
	}

	public static final class LineData {
		/** Auto number assigned by the mod, plain digits only (e.g. "1", "2"); reassigned when pieces split. */
		public String code = "";
		/** Formal name the player set (e.g. "1 号线", "京沪线"); empty means only the auto number is shown. */
		public String formalName = "";
		/** Legacy display name from older saves; migrated into code/formalName on load, then cleared. */
		public String name;
		public String dimension = "";
		public boolean hasStart;
		public boolean hasEnd;
		public int startX;
		public int startZ;
		public int endX;
		public int endZ;
		public List<Point> corners = new ArrayList<>();
		/** Legacy per-line forbidden cells; folded into State.forbidden on load and no longer written. */
		public List<String> forbidden = new ArrayList<>();
		/** Legacy per-line soft-avoid cells; folded into State.soft on load and no longer written. */
		public List<String> soft = new ArrayList<>();
		/** Ordered waypoint cells ("cx,cz") the route must pass through. */
		public List<String> waypoints = new ArrayList<>();
		/** Reserved junction blocks on the forward line, stored as "x,z,side" (side 1 = right of travel, -1 = left). */
		public List<String> switches = new ArrayList<>();
		/** Alternative candidate routes from the last plan; index 0 here is "candidate 2" on the map. */
		public List<List<Point>> alternates = new ArrayList<>();
		/** Cached water-cell suggestions (not saved); recomputed from the current route bbox. */
		public transient java.util.Set<Long> autoSoftCache = null;
		public String status = "IDLE";
		public String summary = "";
		/** Rough material list of the planned line, shown on the map and in /rail plan. */
		public String materials = "";
		/** Chunks already finished by the last build; used by resume after a stop. */
		public int buildIndex;
		/** Registered material box positions ("x,y,z") in the line's dimension; used for survival material checks. */
		public List<String> materialBoxes = new ArrayList<>();
		/** Custom bridge component blocks (empty = built-in default). */
		public Style style = new Style();
		/** Chunk cells ("cx,cz") already constructed, shown on the map as the built line. */
		public List<String> built = new ArrayList<>();
		/** Chunks already built before a merge with another line: their blocks stay untouched by later builds. */
		public List<String> frozen = new ArrayList<>();
		/** Chunks of the newly appended part after a merge: they may still be built inside frozen chunks. */
		public List<String> fresh = new ArrayList<>();
		/** Styles used when the frozen chunks were built (so their component blocks are recognized and kept). */
		public List<Style> frozenStyles = new ArrayList<>();
		/** Previous marker states (oldest first) for the "undo marks" button; capped when pushed. */
		public List<Marks> marksHistory = new ArrayList<>();

		public String displayName() {
			String f = formalName == null ? "" : formalName.trim();
			if (!f.isEmpty()) {
				return f;
			}
			String c = code == null ? "" : code.trim();
			if (!c.isEmpty()) {
				return c;
			}
			return name == null || name.isBlank() ? "未命名线路" : name;
		}

		public boolean readyToPlan() {
			return hasStart && hasEnd;
		}
	}

	/** A marked junction / break point at a route block; lines are not auto-chained across it. */
	public static final class Junction {
		public String dimension = "";
		public int x;
		public int z;

		public Junction() {
		}

		public Junction(String dimension, int x, int z) {
			this.dimension = dimension == null ? "" : dimension;
			this.x = x;
			this.z = z;
		}
	}

	public static final class State {
		public int version = 1;
		public List<LineData> lines = new ArrayList<>();
		public int active = 0;
		/** Marked junctions (break points): head-to-tail lines do not auto-chain across them. */
		public List<Junction> junctions = new ArrayList<>();
		/** Global forbidden 16x16 cells ("cx,cz"): every line must stay out of them. */
		public List<String> forbidden = new ArrayList<>();
		/** Global soft-avoid 16x16 cells ("cx,cz"): every line is priced high inside them. */
		public List<String> soft = new ArrayList<>();

		public LineData activeLine() {
			while (lines.size() <= active) {
				LineData fresh = new LineData();
				// Never leave a line without its auto number (shows as "1", "2", ...).
				fresh.code = nextCode(this);
				lines.add(fresh);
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

	/** Next unused auto number, plain digits only (e.g. "3"). */
	public static String nextCode(State state) {
		int max = 0;
		for (LineData line : state.lines) {
			max = Math.max(max, codeNumber(line.code));
		}
		return String.valueOf(max + 1);
	}

	/** The leading number of an auto code ("12" or legacy "12 号线" -> 12), or 0. */
	private static int codeNumber(String code) {
		if (code == null) {
			return 0;
		}
		String s = code.trim();
		int n = 0;
		int i = 0;
		while (i < s.length() && Character.isDigit(s.charAt(i))) {
			n = n * 10 + (s.charAt(i) - '0');
			i++;
		}
		return n;
	}

	private static boolean looksLikeDefaultCode(String text) {
		if (text == null) {
			return false;
		}
		String s = text.trim();
		if (!s.endsWith("号线")) {
			return false;
		}
		String num = s.substring(0, s.length() - 2).trim();
		if (num.isEmpty()) {
			return false;
		}
		for (int i = 0; i < num.length(); i++) {
			if (!Character.isDigit(num.charAt(i))) {
				return false;
			}
		}
		return true;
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
			if (state.junctions == null) {
				state.junctions = new ArrayList<>();
			}
			if (state.forbidden == null) {
				state.forbidden = new ArrayList<>();
			}
			if (state.soft == null) {
				state.soft = new ArrayList<>();
			}
			state.activeLine();
			int maxCode = 0;
			for (LineData line : state.lines) {
				maxCode = Math.max(maxCode, codeNumber(line.code));
			}
			for (LineData line : state.lines) {
				if (line.corners == null) {
					line.corners = new ArrayList<>();
				}
				if (line.forbidden == null) {
					line.forbidden = new ArrayList<>();
				}
				if (line.soft == null) {
					line.soft = new ArrayList<>();
				}
				if (line.waypoints == null) {
					line.waypoints = new ArrayList<>();
				}
				if (line.switches == null) {
					line.switches = new ArrayList<>();
				}
				if (line.alternates == null) {
					line.alternates = new ArrayList<>();
				}
				line.autoSoftCache = null;
				if (line.built == null) {
					line.built = new ArrayList<>();
				}
				if (line.materialBoxes == null) {
					line.materialBoxes = new ArrayList<>();
				}
				if (line.frozen == null) {
					line.frozen = new ArrayList<>();
				}
				if (line.fresh == null) {
					line.fresh = new ArrayList<>();
				}
				if (line.frozenStyles == null) {
					line.frozenStyles = new ArrayList<>();
				}
				if (line.marksHistory == null) {
					line.marksHistory = new ArrayList<>();
				}
				if (line.style == null) {
					line.style = new Style();
				}
				if (line.style.base == null) {
					line.style.base = "";
				}
				if (line.style.fence == null) {
					line.style.fence = "";
				}
				if (line.style.lamp == null) {
					line.style.lamp = "";
				}
				if (line.style.pillar == null) {
					line.style.pillar = "";
				}
				if (line.code == null) {
					line.code = "";
				}
				if (line.formalName == null) {
					line.formalName = "";
				}
				// Older saves only had "name": turn it into a default code and/or a formal name.
				if (line.code.isBlank()) {
					String legacy = line.name == null ? "" : line.name.trim();
					if (looksLikeDefaultCode(legacy)) {
						line.code = legacy;
					} else {
						maxCode++;
						line.code = String.valueOf(maxCode);
						if (!legacy.isEmpty() && line.formalName.isBlank()) {
							line.formalName = legacy;
						}
					}
				}
				if (line.code.isBlank()) {
					line.code = nextCode(state); // safety net: every line always carries an auto number
				}
				// Old default codes carried the "号线" suffix ("3 号线"): auto numbers are plain digits now,
				// and "号线" is what the player writes into a formal name ("1 号线").
				if (looksLikeDefaultCode(line.code)) {
					line.code = String.valueOf(codeNumber(line.code));
				}
				line.name = null;
				dedupe(line.forbidden);
				dedupe(line.soft);
				dedupe(line.waypoints);
				dedupe(line.switches);
				dedupe(line.built);
				dedupe(line.frozen);
				dedupe(line.materialBoxes);
			}
			mergeLegacyMarks(state);
			return state;
		} catch (Exception e) {
			System.err.println("[twinrail] 读取 state.json 失败，本次状态按空存档处理（旧文件已另存备份）: " + e);
			e.printStackTrace();
			// Keep a copy of the unreadable file so a later save never destroys the player's lines for good.
			try {
				Path backup = path.resolveSibling("state.json.bad");
				Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
				System.err.println("[twinrail] 已备份损坏的存档状态到 " + backup);
			} catch (IOException copyError) {
				System.err.println("[twinrail] 备份 state.json 失败: " + copyError);
			}
			return new State();
		}
	}

	/**
	 * Older saves stored forbidden / soft-avoid cells per line. They are shared by every line now, so fold
	 * each line's lists into the global ones (hard forbidden wins over soft on the same cell) and empty the
	 * legacy per-line lists. Old mark-undo snapshots are refreshed to the merged state so undoing an old
	 * edit cannot drop other lines' marks.
	 */
	public static void mergeLegacyMarks(State state) {
		if (state.forbidden == null) {
			state.forbidden = new ArrayList<>();
		}
		if (state.soft == null) {
			state.soft = new ArrayList<>();
		}
		for (LineData line : state.lines) {
			if (line.forbidden != null && !line.forbidden.isEmpty()) {
				state.forbidden.addAll(line.forbidden);
				line.forbidden.clear();
			}
			if (line.soft != null && !line.soft.isEmpty()) {
				state.soft.addAll(line.soft);
				line.soft.clear();
			}
		}
		dedupe(state.forbidden);
		dedupe(state.soft);
		state.soft.removeAll(new java.util.HashSet<>(state.forbidden));
		for (LineData line : state.lines) {
			if (line.marksHistory == null) {
				continue;
			}
			for (Marks snap : line.marksHistory) {
				if (snap != null) {
					snap.forbidden = new ArrayList<>(state.forbidden);
					snap.soft = new ArrayList<>(state.soft);
				}
			}
		}
	}

	/** Removes duplicate entries in place, keeping the first occurrence. */
	private static void dedupe(List<String> list) {
		if (list.size() < 2) {
			return;
		}
		java.util.Set<String> seen = new java.util.HashSet<>();
		List<String> out = new ArrayList<>(list.size());
		for (String s : list) {
			if (seen.add(s)) {
				out.add(s);
			}
		}
		if (out.size() != list.size()) {
			list.clear();
			list.addAll(out);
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
