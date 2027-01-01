package net.twinrail.plan;

/** What has to be built at one track block, from track height and terrain there. */
public enum Section {
	/** Rail on the ground. */
	FLAT,
	/** Solid embankment under the rail, at most MAX_FILL high. */
	FILL,
	/** Stone brick deck on pillars: over water or over a drop deeper than MAX_FILL. */
	BRIDGE,
	/** Open cut, at most maxTrench deep. */
	TRENCH,
	/** Stone brick tunnel where the cut would be deeper than maxTrench. */
	TUNNEL;

	public static final int MAX_FILL = 3;
	public static final int MAX_TRENCH = 5;

	public static Section of(int track, int ground, int water, int maxTrench) {
		if (water != Column.DRY) {
			return track > water ? BRIDGE : TUNNEL; // track at or below water is never valid; treated as covered
		}
		if (track == ground) {
			return FLAT;
		}
		if (track > ground) {
			return track - ground <= MAX_FILL ? FILL : BRIDGE;
		}
		return ground - track <= maxTrench ? TRENCH : TUNNEL;
	}
}
