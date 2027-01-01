package net.twinrail.plan;

/** Cardinal directions in grid order north, east, south, west (+x east, +z south). */
public enum GridDir {
	NORTH(0, -1),
	EAST(1, 0),
	SOUTH(0, 1),
	WEST(-1, 0);

	public final int dx;
	public final int dz;

	GridDir(int dx, int dz) {
		this.dx = dx;
		this.dz = dz;
	}

	/** Left side when facing this direction: N->W, E->N, S->E, W->S. */
	public GridDir left() {
		return values()[(ordinal() + 3) % 4];
	}

	public GridDir right() {
		return values()[(ordinal() + 1) % 4];
	}

	public GridDir opposite() {
		return values()[(ordinal() + 2) % 4];
	}

	public static GridDir between(int dx, int dz) {
		for (GridDir d : values()) {
			if (d.dx == dx && d.dz == dz) {
				return d;
			}
		}
		throw new IllegalArgumentException("not a cardinal step: " + dx + "," + dz);
	}
}
