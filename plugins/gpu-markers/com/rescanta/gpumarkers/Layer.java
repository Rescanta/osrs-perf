package com.rescanta.gpumarkers;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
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
	private Icons icons;
	private float distanceX, distanceY, distance = Float.MAX_VALUE;

	final Pieces pieces = new Pieces();
	final Signs signs = new Signs();
	private ByteBuffer labels = ByteBuffer.allocateDirect(16 * Letters.SIZE).order(ByteOrder.nativeOrder());
	private ByteBuffer labelsView = labels.duplicate().order(ByteOrder.nativeOrder());

	/** Points around an area, and its cells. */
	private float[][] around = points(64), grid = points(64);
	private float[] xs = new float[16], ys = new float[16];
	private final float[][] ends = points(2);

	private static float[][] points(int count)
	{
		return new float[count][3];
	}

	void start(Ground ground, WorldView view, Letters letters, Icons icons, float x, float y, float distance)
	{
		this.ground = ground;
		this.view = view;
		this.letters = letters;
		this.icons = icons;
		distanceX = x;
		distanceY = y;
		this.distance = distance;
		pieces.clear();
		signs.clear();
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
		label(plane, x, y, up, text, rgb | 0xFF000000, behind, right, higher, 1);
	}

	/** Size: 1 is that of the font. As see-through as its colour, unlike the others. */
	void label(int plane, float x, float y, int up, String text, int argb, Letters.Behind behind, int right, int higher, float size)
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
			labelsView = labels.duplicate().order(ByteOrder.nativeOrder());
		}
		Letters.put(labels, x, ground.height(ground.level(plane, sceneX, sceneY), x, y) - up, y, letters.place(text, behind), argb, right, higher, size);
	}

	/** A picture with its middle so far above the ground, below the labels. */
	public void picture(int plane, float x, float y, int up, BufferedImage image)
	{
		final int sceneX = (int) Math.floor(x / TILE), sceneY = (int) Math.floor(y / TILE);
		if (image != null && ground.has(sceneX, sceneY))
		{
			signs.picture(x, ground.height(ground.level(plane, sceneX, sceneY), x, y) - up, y, icons.place(image), -(image.getWidth() / 2), -(image.getHeight() / 2));
		}
	}

	/** An arrow that points down to so far above the ground, below the labels. */
	public void pointer(int plane, float x, float y, int up, int argb)
	{
		final int sceneX = (int) Math.floor(x / TILE), sceneY = (int) Math.floor(y / TILE);
		if (ground.has(sceneX, sceneY))
		{
			signs.arrow(x, ground.height(ground.level(plane, sceneX, sceneY), x, y) - up, y, 0, argb);
		}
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

	/** From one line of text to the next, in pixels of the font. */
	int lineHeight()
	{
		return letters.lineHeight();
	}

	/** Text that changes all the time, letter by letter: every one is drawn only once. From is where it begins. */
	void digits(int plane, float x, float y, int up, String text, int rgb, Letters.Behind behind, int from, int higher)
	{
		digits(plane, x, y, up, text, rgb | 0xFF000000, behind, from, higher, 1);
	}

	void digits(int plane, float x, float y, int up, String text, int argb, Letters.Behind behind, int from, int higher, float size)
	{
		for (int i = 0; i < text.length(); i++)
		{
			final String letter = letter(text.charAt(i));
			final int wide = letters.width(letter);
			if (text.charAt(i) != ' ')
			{
				label(plane, x, y, up, letter, argb, behind, from + wide / 2, higher, size);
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
		labelsView.clear().limit(labels.position());
		return labelsView;
	}

	/** A square around a point that need not be on the tile grid, such as under an NPC on its way. */
	public void area(int plane, float x, float y, int tiles, int line, int fill, float width, Style style)
	{
		area(plane, x, y, tiles, tiles, line, fill, width, style, 0);
	}

	/** A square around a point, with optional corner fraction (1 / cornerParts of a tile when style is CORNERS). */
	public void area(int plane, float x, float y, int tiles, int line, int fill, float width, Style style, int cornerParts)
	{
		area(plane, x, y, tiles, tiles, line, fill, width, style, cornerParts);
	}

	/** A rectangle so many tiles east-west and south-north, following the ground. */
	public void area(int plane, float x, float y, int tilesX, int tilesY, int line, int fill, float width, Style style)
	{
		area(plane, x, y, tilesX, tilesY, line, fill, width, style, 0);
	}

	public void area(int plane, float x, float y, int tilesX, int tilesY, int line, int fill, float width, Style style, int cornerParts)
	{
		final int sceneX = (int) Math.floor(x / TILE), sceneY = (int) Math.floor(y / TILE);
		final float halfX = tilesX * TILE / 2, halfY = tilesY * TILE / 2;
		if (!ground.has(sceneX, sceneY) || Math.max(Math.abs(x - distanceX) - halfX, Math.abs(y - distanceY) - halfY) > distance)
		{
			return;
		}
		final int level = ground.level(plane, sceneX, sceneY);
		// Fast path for a single grid-aligned tile (true tiles, tile indicators, items, traps, fishing spots)
		if (tilesX == 1 && tilesY == 1 && style == Style.WHOLE && x - halfX == sceneX * TILE && y - halfY == sceneY * TILE)
		{
			tile(level, sceneX, sceneY, 0, line, fill, width);
			return;
		}
		int nx = cuts(x - halfX, x + halfX, xs(Math.max(tilesX, tilesY))), ny = cuts(y - halfY, y + halfY, ys);
		if (grid.length < nx * ny)
		{
			grid = points(nx * ny);
		}
		// Compute heights once and check flatness in the same pass
		final float first = ground.height(level, xs[0], ys[0]);
		boolean isFlat = true;
		for (int i = 0; i < nx; i++)
		{
			final float gx = xs[i];
			for (int j = 0; j < ny; j++)
			{
				final float[] p = grid[i * ny + j];
				final float gy = ys[j];
				final float h = i == 0 && j == 0 ? first : ground.height(level, gx, gy);
				p[0] = gx;
				p[1] = h;
				p[2] = gy;
				if (h != first)
				{
					isFlat = false;
				}
			}
		}
		if (isFlat && (nx > 2 || ny > 2))
		{
			copy(grid[ny - 1], grid[1]);
			copy(grid[(nx - 1) * ny], grid[2]);
			copy(grid[nx * ny - 1], grid[3]);
			nx = ny = 2;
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
			dashes(level, x - halfX, y - halfY, tilesX, tilesY, line, width, style == Style.CORNERS, cornerParts);
		}
	}

	/** Level: with a bridge already counted. Up: above the ground, in local units. */
	private void tile(int level, int sceneX, int sceneY, int up, int line, int fill, float width)
	{
		final float wx = sceneX * TILE, ex = wx + TILE, sy = sceneY * TILE, ny = sy + TILE;
		final float[] sw = around[0], se = around[1], ne = around[2], nw = around[3];
		sw[0] = wx; sw[1] = ground.height(level, sceneX, sceneY) - up;         sw[2] = sy;
		se[0] = ex; se[1] = ground.height(level, sceneX + 1, sceneY) - up;     se[2] = sy;
		ne[0] = ex; ne[1] = ground.height(level, sceneX + 1, sceneY + 1) - up; ne[2] = ny;
		nw[0] = wx; nw[1] = ground.height(level, sceneX, sceneY + 1) - up;     nw[2] = ny;
		if (fill >>> 24 > Network.INVISIBLE)
		{
			pieces.fill(sw, se, nw, ne, fill);
		}
		if (line >>> 24 > Network.INVISIBLE && width > 0)
		{
			final float half = width / 2;
			segment(sw, se, nw, ne, half, half, half, line);
			segment(se, ne, sw, nw, half, half, half, line);
			segment(ne, nw, se, sw, half, half, half, line);
			segment(nw, sw, ne, se, half, half, half, line);
		}
	}

	/** A whole tile above the ground, such as on the table something lies on. */
	void raised(int plane, int sceneX, int sceneY, int up, int line, int fill, float width)
	{
		if (ground.has(sceneX, sceneY) && Math.max(Math.abs((sceneX + 0.5f) * TILE - distanceX), Math.abs((sceneY + 0.5f) * TILE - distanceY)) - TILE / 2 <= distance)
		{
			tile(ground.level(plane, sceneX, sceneY), sceneX, sceneY, up, line, fill, width);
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
			final boolean there = ground.hasCorner(x, y) && Math.max(Math.abs(p[0] - distanceX), Math.abs(p[2] - distanceY)) < distance + TILE;
			p[1] = there ? ground.height(ground.levelClamped(plane, x, y), x, y) : NOWHERE;
		}
		closed(count, line, width);
	}

	private int wayPlane, wayPoints;

	/** A line from point to point: startWay(), way() for each and endWay(), or endRound() to close it, or fillWay(). */
	void startWay(int plane)
	{
		wayPlane = plane;
		wayPoints = 0;
	}

	/** On the ground, two in a row must not be the same. */
	void way(float x, float y)
	{
		if (around.length <= wayPoints)
		{
			around = Arrays.copyOf(around, around.length * 2);
			for (int i = wayPoints; i < around.length; i++)
			{
				around[i] = new float[3];
			}
		}
		onGround(around[wayPoints++], wayPlane, x, y);
	}

	/** On from the last point along the ground: with a point wherever a side of a tile is crossed, where the ground can bend. */
	void wayTo(float x, float y)
	{
		final float fromX = around[wayPoints - 1][0], fromY = around[wayPoints - 1][2], dx = x - fromX, dy = y - fromY;
		for (float at = next(fromX, fromY, dx, dy, 0); at < 0.9999f; at = next(fromX, fromY, dx, dy, at))
		{
			way(fromX + at * dx, fromY + at * dy);
		}
		way(x, y);
	}

	private static float next(float x, float y, float dx, float dy, float at)
	{
		return Math.min(next(x, dx, at), next(y, dy, at));
	}

	/** How much of the way it is to the next side, from this much on. */
	private static float next(float from, float by, float at)
	{
		// A hair further, or the side it is on counts again
		final double tile = (from + at * by) / TILE;
		return by == 0 ? 1 : (float) ((by > 0 ? Math.floor(tile + 1e-3) + 1 : Math.ceil(tile - 1e-3) - 1) * TILE - from) / by;
	}

	void endWay(int line, float width)
	{
		if (line >>> 24 <= Network.INVISIBLE || width <= 0)
		{
			return;
		}
		final float half = width / 2;
		for (int i = 0; i < wayPoints - 1; i++)
		{
			final boolean first = i == 0, last = i == wayPoints - 2;
			final float[] a = around[i], b = around[i + 1];
			if (a[1] != NOWHERE && b[1] != NOWHERE)
			{
				final float[] before = first ? a : around[i - 1], after = last ? b : around[i + 2];
				segment(a, b, before, after, half, first || before[1] == NOWHERE ? Pieces.END : half, last || after[1] == NOWHERE ? Pieces.END : half, line);
			}
		}
	}

	void endRound(int line, float width)
	{
		if (line >>> 24 > Network.INVISIBLE && width > 0 && wayPoints > 2)
		{
			closed(wayPoints, line, width);
		}
	}

	/** Fills it instead. Without dents, in either direction. */
	void fillWay(int argb)
	{
		if (argb >>> 24 <= Network.INVISIBLE)
		{
			return;
		}
		for (int i = 0; i < wayPoints; i++)
		{
			if (around[i][1] == NOWHERE)
			{
				return;
			}
		}
		// Two triangles a piece, all from the first point
		for (int i = 1; i < wayPoints - 1; i += 2)
		{
			pieces.fill(around[i], around[0], around[i + 1], around[Math.min(i + 2, wayPoints - 1)], argb);
		}
	}

	private void onGround(float[] to, int plane, float x, float y)
	{
		final int sceneX = (int) Math.floor(x / TILE), sceneY = (int) Math.floor(y / TILE);
		to[0] = x;
		to[1] = ground.has(sceneX, sceneY) ? ground.height(ground.level(plane, sceneX, sceneY), x, y) : NOWHERE;
		to[2] = y;
	}

	/** On the ground around a point, as long and as wide as twice its size. Dx, dy: where it points to, of length 1. */
	void arrow(int plane, float x, float y, float dx, float dy, float size, int argb)
	{
		room(3);
		onGround(around[0], plane, x + dx * size, y + dy * size);
		onGround(around[1], plane, x - (dx + dy) * size, y - (dy - dx) * size);
		onGround(around[2], plane, x - (dx - dy) * size, y - (dy + dx) * size);
		if (argb >>> 24 > Network.INVISIBLE && around[0][1] != NOWHERE && around[1][1] != NOWHERE && around[2][1] != NOWHERE)
		{
			pieces.fill(around[0], around[1], around[2], around[2], argb);
		}
	}

	private static final int ROUND = 24;

	/** On the ground. */
	void ring(int plane, float x, float y, float radius, int line, float width)
	{
		startWay(plane);
		for (int i = 0; i < ROUND; i++)
		{
			way(x + radius * (float) Math.cos(2 * Math.PI * i / ROUND), y + radius * (float) Math.sin(2 * Math.PI * i / ROUND));
		}
		endRound(line, width);
	}

	void disc(int plane, float x, float y, float radius, int argb)
	{
		// Its outline first, then strips across it
		ring(plane, x, y, radius, 0, 0);
		for (int i = 0; i < ROUND / 2 - 1; i++)
		{
			final float[] a = around[i], b = around[i + 1], c = around[ROUND - 1 - i], d = around[ROUND - 2 - i];
			if (argb >>> 24 > Network.INVISIBLE && a[1] != NOWHERE && b[1] != NOWHERE && c[1] != NOWHERE && d[1] != NOWHERE)
			{
				pieces.fill(a, b, c, d, argb);
			}
		}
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
	private void dashes(int level, float x, float y, int tilesX, int tilesY, int line, float width, boolean cornersOnly, int cornerParts)
	{
		final float half = width / 2, sizeX = tilesX * TILE, sizeY = tilesY * TILE;
		room(2);
		if (cornersOnly && cornerParts >= 2)
		{
			final float armX = Math.min(sizeX * 0.5f, TILE / (float) cornerParts);
			final float armY = Math.min(sizeY * 0.5f, TILE / (float) cornerParts);
			for (int s = 0; s < 4; s++)
			{
				final boolean alongX = s % 2 == 0;
				final float len = alongX ? sizeX : sizeY, arm = alongX ? armX : armY;
				final float otherLen = alongX ? sizeY : sizeX, otherArm = alongX ? armY : armX;
				final float[] a = ends[0], b = ends[1];
				edge(a, level, x, y, sizeX, sizeY, s, 0);
				edge(b, level, x, y, sizeX, sizeY, s, arm);
				edge(around[0], level, x, y, sizeX, sizeY, (s + 3) % 4, otherLen - otherArm);
				segment(a, b, around[0], b, half, half, Pieces.END, line);

				edge(a, level, x, y, sizeX, sizeY, s, len - arm);
				edge(b, level, x, y, sizeX, sizeY, s, len);
				edge(around[1], level, x, y, sizeX, sizeY, (s + 1) % 4, otherArm);
				segment(a, b, a, around[1], half, Pieces.END, half, line);
			}
			return;
		}
		final float stepX = sizeX / (6 * tilesX + 1), stepY = sizeY / (6 * tilesY + 1);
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
