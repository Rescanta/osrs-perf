package com.rescanta.gpumarkers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.runelite.api.WorldView;

/**
 * Collects marks for the graphics card. There are two: one worked out only when marks change, one anew for every
 * frame. Later marks cover earlier ones; labels are above everything. Makes no garbage except for tiles().
 */
public final class Layer
{
	/** How a border is drawn. */
	public enum Style
	{
		WHOLE,
		/** Corners, and dashes in between. */
		DASHES,
		CORNERS
	}

	private static final float TILE = 128;
	/** In place of a height: off the map or too far away. */
	private static final float NOWHERE = Float.MAX_VALUE;

	private Ground ground;
	private WorldView view;
	private Letters letters;
	private float distanceX, distanceY, distance = Float.MAX_VALUE;

	final Pieces pieces = new Pieces();
	private ByteBuffer labels = ByteBuffer.allocateDirect(16 * Letters.SIZE).order(ByteOrder.nativeOrder());

	/** Points around an area, and its cells. */
	private float[][] around = points(64), grid = points(64);
	private float[] xs = new float[16], ys = new float[16];
	private final float[][] ends = points(2);

	private static float[][] points(int count)
	{
		return new float[count][3];
	}

	void start(Ground ground, WorldView view, Letters letters, float x, float y, float distance)
	{
		this.ground = ground;
		this.view = view;
		this.letters = letters;
		distanceX = x;
		distanceY = y;
		this.distance = distance;
		pieces.clear();
		labels.clear();
	}

	public Ground ground()
	{
		return ground;
	}

	public WorldView view()
	{
		return view;
	}

	/** Tiles and tile sides that share their borders. */
	public void tiles(List<Mark> marks)
	{
		Network.add(marks, ground, pieces);
	}

	/** Text in the middle of a tile, like Perspective.getCanvasTextLocation. The colour is drawn solid. */
	public void label(int plane, float x, float y, String text, int rgb)
	{
		label(plane, x, y, 0, text, rgb, Letters.Behind.SHADOW);
	}

	/** Up: so far above the ground, in local units. */
	void label(int plane, float x, float y, int up, String text, int rgb, Letters.Behind behind)
	{
		label(plane, x, y, up, text, rgb, behind, 0, 0);
	}

	/** Right and higher: moved on the screen, in pixels of the font. */
	void label(int plane, float x, float y, int up, String text, int rgb, Letters.Behind behind, int right, int higher)
	{
		final int sceneX = (int) Math.floor(x / TILE), sceneY = (int) Math.floor(y / TILE);
		if (text == null || text.isEmpty() || !ground.has(sceneX, sceneY))
		{
			return;
		}
		if (labels.remaining() < Letters.SIZE)
		{
			final ByteBuffer more = ByteBuffer.allocateDirect(labels.capacity() * 2).order(ByteOrder.nativeOrder());
			labels.flip();
			more.put(labels);
			labels = more;
		}
		Letters.put(labels, x, ground.height(ground.level(plane, sceneX, sceneY), x, y) - up, y, letters.place(text, behind), rgb, right, higher);
	}

	/** Where a text in the middle of its place ends, in pixels of the font to the right of it. */
	int end(String text)
	{
		final int wide = letters.width(text);
		return wide - wide / 2;
	}

	int width(String text)
	{
		return letters.width(text);
	}

	/** Text that changes all the time, letter by letter: every one is drawn only once. From is where it begins. */
	void digits(int plane, float x, float y, int up, String text, int rgb, Letters.Behind behind, int from, int higher)
	{
		for (int i = 0; i < text.length(); i++)
		{
			final String letter = letter(text.charAt(i));
			final int wide = letters.width(letter);
			if (text.charAt(i) != ' ')
			{
				label(plane, x, y, up, letter, rgb, behind, from + wide / 2, higher);
			}
			from += wide;
		}
	}

	private static final String[] LETTERS = new String[128];

	private static String letter(char c)
	{
		if (c >= LETTERS.length)
		{
			return String.valueOf(c);
		}
		if (LETTERS[c] == null)
		{
			LETTERS[c] = String.valueOf(c);
		}
		return LETTERS[c];
	}

