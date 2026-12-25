package com.rescanta.gpumarkers;

import java.util.Arrays;

/**
 * Takes the stairs out of the edges of paths, squares and shores on the minimap. The game can only draw them along its tiles.
 * Each corner on such an edge moves towards the middle of its neighbours and partly back, a few times, which leaves long lines
 * and large curves where they are. Edges at walls or at nothing stay as they are.
 */
final class MapEdges
{
	/** The game's shapes have their corners at quarters of a tile. */
	private static final int PARTS = 4;
	private static final float[] STEPS = {0.5f, -0.34f, 0.5f, -0.34f, 0.45f, -0.3f, 0.35f};
	/** In tiles: how far a corner may go, and twice the area that is left of its triangles. */
	private static final float FARTHEST = 0.44f, LEAST = 0.01f;
	private static final byte OUTER = 1, INNER = 2, BETWEEN = 3;

	private final int size, first, side;
	/** Whether a corner has to stay, by place. */
	private final boolean[] fixed;

	/** Tiles along a side, and where scene tile 0 is. */
	MapEdges(int size, int first)
	{
		this.size = size;
		this.first = first;
		side = size * PARTS + 1;
		fixed = new boolean[side * side];
	}

	/** Nothing is on these tiles of a column, counted from the edge of the map. */
	void nothing(int x, int y, int deep)
	{
		for (int i = x * PARTS; i <= (x + 1) * PARTS; i++)
		{
			Arrays.fill(fixed, i * side + y * PARTS, i * side + (y + deep) * PARTS + 1, true);
		}
	}

	/** Between corners of tiles, one apart at most, in tiles of the scene. */
	void wall(int x0, int y0, int x1, int y1)
	{
		for (int i = 0; i <= PARTS; i++)
		{
			fixed[at((x0 + first) * PARTS + (x1 - x0) * i, (y0 + first) * PARTS + (y1 - y0) * i)] = true;
		}
	}

	private int at(int x, int y)
	{
		return x * side + y;
	}

