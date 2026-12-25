package com.rescanta.gpumarkers;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.GroundObject;
import net.runelite.api.IndexedSprite;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Point;
import net.runelite.api.Scene;
import net.runelite.api.SceneTileModel;
import net.runelite.api.SceneTilePaint;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.WallObject;

/**
 * What is on the minimap and stays there: ground, paths, water, walls, doors, symbols and icons. Read from the map by the
 * rules the game paints its own by, but kept as shapes instead of pixels. Places are in tiles of the scene.
 */
final class MapSheet
{
	/** Of tiles along a side: the parts in which the game reports changes. */
	static final int ZONE = 8;
	static final int WALL = 0xFFF4F4F4, DOOR = 0xFFEE1818;
	private static final int BLACK = 0xFF000000;

	/** Of a tile: hidden from the map of its own plane, or shown on that of the plane below. */
	private static final int NOT_HERE = 24, ON_BELOW = 8;
	/** Walls along one side or two, and a corner post. As an object: a wall from corner to corner. */
	private static final int SIDE = 0, TWO_SIDES = 2, POST = 3, DIAGONAL = 9;
	/** Of an object's hash: nothing can be done with it. */
	private static final long PLAIN = 1 << 19;
	/** How far the ground is continued under paths and water, whose edges are drawn exactly. */
	private static final int UNDER = 4;

	/** For each shape of a tile, which of its triangles have the colour of the path. */
	private static final boolean[][] PATH = {
		{true, true, true, true},
		{false, true},
		{false, false, true},
		{false, false, true},
		{false, true, true},
		{false, true, true},
		{false, false, true, true},
		{false, false, false, true},
		{false, true, true, true},
		{false, false, false, true, true, true},
		{true, true, true, false, false, false},
		{true, true, false, false, false, false}
	};

	/** Symbols that are part of something larger, or lie on the floor: they turn with the map. Trees, rocks and the like stay upright. */
	private static final BitSet TURNING = new BitSet();

	static
	{
		for (int[] r : new int[][]{{7, 7}, {13, 13}, {16, 19}, {31, 31}, {42, 46}, {48, 53}, {55, 63}, {69, 70}, {72, 75}, {104, 105}, {112, 113},
			{124, 124}, {126, 127}, {138, 139}, {160, 189}, {200, 200}})
		{
			TURNING.set(r[0], r[1] + 1);
		}
	}

	/** Records for the graphics card. */
	static final class Records
	{
		int[] data = new int[256];
		int count;

		void clear()
		{
			count = 0;
		}

		void add(float f)
		{
			add(Float.floatToRawIntBits(f));
		}

		void add(int i)
		{
			if (count == data.length)
			{
				data = Arrays.copyOf(data, count * 2);
			}
			data[count++] = i;
		}

		void add(Records r)
		{
			if (count + r.count > data.length)
			{
				data = Arrays.copyOf(data, Math.max(data.length * 2, count + r.count));
			}
			System.arraycopy(r.data, 0, data, count, r.count);
			count += r.count;
		}
	}

	/** Pictures by number, for symbols and icons. */
	interface Pictures
	{
		int symbol(int id);

		int icon(int id);
	}

	/** What stands on the 8 x 8 tiles of a zone. */
	private static final class Zone
	{
		private final Records walls = new Records(), symbols = new Records(), icons = new Records();
	}

	/** Of an object: symbol, icon, tiles east and north, and whether something can be done with it: 0, 1, or for some it depends. */
	private static final int SYMBOL = 0, ICON = 1, WIDE = 2, DEEP = 3, ACTIONS = 4, DEPENDS = 2;

	private final Client client;
	private final Pictures pictures;
	private final Executor aside;
	private final Map<Integer, int[]> kinds = new HashMap<>();

	private Tile[][][] tiles;
	private byte[][][] settings;
	private IndexedSprite[] signs;
	private int plane;
	/** Tiles along a side, and where scene tile 0 is. */
	int size, first;
	private Zone[] zones = {};
	private int zonesWide;

	/** One colour a tile, rows from south to north. */
	int[] ground = {};
	/** Triangles over it, three records of x, y and colour. */
	final Records flat = new Records();
	/** The same without stairs at their edges, a little later. */
	private volatile Records smooth;
	/** From x, y to x, y, and colour. */
	final Records walls = new Records();
	/** Middle x, y; from there to its lower left and its size, in quarter tiles for symbols and in pixels for icons; picture; whether it stays upright. */
	final Records symbols = new Records(), icons = new Records();
	/** Something above is new, for the graphics card. */
	boolean newGround, newFlat, newThings;
	private boolean zoneChanged;
	private boolean[] changed = {};

