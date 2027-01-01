package net.twinrail.plan;

/** Reads a terrain column at block coordinates. Implementations must not generate chunks when possible. */
@FunctionalInterface
public interface ColumnSource {
	Column column(int x, int z);
}