	int labelCount()
	{
		return labels.position() / Letters.SIZE;
	}

	ByteBuffer labels()
	{
		final ByteBuffer b = labels.duplicate().order(ByteOrder.nativeOrder());
		b.flip();
		return b;
	}

	/** A square around a point that need not be on the tile grid, such as under an NPC on its way. */
	public void area(int plane, float x, float y, int tiles, int line, int fill, float width, Style style)
	{
		area(plane, x, y, tiles, tiles, line, fill, width, style);
	}

	/** A rectangle so many tiles east-west and south-north, following the ground. */
	public void area(int plane, float x, float y, int tilesX, int tilesY, int line, int fill, float width, Style style)
	{
		final int sceneX = (int) Math.floor(x / TILE), sceneY = (int) Math.floor(y / TILE);
		final float halfX = tilesX * TILE / 2, halfY = tilesY * TILE / 2;
		if (!ground.has(sceneX, sceneY) || Math.max(Math.abs(x - distanceX) - halfX, Math.abs(y - distanceY) - halfY) > distance)
		{
			return;
		}
		final int level = ground.level(plane, sceneX, sceneY);
		int nx = cuts(x - halfX, x + halfX, xs(Math.max(tilesX, tilesY))), ny = cuts(y - halfY, y + halfY, ys);
		if (flat(level, nx, ny))
		{
			xs[1] = xs[nx - 1];
			ys[1] = ys[ny - 1];
			nx = ny = 2;
		}
		if (grid.length < nx * ny)
		{
			grid = points(nx * ny);
		}
		for (int i = 0; i < nx; i++)
		{
			for (int j = 0; j < ny; j++)
			{
				set(grid[i * ny + j], level, xs[i], ys[j]);
			}
		}
		if (fill >>> 24 > Network.INVISIBLE)
		{
			for (int i = 0; i < nx - 1; i++)
			{
				for (int j = 0; j < ny - 1; j++)
				{
					final int at = i * ny + j;
					pieces.fill(grid[at], grid[at + ny], grid[at + 1], grid[at + ny + 1], fill);
				}
			}
		}
		if (line >>> 24 <= Network.INVISIBLE || width <= 0)
		{
			return;
		}
		if (style == Style.WHOLE)
		{
			final int n = 2 * (nx - 1) + 2 * (ny - 1);
			room(n);
			int k = 0;
			for (int i = 0; i < nx - 1; i++)
			{
				copy(grid[i * ny], around[k++]);
			}
			for (int j = 0; j < ny - 1; j++)
			{
				copy(grid[(nx - 1) * ny + j], around[k++]);
			}
			for (int i = nx - 1; i > 0; i--)
			{
				copy(grid[i * ny + ny - 1], around[k++]);
			}
			for (int j = ny - 1; j > 0; j--)
			{
				copy(grid[j], around[k++]);
			}
			closed(n, line, width);
		}
		else
		{
			dashes(level, x - halfX, y - halfY, tilesX, tilesY, line, width, style == Style.CORNERS);
		}
	}

	/** A closed line along tile corners, given in tiles; counterclockwise, one tile side after another. Parts off the map are left out. */
	public void around(int plane, int[] cornerX, int[] cornerY, int count, int line, float width)
	{
		if (line >>> 24 <= Network.INVISIBLE || width <= 0 || count < 3)
		{
			return;
		}
		room(count);
		for (int i = 0; i < count; i++)
		{
			final int x = cornerX[i], y = cornerY[i];
			final float[] p = around[i];
			p[0] = x * TILE;
			p[2] = y * TILE;
			final boolean there = ground.has(x, y) && Math.max(Math.abs(p[0] - distanceX), Math.abs(p[2] - distanceY)) < distance + TILE;
			p[1] = there ? ground.height(ground.level(plane, x, y), x, y) : NOWHERE;
		}
		closed(count, line, width);
	}