	/** Aside: for work that takes a few ms and does not touch the game. */
	MapSheet(Client client, Pictures pictures, Executor aside)
	{
		this.client = client;
		this.pictures = pictures;
		this.aside = aside;
	}

	/** All of it, for a new map or plane. */
	void read(Scene scene, int plane)
	{
		tiles = scene.getExtendedTiles();
		settings = scene.getExtendedTileSettings();
		signs = client.getMapScene();
		this.plane = plane;
		size = tiles[0].length;
		first = (size - scene.getTiles()[0].length) / 2;
		final MapEdges edges = new MapEdges(size, first);
		ground(scene.getOverlayIds(), edges);
		zonesWide = (size + ZONE - 1) / ZONE;
		zones = new Zone[zonesWide * zonesWide];
		changed = new boolean[zones.length];
		for (int i = 0; i < zones.length; i++)
		{
			things(zones[i] = new Zone(), i / zonesWide, i % zonesWide);
		}
		gather();
		newGround = newFlat = true;
		smooth(edges);
	}

	private void smooth(MapEdges edges)
	{
		for (Zone z : zones)
		{
			for (int i = 0; i < z.walls.count; i += 5)
			{
				edges.wall(z.walls.data[i], z.walls.data[i + 1], z.walls.data[i + 2], z.walls.data[i + 3]);
			}
		}
		final Records to = new Records(), now = new Records();
		synchronized (this)
		{
			smooth = now;
		}
		final int[] from = Arrays.copyOf(flat.data, flat.count);
		aside.execute(() ->
		{
			to.data = edges.smooth(from, from.length);
			to.count = from.length;
			synchronized (this)
			{
				// Not if another map has been read since
				if (smooth == now)
				{
					smooth = to;
				}
			}
		});
	}

	/** What is to be drawn over the ground, if it is something new. */
	Records newFlat()
	{
		final Records r;
		synchronized (this)
		{
			r = smooth;
			if (r != null && r.count > 0)
			{
				smooth = null;
				newFlat = false;
				return r;
			}
		}
		final boolean raw = newFlat;
		newFlat = false;
		return raw ? flat : null;
	}

	void forget()
	{
		synchronized (this)
		{
			smooth = null;
		}
		tiles = null;
		settings = null;
		zones = new Zone[0];
		changed = new boolean[0];
		zoneChanged = false;
		newGround = newFlat = newThings = false;
	}

	/** Something in this zone was put up or taken away. */
	void zoneChanged(int x, int y)
	{
		final int i = x * zonesWide + y;
		if (x >= 0 && y >= 0 && y < zonesWide && i < changed.length)
		{
			changed[i] = zoneChanged = true;
		}
	}

	/** Reads again what has changed. */
	void update()
	{
		if (!zoneChanged)
		{
			return;
		}
		zoneChanged = false;
		for (int i = 0; i < changed.length; i++)
		{
			if (changed[i])
			{
				changed[i] = false;
				things(zones[i], i / zonesWide, i % zonesWide);
			}
		}
		gather();
	}

	private void gather()
	{
		walls.clear();
		symbols.clear();
		icons.clear();
		straight.clear();
		up.clear();
		down.clear();
		for (Zone z : zones)
		{
			for (int i = 0; i < z.walls.count; i += 5)
			{
				join(z.walls.data, i);
			}
			symbols.add(z.symbols);
			icons.add(z.icons);
		}
		straight.done();
		up.done();
		down.done();
		// Doors over walls
		for (boolean doors : new boolean[]{false, true})
		{
			joined(straight, doors, 0, 0);
			joined(up, doors, 1, 0);
			joined(down, doors, 0, 1);
		}
		newThings = true;
	}

	/** Walls in a row become one line, so that their ends do not show. Diagonal ones as if they were straight: at x, in the row where they would cross x = 0. */
	private final MapMarks straight = new MapMarks(), up = new MapMarks(), down = new MapMarks();

	private void join(int[] wall, int i)
	{
		final int x0 = wall[i], y0 = wall[i + 1], x1 = wall[i + 2], y1 = wall[i + 3], argb = wall[i + 4];
		if (x0 == x1 && y0 == y1)
		{
			line(walls, x0, y0, x1, y1, argb);
		}
		else if (x0 == x1 || y0 == y1)
		{
			straight.line(x0, y0, x1, y1, argb);
		}
		else if (y1 > y0)
		{
			up.line(x0, y0 - x0, x1, y0 - x0, argb);
		}
		else
		{
			down.line(x0, y0 + x0, x1, y0 + x0, argb);
		}
	}

