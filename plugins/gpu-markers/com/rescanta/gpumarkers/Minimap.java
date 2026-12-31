package com.rescanta.gpumarkers;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.BufferProvider;
import net.runelite.api.CameraFocusableEntity;
import net.runelite.api.Client;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.SpriteID;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetInfo;
import net.runelite.client.game.SpriteManager;

/**
 * Paints marks on the minimap. The minimap is a flat picture that the game itself paints with the CPU, as part of the
 * interface, and menus and other overlays go above it; so the graphics card has no part in it. Written straight into
 * that picture, without Java2D, whose cost for each small shape is many times that of its few pixels.
 *
 * Lines are exact to a fraction of a pixel, so they turn and move with the map instead of jumping, and end at its
 * edge. Dots are where the game's own dots are, to the pixel, and look as RuneLite draws them.
 */
public final class Minimap extends MapPainter
{
	private static final int TILE = Perspective.LOCAL_TILE_SIZE, DOT = 4;
	/** Where Compact Orbs has its map, and what tells the game to paint a map there. */
	private static final int APART_IN = InterfaceID.StatBoostsHud.UNIVERSE, MAP = 1338;
	/** On a boat, tiles between the points its place is worked out from. RuneLite rounds them to 1/128 tile. */
	private static final int APART = 16;
	/** In pixels: longer lines are exact, which shows more than a few half covered pixels. */
	private static final int SHORT = 6;
	/** A pixel this far from the middle of a line is not touched (out of 65536), and how fast it is covered from there on: a hard edge, as the map has. */
	private static final int REACH = 52429, EDGE = 638;

	private int[] pixels;
	private int stride, rows;
	/** Where the map is in the picture. */
	private int left, top, wide, high;
	private boolean resized, shaped;
	/** Per pixel of the map, whether it can be seen; the game cuts it round. */
	private boolean[] inside = {};

	/** The middle, in the coordinates of the main map. */
	private int focusX, focusY;
	private double zoom;
	private int sin, cos, reach;
	/** From tiles of the scene to pixels of the map: x and y for a step along x, a step along y, and the start. */
	private float xx, xy, yx, yy, startX, startY;
	private final Way alongX = new Way(), alongY = new Way(), snapped = new Way();
	private boolean straight, placed;

	/** Lines along one side of a tile. All of them have the same slope. */
	private static final class Way
	{
		/** More to the side than up or down. */
		private boolean flat;
		/** Across for each pixel in the longer direction, how much longer than that the line is, and how far across a pixel can be to be touched. */
		private float slope, longer, near;

		private void set(float dx, float dy)
		{
			flat = Math.abs(dx) >= Math.abs(dy);
			slope = flat ? dy / dx : dx / dy;
			longer = (float) Math.sqrt(1 + slope * slope);
			near = longer * REACH / 65536;
		}
	}