	private float[] xs(int tiles)
	{
		if (xs.length < tiles + 3)
		{
			xs = new float[tiles + 3];
			ys = new float[tiles + 3];
		}
		return xs;
	}

	/** Both ends and where the tile grid is crossed: in between the ground is straight. */
	private static int cuts(float from, float to, float[] out)
	{
		int n = 0;
		out[n++] = from;
		for (float at = ((float) Math.floor(from / TILE) + 1) * TILE; at < to; at += TILE)
		{
			out[n++] = at;
		}
		out[n++] = to;
		return n;
	}

	private boolean flat(int level, int nx, int ny)
	{
		final float first = ground.height(level, xs[0], ys[0]);
		for (int i = 0; i < nx; i++)
		{
			for (int j = 0; j < ny; j++)
			{
				if (ground.height(level, xs[i], ys[j]) != first)
				{
					return false;
				}
			}
		}
		return true;
	}

	private void set(float[] p, int level, float x, float y)
	{
		p[0] = x;
		p[1] = ground.height(level, x, y);
		p[2] = y;
	}

	private static void copy(float[] from, float[] to)
	{
		to[0] = from[0];
		to[1] = from[1];
		to[2] = from[2];
	}

	private void room(int count)
	{
		if (around.length < count)
		{
			around = points(count * 2);
		}
	}

	private void closed(int n, int line, float width)
	{
		final float half = width / 2;
		for (int i = 0; i < n; i++)
		{
			final float[] a = around[i], b = around[(i + 1) % n], before = around[(i + n - 1) % n], after = around[(i + 2) % n];
			if (a[1] != NOWHERE && b[1] != NOWHERE)
			{
				segment(a, b, before, after, half, before[1] == NOWHERE ? Pieces.END : half, after[1] == NOWHERE ? Pieces.END : half, line);
			}
		}
	}

	private void segment(float[] a, float[] b, float[] before, float[] after, float half, float atA, float atB, int line)
	{
		pieces.half(a, b, before, after, true, half, atA, atB, line);
		pieces.half(a, b, before, after, false, half, atA, atB, line);
	}

	/** On the ground, so that they stay where they are. Dashes and gaps have the same length, a seventh of a tile. */
	private void dashes(int level, float x, float y, int tilesX, int tilesY, int line, float width, boolean cornersOnly)
	{
		final float half = width / 2, sizeX = tilesX * TILE, sizeY = tilesY * TILE;
		final float stepX = sizeX / (6 * tilesX + 1), stepY = sizeY / (6 * tilesY + 1);
		room(2);
		for (int s = 0; s < 4; s++)
		{
			final boolean alongX = s % 2 == 0;
			final int steps = 6 * (alongX ? tilesX : tilesY) + 1;
			final float step = alongX ? stepX : stepY, other = alongX ? stepY : stepX;
			for (int i = 0; i < steps; i += cornersOnly ? steps - 1 : 2)
			{
				final float[] a = ends[0], b = ends[1];
				edge(a, level, x, y, sizeX, sizeY, s, i * step);
				edge(b, level, x, y, sizeX, sizeY, s, (i + 1) * step);
				final boolean first = i == 0, last = i == steps - 1;
				if (first)
				{
					edge(around[0], level, x, y, sizeX, sizeY, (s + 3) % 4, (alongX ? sizeY : sizeX) - other);
				}
				if (last)
				{
					edge(around[1], level, x, y, sizeX, sizeY, (s + 1) % 4, other);
				}
				segment(a, b, first ? around[0] : a, last ? around[1] : b, half, first ? half : Pieces.END, last ? half : Pieces.END, line);
			}
		}
	}

	/** A point on a side: south, east, north, west, each from its counterclockwise beginning. */
	private void edge(float[] to, int level, float x, float y, float sizeX, float sizeY, int which, float along)
	{
		switch (which)
		{
			case 0:
				set(to, level, x + along, y);
				break;
			case 1:
				set(to, level, x + sizeX, y + along);
				break;
			case 2:
				set(to, level, x + sizeX - along, y + sizeY);
				break;
			default:
				set(to, level, x, y + sizeY - along);
		}
	}
}