	/** Up, down: how much y changes with x, one of them 1 for diagonals. */
	private void joined(MapMarks from, boolean doors, int up, int down)
	{
		for (MapMarks.Lines[] all : from.lines().values())
		{
			for (MapMarks.Lines l : all)
			{
				for (int i = 0; (l.argb == DOOR) == doors && i < l.count * 4; i += 4)
				{
					final int x0 = l.ends[i], x1 = l.ends[i + 2], slope = up - down;
					line(walls, x0, l.ends[i + 1] + slope * x0, x1, l.ends[i + 3] + slope * x1, l.argb);
				}
			}
		}
	}

	/** The levels whose tile is on the map of this plane: its own, and the one above where that belongs to it, like a bridge. */
	private boolean shown(int level, int x, int y)
	{
		return level < tiles.length && tiles[level][x][y] != null
			&& (level == plane ? (settings[level][x][y] & NOT_HERE) == 0 : (settings[level][x][y] & ON_BELOW) != 0);
	}

	// ---- ground

	private void ground(short[][][] overlays, MapEdges edges)
	{
		flat.clear();
		ground = new int[size * size];
		int[] unknown = new int[size * size];
		int unknowns = 0;
		for (int x = 0; x < size; x++)
		{
			// Where nothing is, squares in a row become one
			int from = -1;
			for (int y = 0; y < size; y++)
			{
				int square = 0;
				boolean any = false;
				for (int level = plane; level <= plane + 1; level++)
				{
					if (!shown(level, x, y))
					{
						continue;
					}
					final Tile tile = tiles[level][x][y];
					final SceneTilePaint paint = tile.getSceneTilePaint();
					final SceneTileModel model = paint == null ? tile.getSceneTileModel() : null;
					// Black is written as 1, 0 is nothing
					final int rgb = paint != null ? paint.getRBG() & 0xFFFFFF : model != null ? model.getModelUnderlay() & 0xFFFFFF : 0;
					if (rgb > 1)
					{
						if (level == plane && (model != null || overlays[level][x][y] == 0))
						{
							ground[y * size + x] = rgb | BLACK;
						}
						else
						{
							square = rgb | BLACK;
						}
						any = true;
					}
					if (model != null)
					{
						// On the level above, nothing lets the one below show
						if (rgb <= 1 && level == plane)
						{
							square = BLACK;
						}
						// The square has to lie below its path
						if (square != 0)
						{
							square(x, y, 1, square);
							square = 0;
						}
						path(model);
						any = true;
					}
				}
				if (square != 0)
				{
					square(x, y, 1, square);
				}
				if (ground[y * size + x] == 0)
				{
					unknown[unknowns++] = y * size + x;
				}
				if (!any && from < 0)
				{
					from = y;
				}
				if (from >= 0 && (any || y == size - 1))
				{
					final int deep = (any ? y : size) - from;
					square(x, from, deep, BLACK);
					edges.nothing(x, from, deep);
					from = -1;
				}
			}
		}
		continueUnder(unknown, unknowns);
	}

	private void square(int x, int y, int deep, int argb)
	{
		corner(x, y, argb);
		corner(x + 1, y, argb);
		corner(x + 1, y + deep, argb);
		corner(x, y, argb);
		corner(x + 1, y + deep, argb);
		corner(x, y + deep, argb);
	}

	private void corner(float x, float y, int argb)
	{
		flat.add(x - first);
		flat.add(y - first);
		flat.add(argb);
	}

	private void path(SceneTileModel model)
	{
		final int rgb = model.getModelOverlay() & 0xFFFFFF, shape = model.getShape() - 1;
		if (rgb == 0 || shape < 0 || shape >= PATH.length)
		{
			return;
		}
		final boolean[] is = PATH[shape];
		final int[] x = model.getVertexX(), y = model.getVertexZ(), a = model.getFaceX(), b = model.getFaceY(), c = model.getFaceZ();
		for (int i = 0; i < is.length && i < a.length; i++)
		{
			if (is[i])
			{
				for (int j : new int[]{a[i], b[i], c[i]})
				{
					flat.add(x[j] / 128f);
					flat.add(y[j] / 128f);
					flat.add(rgb | BLACK);
				}
			}
		}
	}

