package com.rescanta.gpumarkers;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns marks into pieces that do not overlap. Marks of one network share their sides: two tiles of the same
 * colour have one line between them, two of different colours one each, next to each other. Networks cover
 * each other in the order they are added.
 */
final class Network
{
	/** Nobody sees a colour this faint, out of 255. */
	static final int INVISIBLE = 1;
	private static final float TILE = 128;

	private static final int EAST = 0, NORTH = 1, WEST = 2, SOUTH = 3;

	/** Along x (from the corner east) or along y (north). Left and right as seen going that way. */
	private static final class Side
	{
		private final int level, x, y;
		private final boolean alongX;
		private int left, right;
		private float leftWidth, rightWidth;

		private Side(int level, int x, int y, boolean alongX)
		{
			this.level = level;
			this.x = x;
			this.y = y;
			this.alongX = alongX;
		}
	}

	private final Ground ground;
	private final Pieces out;
	private final Map<Integer, Side> sides = new HashMap<>();

	private Network(Ground ground, Pieces out)
	{
		this.ground = ground;
		this.out = out;
	}

	static void add(List<Mark> marks, Ground ground, Pieces out)
	{
		new Network(ground, out).add(marks);
	}

	private void add(List<Mark> marks)
	{
		// Fills first: borders lie on them
		for (Mark m : marks)
		{
			if (!ground.has(m.x, m.y))
			{
				continue;
			}
			final int l = ground.level(m.plane, m.x, m.y);
			if (m.fill >>> 24 > INVISIBLE)
			{
				out.fill(corner(l, m.x, m.y), corner(l, m.x + 1, m.y), corner(l, m.x, m.y + 1), corner(l, m.x + 1, m.y + 1), m.fill);
			}
			if (m.line >>> 24 > INVISIBLE && m.width > 0)
			{
				border(m, l);
			}
		}
		for (Side s : sides.values())
		{
			share(s);
		}
		for (Side s : sides.values())
		{
			halves(s);
		}
	}

	private float[] corner(int level, int x, int y)
	{
		return new float[]{x * TILE, ground.height(level, x, y), y * TILE};
	}

	private static int key(int level, int x, int y, boolean alongX)
	{
		return level << 25 | (alongX ? 1 : 0) << 24 | x + 512 << 12 | y + 512;
	}

	private Side side(int level, int x, int y, boolean alongX)
	{
		return sides.computeIfAbsent(key(level, x, y, alongX), k -> new Side(level, x, y, alongX));
	}

	private void border(Mark m, int level)
	{
		if ((m.sides & Mark.SOUTH) != 0)
		{
			left(side(level, m.x, m.y, true), m);
		}
		if ((m.sides & Mark.NORTH) != 0)
		{
			right(side(level, m.x, m.y + 1, true), m);
		}
		if ((m.sides & Mark.WEST) != 0)
		{
			right(side(level, m.x, m.y, false), m);
		}
		if ((m.sides & Mark.EAST) != 0)
		{
			left(side(level, m.x + 1, m.y, false), m);
		}
	}

	private static void left(Side s, Mark m)
	{
		s.left = m.line;
		s.leftWidth = m.width;
	}

	private static void right(Side s, Mark m)
	{
		s.right = m.line;
		s.rightWidth = m.width;
	}

	/** From the borders of the two tiles to what each half of the line looks like. */
	private static void share(Side s)
	{
		if (s.leftWidth == 0)
		{
			s.left = s.right;
			s.leftWidth = s.rightWidth;
		}
		else if (s.rightWidth == 0)
		{
			s.right = s.left;
			s.rightWidth = s.leftWidth;
		}
		else if (s.left != s.right)
		{
			// Each its whole width, on its own side
			return;
		}
		s.leftWidth = s.rightWidth = Math.max(s.leftWidth, s.rightWidth) / 2;
	}

	private void halves(Side s)
	{
		final int bx = s.x + (s.alongX ? 1 : 0), by = s.y + (s.alongX ? 0 : 1);
		final float[] a = corner(s.level, s.x, s.y), b = corner(s.level, bx, by);
		final int fromA = s.alongX ? EAST : NORTH, fromB = s.alongX ? WEST : SOUTH;
		half(s, a, b, bx, by, fromA, fromB, true);
		half(s, a, b, bx, by, fromA, fromB, false);
	}

	private void half(Side s, float[] a, float[] b, int bx, int by, int fromA, int fromB, boolean left)
	{
		final int turn = left ? 1 : 3;
		// Around a the next line counterclockwise is on the left; around b, looking back, clockwise
		float[] atA = a, atB = b;
		float widthAtA = Pieces.END, widthAtB = Pieces.END;
		for (int i = 1; i < 4; i++)
		{
			final int d = (fromA + turn * i) % 4;
			final Side n = at(s.level, s.x, s.y, d);
			if (n != null)
			{
				atA = end(s.level, s.x, s.y, d);
				widthAtA = facing(n, d, !left);
				break;
			}
		}
		for (int i = 1; i < 4; i++)
		{
			final int d = (fromB + (4 - turn) * i) % 4;
			final Side n = at(s.level, bx, by, d);
			if (n != null)
			{
				atB = end(s.level, bx, by, d);
				widthAtB = facing(n, d, left);
				break;
			}
		}
		out.half(a, b, atA, atB, left, left ? s.leftWidth : s.rightWidth, widthAtA, widthAtB, left ? s.left : s.right);
	}

	/** The line from this corner in this direction. */
	private Side at(int level, int x, int y, int direction)
	{
		switch (direction)
		{
			case EAST:
				return sides.get(key(level, x, y, true));
			case NORTH:
				return sides.get(key(level, x, y, false));
			case WEST:
				return sides.get(key(level, x - 1, y, true));
			default:
				return sides.get(key(level, x, y - 1, false));
		}
	}

	private float[] end(int level, int x, int y, int direction)
	{
		return corner(level, x + (direction == EAST ? 1 : direction == WEST ? -1 : 0), y + (direction == NORTH ? 1 : direction == SOUTH ? -1 : 0));
	}

	/** Width of the half on the left or right, looking from the corner in this direction. */
	private static float facing(Side s, int direction, boolean left)
	{
		final boolean along = direction == EAST || direction == NORTH;
		return left == along ? s.leftWidth : s.rightWidth;
	}
}
