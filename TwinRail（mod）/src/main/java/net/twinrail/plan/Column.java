package net.twinrail.plan;

/** A terrain column: first free y above solid ground, and first free y above water or DRY. */
public record Column(int ground, int water) {
	public static final int DRY = Integer.MIN_VALUE;

	public boolean hasWater() {
		return water != DRY;
	}

	public int surfaceY() {
		return hasWater() ? water : ground;
	}
}
