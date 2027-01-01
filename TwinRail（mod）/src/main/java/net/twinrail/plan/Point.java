package net.twinrail.plan;

import java.util.Objects;

/** A block position on the horizontal plane. Plain fields so Gson can save it. */
public final class Point {
	public int x;
	public int z;

	public Point() {
	}

	public Point(int x, int z) {
		this.x = x;
		this.z = z;
	}

	public int x() {
		return x;
	}

	public int z() {
		return z;
	}

	public Point offset(int dx, int dz) {
		return new Point(x + dx, z + dz);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof Point p && p.x == x && p.z == z;
	}

	@Override
	public int hashCode() {
		return Objects.hash(x, z);
	}

	@Override
	public String toString() {
		return "(" + x + ", " + z + ")";
	}
}
