package net.twinrail.plan;

import java.util.HashMap;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Terrain columns for a ServerLevel read from the generator's noise through heightmaps. It never builds a chunk,
 * so planning is cheap and has no side effects.
 */
public final class McTerrain implements ColumnSource {
	private final ServerLevel level;
	private final ChunkGenerator generator;
	private final RandomState randomState;
	private final HashMap<Long, Column> cache = new HashMap<>();

	public McTerrain(ServerLevel level) {
		this.level = level;
		this.generator = level.getChunkSource().getGenerator();
		this.randomState = level.getChunkSource().randomState();
	}

	@Override
	public Column column(int x, int z) {
		long key = ((long) x << 32) ^ (z & 0xFFFFFFFFL);
		Column c = cache.get(key);
		if (c != null) {
			return c;
		}
		int ground = generator.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, randomState);
		int surface = generator.getFirstFreeHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level, randomState);
		c = new Column(ground, surface > ground ? surface : Column.DRY);
		cache.put(key, c);
		return c;
	}
}