	/** How much of each pixel the lines of one colour cover, out of 255, and the box around those that are. */
	private byte[] cover = {};
	private int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1;
	/** Eight pixels at once: most are empty. */
	private static final VarHandle EIGHT = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());

	/** A shape: its pixels from a point on, and how much of each it covers. */
	private static final class Stamp
	{
		private final int count;
		private final int[] x, y, cover;

		private Stamp(BufferedImage of, int left, int top)
		{
			final int width = of.getWidth(), size = width * of.getHeight();
			x = new int[size];
			y = new int[size];
			cover = new int[size];
			int n = 0;
			for (int i = 0; i < size; i++)
			{
				final int c = of.getRGB(i % width, i / width) >>> 24;
				if (c != 0)
				{
					x[n] = left + i % width;
					y[n] = top + i / width;
					cover[n++] = c;
				}
			}
			count = n;
		}
	}

	/** The pixels of the marks that stay, and what they were worked out for. */
	private int[] keptAt = new int[1024], keptColor = new int[1024], keptCover = new int[1024];
	private int kept;
	private boolean keep;
	private float[] keptPlaces = {};
	private boolean[] keptInside;
	private Map<WorldView, Lines[]> keptLines;

	private Stamp dot;
	private Object dotHints;
	private final Map<String, Stamp> texts = new HashMap<>();
	private Font font;
	private Graphics2D graphics;

	private Client client;

	/** Whether there is a minimap in this frame; if not, nothing may be drawn. */
	boolean begin(Client client, SpriteManager sprites, Graphics2D graphics)
	{
		return begin(client, sprites, graphics, null);
	}

	/** Whether there is a minimap in this frame; if not, nothing may be drawn. */
	boolean begin(Client client, SpriteManager sprites, Graphics2D graphics, Widget override)
	{
		this.client = client;
		final boolean resized = client.isResized();
		final Widget map = override != null ? override : widget(client);
		final LocalPoint middle = map == null ? null : middle(client);
		final double zoom = client.getMinimapZoom();
		final BufferProvider picture = client.getBufferProvider();
		if (middle == null || zoom <= 0 || picture == null || picture.getPixels() == null)
		{
			return false;
		}
		if (!shaped || wide != map.getWidth() || high != map.getHeight() || this.resized != resized)
		{
			final BufferedImage mask = mask(client, sprites);
			this.resized = resized;
			shape(map.getWidth(), map.getHeight(), mask);
			// Not loaded yet: round for now, and asked again
			shaped = mask != null;
		}
		final Point at = map.getCanvasLocation();
		begin(picture.getPixels(), picture.getWidth(), picture.getHeight(), at.getX(), at.getY(), middle.getX(), middle.getY(),
			zoom, client.getCameraYawTarget(), graphics);
		return true;
	}

	/** Of the minimap, or null if there is none to be seen. */
	static Widget widget(Client client)
	{
		final Widget map = client.getWidget(!client.isResized() ? WidgetInfo.FIXED_VIEWPORT_MINIMAP_DRAW_AREA
			: client.getVarbitValue(VarbitID.RESIZABLE_STONE_ARRANGEMENT) == 1 ? WidgetInfo.RESIZABLE_MINIMAP_DRAW_AREA
			: WidgetInfo.RESIZABLE_MINIMAP_STONES_DRAW_AREA);
		return seen(map) ? map : client.isResized() ? apart(client) : null;
	}

	/** Compact Orbs can hide the game's map and put up another, apart from the orbs, in an interface that is empty on a computer. */
	private static Widget apart(Client client)
	{
		final Widget from = client.getWidget(APART_IN);
		final Widget[] parts = from == null || from.isHidden() ? null : from.getChildren();
		if (parts != null)
		{
			for (Widget w : parts)
			{
				if (w != null && w.getContentType() == MAP && seen(w))
				{
					return w;
				}
			}
		}
		return null;
	}

	static boolean isApart(Widget map)
	{
		return map != null && map.getId() == APART_IN;
	}

	private static boolean seen(Widget map)
	{
		return map != null && !map.isHidden() && map.getWidth() > 0 && map.getHeight() > 0;
	}

	/** What the minimap is centred on, on the main map. */
	static LocalPoint middle(Client client)
	{
		final CameraFocusableEntity focus = client.getCameraFocusEntity();
		if (focus == null)
		{
			return null;
		}
		final LocalPoint middle = focus.getCameraFocus();
		if (middle != null && middle.getWorldView() != WorldView.TOPLEVEL)
		{
			final WorldView top = client.getTopLevelWorldView();
			final WorldEntity boat = top == null || top.worldEntities() == null ? null : top.worldEntities().byIndex(focus.getWorldView().getId());
			if (boat != null)
			{
				return boat.transformToMainWorld(middle);
			}
		}
		return middle;
	}

	/** What is cut off, or null while it is not loaded. */
	static BufferedImage mask(Client client, SpriteManager sprites)
	{
		return sprites.getSprite(client.isResized() ? SpriteID.RESIZEABLE_MODE_MINIMAP_ALPHA_MASK : SpriteID.FIXED_MODE_MINIMAP_ALPHA_MASK, 0);
	}

	/** Which pixels can be seen, row by row. */
	static boolean[] inside(int width, int height, BufferedImage mask)
	{
		final boolean fits = mask != null && mask.getWidth() <= width && mask.getHeight() <= height
			&& width - mask.getWidth() <= 2 && height - mask.getHeight() <= 2;
		final int corner = fits ? mask.getRGB(0, 0) : 0;
		final boolean[] inside = new boolean[width * height];
		for (int y = 0; y < height; y++)
		{
			for (int x = 0; x < width; x++)
			{
				final double dx = (x + 0.5) / width * 2 - 1, dy = (y + 0.5) / height * 2 - 1;
				inside[y * width + x] = fits
					? x < mask.getWidth() && y < mask.getHeight() && mask.getRGB(x, y) != corner
					: dx * dx + dy * dy < 1;
			}
		}
		return inside;
	}

	/** Its size, and a picture of what is cut off: everything in the colour of its corner. */
	public void shape(int width, int height, BufferedImage mask)
	{
		wide = width;
		high = height;
		inside = inside(width, height, mask);
		cover = new byte[width * height + 8];
		minX = minY = Integer.MAX_VALUE;
		maxX = maxY = -1;
	}

	public void begin(int[] pixels, int stride, int rows, int left, int top, int focusX, int focusY, double zoom, int yaw, Graphics2D graphics)
	{
		this.pixels = pixels;
		this.stride = stride;
		this.rows = rows;
		this.left = left;
		this.top = top;
		this.focusX = focusX;
		this.focusY = focusY;
		this.zoom = zoom / TILE;
		this.graphics = graphics;
		// As in Perspective.localToMinimap
		reach = (int) ((20 << Perspective.LOCAL_COORD_BITS) * (4 / zoom));
		sin = Perspective.SINE14[yaw & 0x3FFF];
		cos = Perspective.COSINE14[yaw & 0x3FFF];
	}

	/** Of the marks that follow. False if it is not there. */
	private boolean place(WorldView view)
	{
		double x0 = 0, y0 = 0, ax = TILE, ay = 0, bx = 0, by = TILE;
		if (view != null && !view.isTopLevel())
		{
			final WorldView top = client.getTopLevelWorldView();
			final WorldEntity boat = top == null || top.worldEntities() == null ? null : top.worldEntities().byIndex(view.getId());
			if (boat == null || boat.isHiddenForOverlap())
			{
				return false;
			}
			final LocalPoint o = boat.transformToMainWorld(new LocalPoint(0, 0, view.getId())),
				a = boat.transformToMainWorld(new LocalPoint(APART * TILE, 0, view.getId())),
				b = boat.transformToMainWorld(new LocalPoint(0, APART * TILE, view.getId()));
			if (o == null || a == null || b == null)
			{
				return false;
			}
			x0 = o.getX();
			y0 = o.getY();
			ax = (a.getX() - x0) / APART;
			ay = (a.getY() - y0) / APART;
			bx = (b.getX() - x0) / APART;
			by = (b.getY() - y0) / APART;
		}
		final double s = sin / 65536.0 * zoom, c = cos / 65536.0 * zoom;
		xx = (float) (c * ax + s * ay);
		xy = (float) (s * ax - c * ay);
		yx = (float) (c * bx + s * by);
		yy = (float) (s * bx - c * by);
		x0 -= focusX;
		y0 -= focusY;
		// The game has the middle of the map in the middle of this pixel
		startX = (float) (c * x0 + s * y0) + wide / 2 + 0.5f;
		startY = (float) (s * x0 - c * y0) + high / 2 + 0.5f;
		straight = Math.abs(xx) < 1e-3f || Math.abs(xy) < 1e-3f;
		alongX.set(xx, xy);
		alongY.set(yx, yy);
		return true;
	}

	/**
	 * Marks that were collected before. The game moves camera and characters 50 times a second, so at more frames than
	 * that the pixels of the last frame are often still right.
	 */
	public void draw(MapMarks still)
	{
		final Map<WorldView, Lines[]> lines = still.lines();
		if (lines.isEmpty())
		{
			return;
		}
		int n = 0;
		boolean same = lines == keptLines && inside == keptInside;
		if (keptPlaces.length != lines.size() * 6)
		{
			keptPlaces = new float[lines.size() * 6];
			same = false;
		}
		for (WorldView view : lines.keySet())
		{
			final boolean there = place(view);
			same &= checkPlace(n, there);
			n += 6;
		}
		if (!same)
		{
			keptLines = lines;
			keptInside = inside;
			kept = 0;
			keep = true;
			lines.forEach(this::draw);
			keep = false;
		}
		for (int i = 0; i < kept; i++)
		{
			blend(left + (keptAt[i] & 0xFFF), top + (keptAt[i] >> 12), keptColor[i], keptCover[i]);
		}
	}

	private boolean checkPlace(int n, boolean there)
	{
		final float first = there ? xx : Float.NaN;
		final boolean same = there
			? keptPlaces[n] == xx && keptPlaces[n + 1] == xy && keptPlaces[n + 2] == yx
				&& keptPlaces[n + 3] == yy && keptPlaces[n + 4] == startX && keptPlaces[n + 5] == startY
			: Float.isNaN(keptPlaces[n]);
		keptPlaces[n] = first;
		keptPlaces[n + 1] = xy;
		keptPlaces[n + 2] = yx;
		keptPlaces[n + 3] = yy;
		keptPlaces[n + 4] = startX;
		keptPlaces[n + 5] = startY;
		return same;
	}

	private void draw(WorldView view, Lines[] all)
	{
		if (!place(view))
		{
			return;
		}
		for (Lines l : all)
		{
			for (int i = 0; i < l.tiles.length; i += 2)
			{
				area(l.tiles[i], l.tiles[i + 1]);
			}
			paint(l.argb);
		}
		for (Lines l : all)
		{
			for (int i = 0; i < l.count * 4; i += 4)
			{
				trace(l.ends[i], l.ends[i + 1], l.ends[i + 2], l.ends[i + 3]);
			}
			paint(l.argb);
		}
	}

	@Override
	public void on(WorldView view)
	{
		placed = place(view);
	}

	private boolean batching;

	@Override
	public void line(int x0, int y0, int x1, int y1, int argb)
	{
		if (placed && argb >>> 24 > Network.INVISIBLE)
		{
			trace(x0, y0, x1, y1);
			if (!batching)
			{
				paint(argb);
			}
		}
	}

	@Override
	public void square(int west, int south, int size, boolean cut, int argb)
	{
		batching = true;
		try
		{
			super.square(west, south, size, cut, argb);
		}
		finally
		{
			batching = false;
		}
		paint(argb);
	}

	@Override
	public void fill(int x, int y, int argb)
	{
		if (placed && argb >>> 24 > Network.INVISIBLE)
		{
			area(x, y);
			paint(argb);
		}
	}

	/**
	 * Every pixel whose middle is on the tile: neighbours have none in common and leave none out. A hair beside the middle, because
	 * with the camera straight the sides run through the middles, and there the game's rounding would decide.
	 */
	private void area(int tileX, int tileY)
	{
		final float x0 = startX + tileX * xx + tileY * yx, y0 = startY + tileX * xy + tileY * yy, size = xx * yy - xy * yx;
		final int fromX = Math.max(0, (int) Math.floor(x0 + Math.min(xx, 0) + Math.min(yx, 0))), toX = Math.min(wide - 1, (int) Math.ceil(x0 + Math.max(xx, 0) + Math.max(yx, 0)));
		final int fromY = Math.max(0, (int) Math.floor(y0 + Math.min(xy, 0) + Math.min(yy, 0))), toY = Math.min(high - 1, (int) Math.ceil(y0 + Math.max(xy, 0) + Math.max(yy, 0)));
		for (int y = fromY; y <= toY; y++)
		{
			for (int x = fromX; x <= toX; x++)
			{
				final float dx = x + 0.51f - x0, dy = y + 0.51f - y0, along = (dx * yy - dy * yx) / size, up = (dy * xx - dx * xy) / size;
				if (along >= 0 && along < 1 && up >= 0 && up < 1)
				{
					cover(y * wide + x, 255);
				}
			}
		}
		if (fromX <= toX && fromY <= toY)
		{
			minX = Math.min(minX, fromX);
			maxX = Math.max(maxX, toX);
			minY = Math.min(minY, fromY);
			maxY = Math.max(maxY, toY);
		}
	}

	/** A line of one pixel. Where lines of a colour meet or cross, none covers more than the others. */
	private void trace(int tileX0, int tileY0, int tileX1, int tileY1)
	{
		float x0 = startX + tileX0 * xx + tileY0 * yx, y0 = startY + tileX0 * xy + tileY0 * yy;
		float x1 = startX + tileX1 * xx + tileY1 * yx, y1 = startY + tileX1 * xy + tileY1 * yy;
		Way w = tileY0 == tileY1 ? alongX : alongY;
		if (straight || Math.abs(x1 - x0) < SHORT && Math.abs(y1 - y0) < SHORT)
		{
			// On whole pixels: sharp, also where a tile is only two pixels large
			x0 = (float) Math.floor(x0) + 0.5f;
			x1 = (float) Math.floor(x1) + 0.5f;
			y0 = (float) Math.floor(y0) + 0.5f;
			y1 = (float) Math.floor(y1) + 0.5f;
			if (!straight)
			{
				final float dx = x1 - x0, dy = y1 - y0;
				if (dx == 0 && dy == 0)
				{
					final int px = (int) x0, py = (int) y0;
					if (px >= 0 && px < wide && py >= 0 && py < high)
					{
						cover(py * wide + px, 255);
						minX = Math.min(minX, px);
						maxX = Math.max(maxX, px);
						minY = Math.min(minY, py);
						maxY = Math.max(maxY, py);
					}
					return;
				}
				snapped.set(dx, dy);
				w = snapped;
			}
		}
		trace(w, x0, y0, x1, y1);
	}

	/** In pixels of the map. */
	private void trace(Way w, float x0, float y0, float x1, float y1)
	{
		// Along the longer direction (a) pixel by pixel, and across it (b) those that are close enough
		final boolean flat = w.flat, up = flat ? x0 < x1 : y0 < y1;
		final float lowA = up ? flat ? x0 : y0 : flat ? x1 : y1, highA = up ? flat ? x1 : y1 : flat ? x0 : y0;
		final float lowB = up ? flat ? y0 : x0 : flat ? y1 : x1, highB = up ? flat ? y1 : x1 : flat ? y0 : x0;
		final int most = flat ? wide : high, across = flat ? high : wide;
		final float leastB = lowB < highB ? lowB : highB, mostB = lowB < highB ? highB : lowB;
		if (!(highA > lowA) || highA < 0 || lowA > most || mostB < -1 || leastB > across + 1)
		{
			return;
		}
		final int begin = lowA < 1 ? 0 : (int) lowA - 1, end = highA + 2 > most ? most : (int) highA + 2;
		// The first and the last pixels may lie beyond the ends
		final int between = lowA < -2 ? 0 : Math.min(end, (int) (lowA + 2)), beyond = Math.max(between, Math.min(end, (int) highA));
		ends(w, begin, between, lowA, lowB, highA, across);
		middle(w, between, beyond, lowA, lowB, across);
		ends(w, beyond, end, lowA, lowB, highA, across);

		final int lowest = leastB < 2 ? 0 : (int) leastB - 2, highest = Math.min(across - 1, (int) mostB + 2);
		minX = Math.min(minX, flat ? begin : lowest);
		maxX = Math.max(maxX, flat ? end - 1 : highest);
		minY = Math.min(minY, flat ? lowest : begin);
		maxY = Math.max(maxY, flat ? highest : end - 1);
	}

	/** In 65536ths of a pixel. */
	private void ends(Way w, int begin, int end, float lowA, float lowB, float highA, int across)
	{
		// What one pixel adds: across the line to the distance from it, and in both directions to the way along it
		final int away = (int) (65536 / w.longer), further = (int) (w.slope * away), length = (int) ((highA - lowA) * w.longer * 65536);
		final int stepA = w.flat ? 1 : wide, stepB = w.flat ? wide : 1, near = (int) (w.near * 65536);
		for (int a = begin; a < end; a++)
		{
			final float stepped = a + 0.5f - lowA;
			final int middle = (int) ((lowB + stepped * w.slope) * 65536);
			int b = Math.max(0, middle - near + 32768 >> 16);
			final int until = Math.min(across - 1, middle + near - 32768 >> 16);
			int along = (int) (stepped * away + (b + 0.5f - lowB) * further);
			for (int i = a * stepA + b * stepB; b <= until; b++, i += stepB, along += further)
			{
				final int side = (b << 16) + 32768 - middle, beyond = -Math.min(along, length - along);
				final int c = edge((side < 0 ? -side : side) * (away >> 4) >> 12);
				cover(i, beyond > 0 ? c * edge(beyond) / 255 : c);
			}
		}
	}

	private void middle(Way w, int begin, int end, float lowA, float lowB, int across)
	{
		final int slope = (int) (w.slope * 65536), away = (int) (65536 / w.longer) >> 4;
		final int stepA = w.flat ? 1 : wide, stepB = w.flat ? wide : 1, near = (int) (w.near * 65536);
		int middle = (int) ((lowB + (begin + 0.5f - lowA) * w.slope) * 65536);
		for (int a = begin; a < end; a++, middle += slope)
		{
			int b = Math.max(0, middle - near + 32768 >> 16);
			final int until = Math.min(across - 1, middle + near - 32768 >> 16);
			for (int i = a * stepA + b * stepB; b <= until; b++, i += stepB)
			{
				final int side = (b << 16) + 32768 - middle;
				cover(i, edge((side < 0 ? -side : side) * away >> 12));
			}
		}
	}

	private static int edge(int distance)
	{
		return distance >= REACH ? 0 : Math.min(255, (REACH - distance) * EDGE >> 16);
	}

	private void cover(int i, int amount)
	{
		if (amount > (cover[i] & 0xFF) && inside[i])
		{
			cover[i] = (byte) amount;
		}
	}

	/** What is covered since the last time, in this colour. */
	private void paint(int argb)
	{
		for (int y = minY; y <= maxY; y++)
		{
			final int row = y * wide;
			for (int x = minX; x <= maxX; x += 8)
			{
				if ((long) EIGHT.get(cover, row + x) == 0)
				{
					continue;
				}
				final int until = Math.min(x + 7, maxX);
				for (int k = x; k <= until; k++)
				{
					final int c = cover[row + k] & 0xFF;
					if (c != 0)
					{
						cover[row + k] = 0;
						if (keep)
						{
							keep(y << 12 | k, argb, c);
						}
						else
						{
							blend(left + k, top + y, argb, c);
						}
					}
				}
			}
		}
		minX = minY = Integer.MAX_VALUE;
		maxX = maxY = -1;
	}

	private void keep(int at, int argb, int cover)
	{
		if (kept == keptAt.length)
		{
			keptAt = Arrays.copyOf(keptAt, kept * 2);
			keptColor = Arrays.copyOf(keptColor, kept * 2);
			keptCover = Arrays.copyOf(keptCover, kept * 2);
		}
		keptAt[kept] = at;
		keptColor[kept] = argb;
		keptCover[kept++] = cover;
	}

	/** Colours in the picture have their opacity multiplied in. */
	private void blend(int x, int y, int argb, int cover)
	{
		if (x < 0 || y < 0 || x >= stride || y >= rows)
		{
			return;
		}
		final int i = y * stride + x, full = (argb >>> 24) * cover + 128, a = full + (full >> 8) >> 8, rest = 255 - a;
		if (rest == 0)
		{
			pixels[i] = argb;
			return;
		}
		// Two colours at once, each with 16 bits of room; then divided by 255 and rounded
		final int was = pixels[i];
		int rb = (argb & 0xFF00FF) * a + (was & 0xFF00FF) * rest + 0x800080;
		int ag = (argb >>> 8 & 0xFF | 0xFF0000) * a + (was >>> 8 & 0xFF00FF) * rest + 0x800080;
		rb = rb + (rb >>> 8 & 0xFF00FF) >>> 8 & 0xFF00FF;
		ag = ag + (ag >>> 8 & 0xFF00FF) & 0xFF00FF00;
		pixels[i] = ag | rb;
	}

	private void stamp(Stamp s, int x, int y, int argb)
	{
		for (int i = 0; i < s.count; i++)
		{
			blend(x + s.x[i], y + s.y[i], argb, s.cover[i]);
		}
	}

	/** In pixels of the interface: so far from the middle an arrow is above its place, else at the edge with its point there. */
	private static final int ARROW_FROM = 65, TOWARDS_AT = 73;
	/** Of a line: how long its head is, and how wide to each side; its lines add half their width. */
	private static final float HEAD = 5.5f, HEAD_WIDE = 2.5f;

	private int spotX, spotY;

	/** Where something on a boat is on the main map, or null. */
	private LocalPoint main(LocalPoint at)
	{
		final WorldView top = client == null ? null : client.getTopLevelWorldView();
		final WorldEntity boat = top == null || top.worldEntities() == null ? null : top.worldEntities().byIndex(at.getWorldView());
		return boat == null || boat.isHiddenForOverlap() ? null : boat.transformToMainWorld(at);
	}

	/** Where the game has its dot for something at this place, to the pixel. False if it is too far away. */
	private boolean spot(LocalPoint at)
	{
		if (at == null)
		{
			return false;
		}
		if (at.getWorldView() != WorldView.TOPLEVEL)
		{
			at = main(at);
			if (at == null)
			{
				return false;
			}
		}
		final int dx = at.getX() - focusX, dy = at.getY() - focusY;
		if (dx * dx + dy * dy >= reach * reach)
		{
			return false;
		}
		final int x = (int) (dx * zoom), y = (int) (dy * zoom);
		spotX = left + wide / 2 + (cos * x + sin * y >> 16);
		spotY = top + high / 2 + (sin * x - cos * y >> 16);
		return true;
	}

	/** A dot with its shadow, as OverlayUtil.renderMinimapLocation draws it. */
	@Override
	public void dot(LocalPoint at, int rgb)
	{
		if (!spot(at))
		{
			return;
		}
		final Object aa = graphics.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
		if (dot == null || aa != dotHints)
		{
			dotHints = aa;
			final BufferedImage image = new BufferedImage(DOT + 2, DOT + 2, BufferedImage.TYPE_INT_ARGB);
			final Graphics2D g = image.createGraphics();
			g.setRenderingHints(graphics.getRenderingHints());
			g.setColor(Color.WHITE);
			g.fillOval(1, 1, DOT, DOT);
			g.dispose();
			dot = new Stamp(image, -DOT / 2 - 1, -DOT / 2 - 1);
		}
		stamp(dot, spotX, spotY + 1, 0xFF000000);
		stamp(dot, spotX, spotY, rgb | 0xFF000000);
	}

	/** As OverlayUtil.renderTextLocation draws it. */
	@Override
	public void text(LocalPoint at, String text, int rgb)
	{
		if (text == null || text.isEmpty() || !spot(at))
		{
			return;
		}
		if (texts.size() > 500 || !graphics.getFont().equals(font))
		{
			texts.clear();
			font = graphics.getFont();
		}
		Stamp s = texts.get(text);
		if (s == null)
		{
			final FontMetrics m = graphics.getFontMetrics();
			final BufferedImage image = new BufferedImage(m.stringWidth(text) + 4, m.getMaxAscent() + m.getMaxDescent() + 4, BufferedImage.TYPE_INT_ARGB);
			final Graphics2D g = image.createGraphics();
			g.setRenderingHints(graphics.getRenderingHints());
			g.setFont(font);
			g.setColor(Color.WHITE);
			g.drawString(text, 2, m.getMaxAscent() + 2);
			g.dispose();
			texts.put(text, s = new Stamp(image, -2, -m.getMaxAscent() - 2));
		}
		stamp(s, spotX + 1, spotY + 1, 0xFF000000);
		stamp(s, spotX, spotY, rgb | 0xFF000000);
	}

	/** From the middle of the map, as spot() has it, for what is further away too. */
	private double awayX, awayY;

	private boolean away(LocalPoint at)
	{
		final LocalPoint there = at == null || at.getWorldView() == WorldView.TOPLEVEL ? at : main(at);
		if (there == null)
		{
			return false;
		}
		final double dx = (there.getX() - focusX) * zoom / 65536, dy = (there.getY() - focusY) * zoom / 65536;
		awayX = cos * dx + sin * dy;
		awayY = sin * dx - cos * dy;
		return true;
	}

	@Override
	void way(LocalPoint from, LocalPoint to, int argb)
	{
		if (argb >>> 24 <= Network.INVISIBLE || !away(from))
		{
			return;
		}
		final float x0 = (float) awayX + wide / 2 + 0.5f, y0 = (float) awayY + high / 2 + 0.5f;
		if (!away(to))
		{
			return;
		}
		final float x1 = (float) awayX + wide / 2 + 0.5f, y1 = (float) awayY + high / 2 + 0.5f, far = (float) Math.hypot(x1 - x0, y1 - y0);
		if (far > 0)
		{
			final float dx = (x1 - x0) / far, dy = (y1 - y0) / far;
			slanted(x0, y0, x1, y1);
			final float bx = x1 - dx * HEAD, by = y1 - dy * HEAD;
			// Close enough together to fill it
			for (float side = -HEAD_WIDE; side <= HEAD_WIDE; side += HEAD_WIDE / 2)
			{
				slanted(x1, y1, bx - dy * side, by + dx * side);
			}
			slanted(bx - dy * HEAD_WIDE, by + dx * HEAD_WIDE, bx + dy * HEAD_WIDE, by - dx * HEAD_WIDE);
			paint(argb);
		}
	}

	private void slanted(float x0, float y0, float x1, float y1)
	{
		snapped.set(x1 - x0, y1 - y0);
		trace(snapped, x0, y0, x1, y1);
	}

	@Override
	boolean reaches(LocalPoint at)
	{
		return away(at) && Math.hypot(awayX, awayY) <= ARROW_FROM;
	}

	@Override
	void arrow(LocalPoint at, int argb)
	{
		if (away(at))
		{
			arrow(awayX, awayY, Math.PI / 2, argb);
		}
	}

	@Override
	void towards(LocalPoint at, int argb)
	{
		if (away(at) && (awayX != 0 || awayY != 0))
		{
			final double part = TOWARDS_AT / Math.hypot(awayX, awayY);
			arrow(awayX * part, awayY * part, Math.atan2(awayY, awayX), argb);
		}
	}

	/** Its tip from the middle of the map, and where it points to. */
	private void arrow(double x, double y, double angle, int argb)
	{
		final AffineTransform before = graphics.getTransform();
		final Stroke stroke = graphics.getStroke();
		graphics.translate(left + wide / 2 + x, top + high / 2 + y);
		graphics.rotate(angle);
		graphics.setColor(Color.BLACK);
		graphics.setStroke(new BasicStroke(6));
		graphics.drawLine(-18, 0, -8, 0);
		graphics.fillPolygon(new int[]{0, -11, -11}, new int[]{0, 8, -8}, 3);
		graphics.setColor(new Color(argb, true));
		graphics.setStroke(new BasicStroke(3));
		graphics.drawLine(-18, 0, -8, 0);
		graphics.fillPolygon(new int[]{-2, -9, -9}, new int[]{0, 6, -6}, 3);
		graphics.setStroke(stroke);
		graphics.setTransform(before);
	}
}
