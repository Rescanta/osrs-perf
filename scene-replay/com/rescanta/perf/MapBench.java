package com.rescanta.perf;

import com.rescanta.gpumarkers.MapMarks;
import com.rescanta.gpumarkers.Mark;
import com.rescanta.gpumarkers.Minimap;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.image.AffineTransformOp;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import javax.imageio.ImageIO;
import net.runelite.api.Perspective;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.OverlayUtil;

/**
 * Marks on the minimap, as RuneLite and its plugins draw them and as GPU Markers does: time and looks, on a made-up map.
 * Needs no recording and no graphics card.   MAIN=com.rescanta.perf.MapBench run.sh OUT
 */
public final class MapBench
{
	private static final int SIZE = 152, WIDTH = 1259, HEIGHT = 763, LEFT = WIDTH - SIZE - 8, TOP = 8;

	private final BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB_PRE);
	private final int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
	private final Graphics2D graphics = image.createGraphics();
	private final int[] map = new int[104 * 104 * 16];
	private final Polygon clip = new Polygon();
	private final BufferedImage mask = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
	private final Minimap minimap = new Minimap();

	private int focusX = 52 * 128 + 64, focusY = 52 * 128 + 64, yaw;
	private double zoom = 2;

	/** What is marked. */
	private static final class Marks
	{
		private final List<int[]> tiles = new ArrayList<>(), sides = new ArrayList<>(), squares = new ArrayList<>(), dots = new ArrayList<>(), route = new ArrayList<>();
		private final List<String> names = new ArrayList<>();
	}

	public static void main(String[] a) throws Exception
	{
		new MapBench().run(new File(a[0]));
	}

	private void run(File out) throws Exception
	{
		out.mkdirs();
		final Random random = new Random(1);
		for (int i = 0; i < map.length; i++)
		{
			final int x = i % 416, y = i / 416, shade = random.nextInt(8);
			// Paths on grass, with walls along sides of tiles
			map[i] = 0xFF000000 | (x / 4 % 13 < 3 || y / 4 % 17 < 3 ? 0x6E6250 : 0x3C5A28) + shade * 0x010101;
			if (x % 52 == 12 && y / 4 % 17 > 4 || y % 68 == 12 && x / 4 % 13 > 4)
			{
				map[i] = 0xFFEEEEEE;
			}
		}
		final List<Point> edge = new ArrayList<>();
		for (int y = 0; y < SIZE; y++)
		{
			int from = -1, until = -1;
			for (int x = 0; x < SIZE; x++)
			{
				final double dx = x - 75.5, dy = y - 75.5;
				final boolean in = dx * dx + dy * dy < 76.5 * 76.5;
				mask.setRGB(x, y, in ? 0 : 0xFF000001);
				if (in)
				{
					from = from < 0 ? x : from;
					until = x;
				}
			}
			if (from >= 0)
			{
				edge.add(new Point(LEFT + from, TOP + y));
				edge.add(0, new Point(LEFT + until + 1, TOP + y));
			}
		}
		edge.forEach(p -> clip.addPoint(p.x, p.y));
		OverlayUtil.setGraphicProperties(graphics);
		graphics.setFont(FontManager.getRunescapeSmallFont());
		minimap.shape(SIZE, SIZE, mask);

		final Marks doom = new Marks(), town = new Marks(), many = new Marks(), look = new Marks();
		for (int i = 0; i < 68; i++)
		{
			doom.tiles.add(new int[]{46 + random.nextInt(14), 46 + random.nextInt(14), i % 2 == 0 ? 0xFFFFFF00 : 0xFF00FFFF});
		}
		for (int i = 0; i < 6; i++)
		{
			doom.sides.add(new int[]{45 + i * 2, 50, Mark.SOUTH, 0xFFFF0000});
		}
		doom.squares.add(new int[]{42, 42, 21, 0, 0xFFFF00FF});
		for (int i = 0; i < 100; i++)
		{
			town.dots.add(new int[]{(30 + random.nextInt(44)) * 128 + 64, (30 + random.nextInt(44)) * 128 + 64, 0x00FFFF});
			town.names.add("Guard " + i % 10);
		}
		for (int i = 0; i < 104 * 104; i++)
		{
			many.tiles.add(new int[]{i % 104, i / 104, (i % 104 + i / 104) % 2 == 0 ? 0xFFFFFF00 : 0xFF00FFFF});
		}
		for (int x = 0; x < 3; x++)
		{
			for (int y = 0; y < 5; y++)
			{
				look.tiles.add(new int[]{44 + x, 50 + y, 0xFFFFFF00});
			}
		}
		look.tiles.add(new int[]{55, 47, 0xFF00FFFF});
		look.tiles.add(new int[]{57, 47, 0xFF00FFFF});
		look.tiles.add(new int[]{59, 49, 0xFF00FFFF});
		for (int i = 0; i < 12; i++)
		{
			look.sides.add(new int[]{46 + i, 60, Mark.NORTH, 0xFFFF3030});
			look.sides.add(new int[]{46, 60 - i, Mark.WEST, 0xFFFF3030});
		}
		look.squares.add(new int[]{42, 42, 21, 0, 0xFFFF00FF});
		look.squares.add(new int[]{53, 53, 7, 1, 0xFFFFA000});
		look.squares.add(new int[]{16, 40, 8, 0, 0xFFFFFFFF});
		for (int i = 0; i < 5; i++)
		{
			look.dots.add(new int[]{(48 + 3 * i) * 128 + 64, 57 * 128 + 64, 0x00FFFF});
		}

		// As Shortest Path shows its route: whole tiles that can be seen through
		final Marks path = new Marks();
		for (int i = 0; i < 60; i++)
		{
			path.route.add(new int[]{i < 30 ? 32 + i : 62, i < 30 ? 63 : 63 - (i - 30), 0x80FF0000});
		}
		look.route.addAll(path.route);

		look(look, new File(out, "map.png"));
		int failures = 0;
		failures += same("dots", town, false);
		failures += same("dots and names", town, true);
		failures += checkGeometry(look);
		time("68 tiles, 6 lines, a square of 21 tiles", doom, false);
		final Marks tilesOnly = new Marks(), one = new Marks(), none = new Marks();
		tilesOnly.tiles.addAll(doom.tiles);
		one.squares.addAll(doom.squares);
		time("68 tiles", tilesOnly, false);
		time("a square of 21 tiles", one, false);
		time("a route of 60 tiles", path, false);
		time("nothing", none, false);
		time("100 NPCs with a dot", town, false);
		time("100 NPCs with a dot and a name", town, true);
		time("10,816 tiles, the whole map", many, false);
		if (failures > 0)
		{
			System.exit(1);
		}
	}

	/** The game's own part: the map turned around the middle, the nearest pixel for each. */
	private void background()
	{
		final double angle = yaw * Math.PI / 8192, s = Math.sin(angle) * 4 / zoom, c = Math.cos(angle) * 4 / zoom;
		for (int y = 0; y < SIZE; y++)
		{
			for (int x = 0; x < SIZE; x++)
			{
				final int dx = x - SIZE / 2, dy = y - SIZE / 2;
				final int u = (int) Math.floor(focusX / 32 + c * dx + s * dy), v = (int) Math.floor(focusY / 32 + s * dx - c * dy);
				pixels[(TOP + y) * WIDTH + LEFT + x] = mask.getRGB(x, y) != 0 ? 0xFF2B2B2B : u < 0 || v < 0 || u >= 416 || v >= 416 ? 0xFF000000 : map[v * 416 + u];
			}
		}
	}

	private Point spot(int x, int y)
	{
		final int dx = x - focusX, dy = y - focusY, reach = (int) (2560 * (4 / zoom));
		if (dx * dx + dy * dy >= reach * reach)
		{
			return null;
		}
		final int px = (int) (dx * (zoom / 128)), py = (int) (dy * (zoom / 128));
		final int sin = Perspective.SINE14[yaw], cos = Perspective.COSINE14[yaw];
		return new Point(LEFT + SIZE / 2 + (cos * px + sin * py >> 16), TOP + SIZE / 2 + (sin * px - cos * py >> 16));
	}

	/** The drawing of the overlays, without what they spend on finding the map and the marks. */
	private void theirs(Marks m, boolean names)
	{
		for (int[] t : m.tiles)
		{
			final Point a = spot(t[0] * 128, t[1] * 128), b = spot(t[0] * 128, t[1] * 128 + 128),
				c = spot(t[0] * 128 + 128, t[1] * 128 + 128), d = spot(t[0] * 128 + 128, t[1] * 128);
			if (a == null || b == null || c == null || d == null)
			{
				continue;
			}
			final Polygon p = new Polygon();
			p.addPoint(a.x, a.y);
			p.addPoint(b.x, b.y);
			p.addPoint(c.x, c.y);
			p.addPoint(d.x, d.y);
			graphics.setStroke(new BasicStroke(1));
			graphics.setColor(new Color(t[2], true));
			graphics.drawPolygon(p);
		}
		final RenderingHints hints = graphics.getRenderingHints();
		if (!m.sides.isEmpty())
		{
			graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
			graphics.setClip(clip);
			for (int[] t : m.sides)
			{
				final int x = t[0], y = t[1];
				final Point a, b;
				if (t[2] == Mark.WEST)
				{
					a = spot(x * 128, y * 128);
					b = spot(x * 128, y * 128 + 128);
				}
				else if (t[2] == Mark.EAST)
				{
					a = spot(x * 128 + 128, y * 128);
					b = spot(x * 128 + 128, y * 128 + 128);
				}
				else
				{
					a = spot(x * 128, (t[2] == Mark.NORTH ? y + 1 : y) * 128);
					b = spot(x * 128 + 128, (t[2] == Mark.NORTH ? y + 1 : y) * 128);
				}
				if (a != null && b != null)
				{
					graphics.setColor(new Color(t[3], true));
					graphics.drawLine(a.x, a.y, b.x, b.y);
				}
			}
			graphics.setClip(null);
			graphics.setRenderingHints(hints);
		}
		if (!m.squares.isEmpty())
		{
			graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
			graphics.setClip(clip);
			for (int[] t : m.squares)
			{
				final GeneralPath path = new GeneralPath();
				final int w = t[0], s = t[1], e = w + t[2], n = s + t[2], c = t[3];
				final int[][] corners = {{w + c, s}, {e - c, s}, {e - c, s + c}, {e, s + c}, {e, n - c}, {e - c, n - c}, {e - c, n}, {w + c, n}, {w + c, n - c}, {w, n - c}, {w, s + c}, {w + c, s + c}, {w + c, s}};
				Point before = null;
				for (int[] k : corners)
				{
					final Point p = spot(k[0] * 128, k[1] * 128);
					if (p != null)
					{
						if (before == null)
						{
							path.moveTo(p.x, p.y);
						}
						else
						{
							path.lineTo(p.x, p.y);
						}
					}
					before = p;
				}
				graphics.setColor(new Color(t[4], true));
				graphics.draw(path);
			}
			graphics.setClip(null);
			graphics.setRenderingHints(hints);
		}
		if (!m.route.isEmpty())
		{
			graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
			graphics.setClip(clip);
			for (int[] t : m.route)
			{
				final Point p = spot(t[0] * 128 + 64, t[1] * 128 + 64);
				if (p != null)
				{
					final double angle = yaw * Math.PI / 8192;
					final int side = (int) Math.round(zoom);
					graphics.setColor(new Color(t[2], true));
					graphics.rotate(angle, p.x, p.y);
					graphics.fillRect((int) Math.round(p.x - zoom / 2), (int) Math.round(p.y - zoom / 2), side, side);
					graphics.rotate(-angle, p.x, p.y);
				}
			}
			graphics.setClip(null);
			graphics.setRenderingHints(hints);
		}
		for (int i = 0; i < m.dots.size(); i++)
		{
			final int[] d = m.dots.get(i);
			final Point p = spot(d[0], d[1]);
			if (p != null)
			{
				final net.runelite.api.Point q = new net.runelite.api.Point(p.x, p.y);
				OverlayUtil.renderMinimapLocation(graphics, q, new Color(d[2]));
				if (names)
				{
					OverlayUtil.renderTextLocation(graphics, q, m.names.get(i), new Color(d[2]));
				}
			}
		}
	}

	private static MapMarks still(Marks m)
	{
		final MapMarks to = new MapMarks();
		to.on(null);
		m.tiles.forEach(t -> to.tile(t[0], t[1], Mark.ALL, t[2]));
		m.sides.forEach(t -> to.tile(t[0], t[1], t[2], t[3]));
		m.route.forEach(t -> to.fill(t[0], t[1], t[2]));
		to.done();
		return to;
	}

	private void ours(Marks m, MapMarks still, boolean names)
	{
		minimap.begin(pixels, WIDTH, HEIGHT, LEFT, TOP, focusX, focusY, zoom, yaw, graphics);
		minimap.draw(still);
		minimap.on(null);
		for (int[] t : m.squares)
		{
			minimap.square(t[0], t[1], t[2], t[3] == 1, t[4]);
		}
		for (int i = 0; i < m.dots.size(); i++)
		{
			final int[] d = m.dots.get(i);
			final LocalPoint at = new LocalPoint(d[0], d[1], WorldView.TOPLEVEL);
			minimap.dot(at, d[2]);
			if (names)
			{
				minimap.text(at, m.names.get(i), d[2]);
			}
		}
	}

	/** Left theirs, right ours; as on a screen where Stretched Mode enlarges everything by a half, then twice as large to see it. */
	private void look(Marks m, File out) throws Exception
	{
		final double[][] views = {{0, 2}, {16220, 2}, {900, 2}, {16220, 4}, {2100, 4}};
		final int step = SIZE * 3;
		final BufferedImage all = new BufferedImage(step * 2, step * views.length, BufferedImage.TYPE_INT_RGB);
		final MapMarks still = still(m);
		for (int v = 0; v < views.length; v++)
		{
			yaw = (int) views[v][0];
			zoom = views[v][1];
			for (int side = 0; side < 2; side++)
			{
				background();
				if (side == 0)
				{
					theirs(m, false);
				}
				else
				{
					ours(m, still, false);
				}
				final BufferedImage part = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
				final Graphics2D pg = part.createGraphics();
				pg.drawImage(image, -LEFT, -TOP, null);
				pg.dispose();
				final BufferedImage stretched = new AffineTransformOp(AffineTransform.getScaleInstance(1.5, 1.5), AffineTransformOp.TYPE_BICUBIC).filter(part, null);
				final Graphics2D ag = all.createGraphics();
				ag.drawImage(stretched, side * step, v * step, step, step, null);
				ag.dispose();
			}
		}
		ImageIO.write(all, "png", out);
	}

	/** Dots and names are to be the same as RuneLite's. */
	private int same(String what, Marks m, boolean names)
	{
		yaw = 1234;
		zoom = 3;
		Arrays.fill(pixels, 0xFF2B2B2B);
		background();
		theirs(m, names);
		final int[] want = pixels.clone();
		Arrays.fill(pixels, 0xFF2B2B2B);
		background();
		ours(m, still(new Marks()), names);
		int different = 0, most = 0;
		for (int i = 0; i < want.length; i++)
		{
			for (int shift = 0; shift < 32; shift += 8)
			{
				final int by = Math.abs((want[i] >> shift & 255) - (pixels[i] >> shift & 255));
				different += by > 1 ? 1 : 0;
				most = Math.max(most, by);
			}
		}
		System.out.println(what + " against RuneLite's: " + different + " colour values off by more than 1, the most by " + most);
		return different;
	}

	/** Verifies tiles, cut squares, semi-transparent colors, and mask clipping write inside the map and never leak outside. */
	private int checkGeometry(Marks m)
	{
		int bad = 0;
		final MapMarks semi = new MapMarks();
		semi.on(null);
		semi.tile(52, 52, Mark.ALL, 0x80FF0000);
		for (int i = 0; i < 104; i++)
		{
			semi.fill(i, 50, 0x80FF0000);
			semi.fill(50, i, 0x8000FF00);
		}
		semi.done();
		for (int y : new int[]{0, 900, 16220})
		{
			yaw = y;
			zoom = 3;
			Arrays.fill(pixels, 0xFF102030);
			ours(m, still(m), false);
			minimap.draw(semi);
			int changedIn = 0, changedOut = 0;
			for (int py = 0; py < HEIGHT; py++)
			{
				for (int px = 0; px < WIDTH; px++)
				{
					if (pixels[py * WIDTH + px] != 0xFF102030)
					{
						final int mx = px - LEFT, my = py - TOP;
						final boolean inside = mx >= 0 && my >= 0 && mx < SIZE && my < SIZE && mask.getRGB(mx, my) == 0;
						if (inside)
						{
							changedIn++;
						}
						else
						{
							changedOut++;
						}
					}
				}
			}
			if (changedIn == 0 || changedOut > 0)
			{
				System.out.printf("geometry yaw=%d FAILED: in=%d out=%d%n", y, changedIn, changedOut);
				bad++;
			}
		}
		return bad;
	}

	/** At 200 FPS: the game moves things on every fourth frame. */
	private void time(String what, Marks m, boolean names)
	{
		final MapMarks still = still(m);
		final double[] best = {Double.MAX_VALUE, Double.MAX_VALUE};
		zoom = 2;
		for (int round = 0; round < 12; round++)
		{
			for (int side = 0; side < 2; side++)
			{
				final int runs = side == 0 && m.tiles.size() > 1000 ? 40 : 1500;
				long spent = 0;
				for (int i = 0; i < runs; i++)
				{
					yaw = i / 4 * 37 & 0x3FFF;
					focusX = 52 * 128 + i / 4 % 128;
					final long t = System.nanoTime();
					if (side == 0)
					{
						theirs(m, names);
					}
					else
					{
						ours(m, still, names);
					}
					spent += System.nanoTime() - t;
				}
				best[side] = Math.min(best[side], spent / 1e3 / runs);
			}
		}
		final long t = System.nanoTime();
		still(m);
		System.out.printf(Locale.ROOT, "%s: RuneLite's way %.1f us a frame, ours %.1f (%.0f times faster); working it out once %.0f us%n",
			what, best[0], best[1], best[0] / best[1], (System.nanoTime() - t) / 1e3);
	}
}