	/** Under paths and water the ground goes on in the colours beside it, so that smoothing it mixes in nothing strange. */
	private void continueUnder(int[] unknown, int count)
	{
		final int[] found = new int[count];
		for (int pass = 0; pass < UNDER && count > 0; pass++)
		{
			int left = 0;
			for (int i = 0; i < count; i++)
			{
				final int at = unknown[i], x = at % size, y = at / size;
				int r = 0, g = 0, b = 0, n = 0;
				for (int j = Math.max(0, y - 1); j <= Math.min(size - 1, y + 1); j++)
				{
					for (int k = Math.max(0, x - 1); k <= Math.min(size - 1, x + 1); k++)
					{
						final int c = ground[j * size + k];
						if (c != 0)
						{
							r += c >> 16 & 0xFF;
							g += c >> 8 & 0xFF;
							b += c & 0xFF;
							n++;
						}
					}
				}
				found[i] = n == 0 ? 0 : BLACK | r / n << 16 | g / n << 8 | b / n;
			}
			for (int i = 0; i < count; i++)
			{
				if (found[i] != 0)
				{
					ground[unknown[i]] = found[i];
				}
				else
				{
					unknown[left++] = unknown[i];
				}
			}
			count = left;
		}
	}

	// ---- things

	private void things(Zone to, int zoneX, int zoneY)
	{
		to.walls.clear();
		to.symbols.clear();
		to.icons.clear();
		for (int x = zoneX * ZONE; x < Math.min(size, (zoneX + 1) * ZONE); x++)
		{
			for (int y = zoneY * ZONE; y < Math.min(size, (zoneY + 1) * ZONE); y++)
			{
				for (int level = plane; level <= plane + 1; level++)
				{
					if (shown(level, x, y))
					{
						things(to, tiles[level][x][y], x - first, y - first);
					}
				}
			}
		}
	}

	private void things(Zone to, Tile tile, int x, int y)
	{
		final WallObject wall = tile.getWallObject();
		if (wall != null)
		{
			final int[] kind = resolvedKind(wall.getId());
			if (kind[SYMBOL] >= 0)
			{
				final boolean turned = (wall.getConfig() >> 6 & 1) != 0;
				symbol(to, kind, turned ? kind[DEEP] : kind[WIDE], turned ? kind[WIDE] : kind[DEEP], x, y);
			}
			else
			{
				wall(to.walls, wall.getConfig(), x, y, colour(wall));
			}
		}
		for (GameObject o : tile.getGameObjects())
		{
			if (o == null)
			{
				continue;
			}
			final int[] kind = (o.getConfig() & 31) == DIAGONAL ? null : resolvedKind(o.getId());
			if (kind != null && kind[SYMBOL] < 0)
			{
				continue;
			}
			// Large ones are on each of their tiles
			final Point min = o.getSceneMinLocation();
			if (min.getX() != x || min.getY() != y)
			{
				continue;
			}
			final int[] resolved = kind != null ? kind : resolvedKind(o.getId());
			if (resolved[SYMBOL] >= 0)
			{
				symbol(to, resolved, o.sizeX(), o.sizeY(), x, y);
			}
			else if ((o.getConfig() >> 6 & 1) == 0)
			{
				whole(to.walls, x, y, x + 1, y + 1, colour(o));
			}
			else
			{
				whole(to.walls, x, y + 1, x + 1, y, colour(o));
			}
		}
		final GroundObject ground = tile.getGroundObject();
		if (ground != null)
		{
			final int[] kind = resolvedKind(ground.getId());
			final boolean turned = (ground.getConfig() >> 6 & 1) != 0;
			final int wideTiles = turned ? kind[DEEP] : kind[WIDE], deepTiles = turned ? kind[WIDE] : kind[DEEP];
			if (kind[SYMBOL] >= 0)
			{
				symbol(to, kind, wideTiles, deepTiles, x, y);
			}
			if (kind[ICON] >= 0)
			{
				final int picture = pictures.icon(kind[ICON]);
				if (picture >= 0)
				{
					sprite(to.icons, x + wideTiles / 2f, y + deepTiles / 2f, -7.5f, -7.5f, 15, 15, picture, true);
				}
			}
		}
	}

