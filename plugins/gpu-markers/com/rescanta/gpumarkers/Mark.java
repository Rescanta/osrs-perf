package com.rescanta.gpumarkers;

/** A tile, or some of its sides, on the ground. Colours are ARGB. */
public final class Mark
{
	public static final int WEST = 1, EAST = 2, SOUTH = 4, NORTH = 8, ALL = 15;

	public final int x, y, plane;
	public final int sides;
	public final int line, fill;
	/** Pixels on the screen. */
	public final float width;

	/** A whole tile. */
	public Mark(int x, int y, int plane, int line, int fill, float width)
	{
		this(x, y, plane, line, fill, width, ALL);
	}

	public Mark(int x, int y, int plane, int line, int fill, float width, int sides)
	{
		this.x = x;
		this.y = y;
		this.plane = plane;
		this.line = line;
		this.fill = fill;
		this.width = width;
		this.sides = sides;
	}
}