	/** Triangles as in MapSheet.flat. Those of one of the colours nothing or black stay where they are. */
	int[] smooth(int[] flat, int count)
	{
		final int[] to = Arrays.copyOf(flat, count);
		final int triangles = count / 9;
		// Numbers for the corners, from 1 on
		final int[] numbers = new int[side * side], corners = new int[triangles * 3];
		int[] places = new int[1024];
		int all = 0;
		for (int i = 0; i < corners.length; i++)
		{
			if ((flat[i * 3 + 2] & 0xFFFFFF) == 0)
			{
				continue;
			}
			final int x = Math.round((Float.intBitsToFloat(flat[i * 3]) + first) * PARTS), y = Math.round((Float.intBitsToFloat(flat[i * 3 + 1]) + first) * PARTS);
			if (x < 0 || y < 0 || x >= side || y >= side)
			{
				return to;
			}
			final int at = at(x, y);
			if (numbers[at] == 0)
			{
				numbers[at] = ++all;
				if (all == places.length)
				{
					places = Arrays.copyOf(places, all * 2);
				}
				places[all] = at;
			}
			corners[i] = numbers[at];
		}

		// Which edges are between two colours, or colour and ground
		final int room = Math.max(16, Integer.highestOneBit(triangles * 3 + 1) * 4);
		final long[] edges = new long[room];
		final int[] colours = new int[room];
		final byte[] kinds = new byte[room];
		for (int i = 0; i < corners.length; i++)
		{
			final int a = corners[i], b = corners[i % 3 == 2 ? i - 2 : i + 1], colour = flat[i * 3 + 2];
			if (a == 0 || a == b)
			{
				continue;
			}
			final long edge = (long) Math.min(a, b) << 32 | Math.max(a, b);
			int slot = (int) (edge * 0x9E3779B97F4A7C15L >>> 40) & room - 1;
			while (kinds[slot] != 0 && edges[slot] != edge)
			{
				slot = slot + 1 & room - 1;
			}
			if (kinds[slot] == 0)
			{
				edges[slot] = edge;
				colours[slot] = colour;
				kinds[slot] = OUTER;
			}
			else
			{
				kinds[slot] = colours[slot] != colour ? BETWEEN : kinds[slot] == OUTER ? INNER : kinds[slot];
			}
		}

		// Corners with an edge on two sides may move
		final int[] ends = new int[all + 1], one = new int[all + 1], other = new int[all + 1];
		for (int slot = 0; slot < room; slot++)
		{
			if (kinds[slot] == 0)
			{
				continue;
			}
			final int a = (int) (edges[slot] >>> 32), b = (int) edges[slot];
			between(places[a], places[b], numbers);
			if (kinds[slot] != INNER)
			{
				end(ends, one, other, a, b);
				end(ends, one, other, b, a);
			}
		}
		final float[] fromX = new float[all + 1], fromY = new float[all + 1];
		// Their triangles, one after the other: next[] is by corner of a triangle
		final int[] firsts = new int[all + 1], next = new int[corners.length];
		for (int i = 1; i <= all; i++)
		{
			fromX[i] = (float) (places[i] / side) / PARTS;
			fromY[i] = (float) (places[i] % side) / PARTS;
			if (ends[i] != 2 || fixed[places[i]])
			{
				ends[i] = 0;
			}
		}
		for (int i = 0; i < corners.length; i++)
		{
			if (corners[i] != 0)
			{
				next[i] = firsts[corners[i]];
				firsts[corners[i]] = i + 1;
			}
		}

		final float[] x = fromX.clone(), y = fromY.clone(), newX = new float[all + 1], newY = new float[all + 1];
		for (float step : STEPS)
		{
			for (int i = 1; i <= all; i++)
			{
				if (ends[i] != 0)
				{
					final float dx = x[i] + step * ((x[one[i]] + x[other[i]]) / 2 - x[i]) - fromX[i], dy = y[i] + step * ((y[one[i]] + y[other[i]]) / 2 - y[i]) - fromY[i];
					final float back = Math.min(1, FARTHEST / Math.max(1e-6f, (float) Math.sqrt(dx * dx + dy * dy)));
					newX[i] = fromX[i] + dx * back;
					newY[i] = fromY[i] + dy * back;
				}
			}
			for (int i = 1; i <= all; i++)
			{
				if (ends[i] != 0)
				{
					move(i, x, y, newX[i], newY[i], fromX, fromY, corners, firsts, next);
				}
			}
		}
		for (int i = 0; i < corners.length; i++)
		{
			if (ends[corners[i]] != 0)
			{
				to[i * 3] = Float.floatToRawIntBits(x[corners[i]] - first);
				to[i * 3 + 1] = Float.floatToRawIntBits(y[corners[i]] - first);
			}
		}
		return to;
	}

	private static void end(int[] ends, int[] one, int[] other, int a, int b)
	{
		(ends[a]++ == 0 ? one : other)[a] = b;
	}

	/** A corner of another triangle in the middle of an edge: all three stay, or there would be a gap. */
	private void between(int a, int b, int[] numbers)
	{
		final int ax = a / side, ay = a % side, dx = b / side - ax, dy = b % side - ay;
		int parts = Math.abs(dx), rest = Math.abs(dy);
		while (rest != 0)
		{
			final int left = parts % rest;
			parts = rest;
			rest = left;
		}
		for (int i = 1; i < parts; i++)
		{
			final int at = at(ax + dx / parts * i, ay + dy / parts * i);
			if (numbers[at] != 0)
			{
				fixed[a] = fixed[b] = fixed[at] = true;
			}
		}
	}

	/** As far as none of its triangles turns over. */
	private static void move(int i, float[] x, float[] y, float newX, float newY, float[] fromX, float[] fromY, int[] corners, int[] firsts, int[] next)
	{
		final float oldX = x[i], oldY = y[i];
		for (int tries = 0; tries < 4; tries++)
		{
			x[i] = newX;
			y[i] = newY;
			boolean good = true;
			for (int t = firsts[i]; good && t != 0; t = next[t - 1])
			{
				final int a = (t - 1) / 3 * 3;
				good = area(x, y, corners, a) * Math.signum(area(fromX, fromY, corners, a)) >= LEAST;
			}
			if (good)
			{
				return;
			}
			newX = (oldX + newX) / 2;
			newY = (oldY + newY) / 2;
		}
		x[i] = oldX;
		y[i] = oldY;
	}

	private static float area(float[] x, float[] y, int[] corners, int at)
	{
		final int a = corners[at], b = corners[at + 1], c = corners[at + 2];
		return (x[b] - x[a]) * (y[c] - y[a]) - (y[b] - y[a]) * (x[c] - x[a]);
	}
}
