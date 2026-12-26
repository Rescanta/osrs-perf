package com.rescanta.gpumarkers;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.LongStream;
import net.runelite.api.WorldView;

/**
 * Takes marks for the minimap: lines along the sides of tiles, and whole tiles. Places are corners of tiles in the scene, colours ARGB.
 * This one keeps them until they change. A side is kept once, however many tiles share it, and sides in a row become one line.
 */
public class MapMarks
{
	/** Room for places west and south of the map. */
	private static final int ZERO = 1 << 20;

	/** The sides of one colour: along x or y, then the row they are in, then their place in it, so that sorting puts neighbours together. */
	private static final class Sides
	{
		private long[] keys = new long[16];
		private int count;
		private long[] tiles = {};
		private int tileCount;

		private void add(boolean alongX, int row, int at)
		{
			if (count == keys.length)
			{
				keys = Arrays.copyOf(keys, count * 2);
			}
			keys[count++] = (alongX ? 0 : 1L << 44) | (long) (row + ZERO) << 22 | at + ZERO;
		}

		private void fill(int x, int y)
		{
			if (tileCount == tiles.length)
			{
				tiles = Arrays.copyOf(tiles, Math.max(16, tileCount * 2));
			}
			tiles[tileCount++] = (long) (x + ZERO) << 22 | y + ZERO;
		}
	}

	/** Four numbers a line: from x and y, to x and y. And whole tiles, x and y of each; they lie below all lines. */
	static final class Lines
	{
		final int argb;
		int[] ends = new int[16];
		int count;
		int[] tiles = {};

		private Lines(int argb)
		{
			this.argb = argb;
		}

		private void add(int x0, int y0, int x1, int y1)
		{
			if (count * 4 == ends.length)
			{
				ends = Arrays.copyOf(ends, count * 8);
			}
			final int i = count++ * 4;
			ends[i] = x0;
			ends[i + 1] = y0;
			ends[i + 2] = x1;
			ends[i + 3] = y1;
		}
	}

	private final Map<WorldView, Map<Integer, Sides>> collected = new LinkedHashMap<>();
	private Map<WorldView, Lines[]> lines = Map.of();
	private WorldView view;

	/** Of the marks that follow: the main map or a boat. */
	public void on(WorldView view)
	{
		this.view = view;
	}

	public void clear()
	{
		collected.clear();
		lines = Map.of();
		view = null;
	}

	/** Along x or along y, in either direction. */
	public void line(int x0, int y0, int x1, int y1, int argb)
	{
		if (argb >>> 24 <= Network.INVISIBLE)
		{
			return;
		}
		final Sides to = collected.computeIfAbsent(view, v -> new LinkedHashMap<>()).computeIfAbsent(argb, c -> new Sides());
		final boolean alongX = y0 == y1;
		final int from = alongX ? Math.min(x0, x1) : Math.min(y0, y1), until = alongX ? Math.max(x0, x1) : Math.max(y0, y1);
		for (int i = from; i < until; i++)
		{
			to.add(alongX, alongX ? y0 : x0, i);
		}
	}

	/** A whole tile. Two of a colour on the same one count once. */
	public void fill(int x, int y, int argb)
	{
		if (argb >>> 24 > Network.INVISIBLE)
		{
			collected.computeIfAbsent(view, v -> new LinkedHashMap<>()).computeIfAbsent(argb, c -> new Sides()).fill(x, y);
		}
	}

	/** Some sides of a tile, as in Mark. */
	public final void tile(int x, int y, int sides, int argb)
	{
		if ((sides & Mark.SOUTH) != 0)
		{
			line(x, y, x + 1, y, argb);
		}
		if ((sides & Mark.NORTH) != 0)
		{
			line(x, y + 1, x + 1, y + 1, argb);
		}
		if ((sides & Mark.WEST) != 0)
		{
			line(x, y, x, y + 1, argb);
		}
		if ((sides & Mark.EAST) != 0)
		{
			line(x + 1, y, x + 1, y + 1, argb);
		}
	}

	/** Around size x size tiles; without the corner tiles if cut. */
	public void square(int west, int south, int size, boolean cut, int argb)
	{
		final int c = cut && size > 2 ? 1 : 0, east = west + size, north = south + size;
		line(west + c, south, east - c, south, argb);
		line(east, south + c, east, north - c, argb);
		line(west + c, north, east - c, north, argb);
		line(west, south + c, west, north - c, argb);
		if (c > 0)
		{
			line(west, south + 1, west + 1, south + 1, argb);
			line(west + 1, south, west + 1, south + 1, argb);
			line(east - 1, south + 1, east, south + 1, argb);
			line(east - 1, south, east - 1, south + 1, argb);
			line(west, north - 1, west + 1, north - 1, argb);
			line(west + 1, north - 1, west + 1, north, argb);
			line(east - 1, north - 1, east, north - 1, argb);
			line(east - 1, north - 1, east - 1, north, argb);
		}
	}

	/** All marks are in: makes the lines. */
	public void done()
	{
		final Map<WorldView, Lines[]> all = new LinkedHashMap<>();
		collected.forEach((v, colors) -> all.put(v, colors.entrySet().stream().map(e -> join(e.getKey(), e.getValue())).toArray(Lines[]::new)));
		collected.clear();
		lines = all;
	}

	private static Lines join(int argb, Sides s)
	{
		Arrays.sort(s.keys, 0, s.count);
		final Lines to = new Lines(argb);
		for (int i = 0; i < s.count; )
		{
			final long first = s.keys[i];
			long last = first;
			for (i++; i < s.count && s.keys[i] <= last + 1; i++)
			{
				last = s.keys[i];
			}
			final int row = (int) (first >> 22 & (1 << 22) - 1) - ZERO, from = (int) (first & (1 << 22) - 1) - ZERO, until = from + (int) (last - first) + 1;
			if (first >> 44 == 0)
			{
				to.add(from, row, until, row);
			}
			else
			{
				to.add(row, from, row, until);
			}
		}
		to.tiles = Arrays.stream(s.tiles, 0, s.tileCount).distinct().flatMap(t -> LongStream.of(t >> 22, t & (1 << 22) - 1)).mapToInt(at -> (int) at - ZERO).toArray();
		return to;
	}

	Map<WorldView, Lines[]> lines()
	{
		return lines;
	}
}