	private static void wall(Records to, int config, int x, int y, int argb)
	{
		final int type = config & 31, turned = config >> 6 & 3;
		if (type == SIDE || type == TWO_SIDES)
		{
			side(to, turned, x, y, argb);
		}
		if (type == TWO_SIDES)
		{
			side(to, turned + 1 & 3, x, y, argb);
		}
		if (type == POST)
		{
			// North-west, then clockwise
			final int cx = turned == 1 || turned == 2 ? x + 1 : x, cy = turned < 2 ? y + 1 : y;
			whole(to, cx, cy, cx, cy, argb);
		}
	}

	/** West, then clockwise. */
	private static void side(Records to, int which, int x, int y, int argb)
	{
		switch (which)
		{
			case 0:
				whole(to, x, y, x, y + 1, argb);
				break;
			case 1:
				whole(to, x, y + 1, x + 1, y + 1, argb);
				break;
			case 2:
				whole(to, x + 1, y, x + 1, y + 1, argb);
				break;
			default:
				whole(to, x, y, x + 1, y, argb);
		}
	}

	/** In whole tiles, as join() wants it. */
	private static void whole(Records to, int x0, int y0, int x1, int y1, int argb)
	{
		to.add(x0);
		to.add(y0);
		to.add(x1);
		to.add(y1);
		to.add(argb);
	}

	static void line(Records to, float x0, float y0, float x1, float y1, int argb)
	{
		to.add(x0);
		to.add(y0);
		to.add(x1);
		to.add(y1);
		to.add(argb);
	}

	/** In the middle of its object, moved by what the picture says. */
	private void symbol(Zone to, int[] kind, int wideTiles, int deepTiles, int x, int y)
	{
		final IndexedSprite sign = signs == null || kind[SYMBOL] >= signs.length ? null : signs[kind[SYMBOL]];
		final int picture = sign == null || sign.getWidth() * sign.getHeight() == 0 ? -1 : pictures.symbol(kind[SYMBOL]);
		if (picture >= 0)
		{
			// The game places the part that is not empty, in whole quarters of a tile
			final int left = (wideTiles * 4 - sign.getWidth()) / 2, top = (deepTiles * 4 - sign.getHeight()) / 2;
			final int wide = sign.getOriginalWidth(), high = sign.getOriginalHeight();
			sprite(to.symbols, x + wideTiles / 2f, y + deepTiles / 2f, left - wideTiles * 2, deepTiles * 2 - top - high, wide, high, picture, !TURNING.get(kind[SYMBOL]));
		}
	}

	static void sprite(Records to, float x, float y, float left, float below, float wide, float high, int picture, boolean upright)
	{
		to.add(x);
		to.add(y);
		to.add(left);
		to.add(below);
		to.add(wide);
		to.add(high);
		to.add((float) picture);
		to.add(upright ? 1f : 0f);
	}

	/** Doors, gates and the like. Outside the scene the game does not tell them apart, but we can. */
	private int colour(TileObject o)
	{
		return (o.getHash() & PLAIN) == 0 || outside(o) && useful(o.getId()) ? DOOR : WALL;
	}

	private boolean outside(TileObject o)
	{
		final int x = o.getX(), y = o.getY(), far = (size - 2 * first) * 128;
		return x < 0 || y < 0 || x >= far || y >= far;
	}

	/** Whether something can be done with it. */
	private boolean useful(int id)
	{
		return resolvedKind(id)[ACTIONS] == 1;
	}

	/** Follows impostor definitions so varbit-transformed objects show their current symbol, icon and actions. */
	private int[] resolvedKind(int id)
	{
		final int[] base = kind(id);
		if (base[ACTIONS] != DEPENDS)
		{
			return base;
		}
		final ObjectComposition def = client.getObjectDefinition(id);
		final ObjectComposition now = def == null || def.getImpostorIds() == null ? null : def.getImpostor();
		return now != null && now.getId() != id ? kind(now.getId()) : base;
	}

	private static boolean actions(ObjectComposition c)
	{
		if (c.getActions() != null)
		{
			for (String s : c.getActions())
			{
				if (s != null)
				{
					return true;
				}
			}
		}
		return false;
	}

	private int[] kind(int id)
	{
		int[] kind = kinds.get(id);
		if (kind == null)
		{
			final ObjectComposition c = client.getObjectDefinition(id);
			kind = c == null ? new int[]{-1, -1, 1, 1, 0} : new int[]{c.getMapSceneId(), c.getMapIconId(), c.getSizeX(), c.getSizeY(),
				c.getImpostorIds() != null ? DEPENDS : actions(c) ? 1 : 0};
			kinds.put(id, kind);
		}
		return kind;
	}
}
