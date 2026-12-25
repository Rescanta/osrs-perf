package com.rescanta.perf;

import com.rescanta.gpumarkers.Ground;
import com.rescanta.gpumarkers.Layer;
import com.rescanta.gpumarkers.Mark;
import com.rescanta.gpumarkers.MarkScene;
import com.rescanta.gpumarkers.Outlines;
import com.rescanta.gpumarkers.SceneHook;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.io.DataInputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import net.runelite.api.AABB;
import net.runelite.api.GameObject;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.Renderable;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.ui.FontManager;
import static org.lwjgl.opengl.GL33C.*;

/** Checks the marks of a recording: pictures, time, wiggle, shared sides, and that nothing else changes. */
public final class MarksBench implements MarkScene.Source
{
	/** Only pictures, for a slow renderer. */
	private static final boolean LOOKS = Boolean.getBoolean("looks");
	/** Only what draws characters' outlines. */
	private static final boolean OUTLINES = Boolean.getBoolean("outlines");

	private Ground ground;
	private List<List<Mark>> marks = new ArrayList<>();
	Consumer<Layer> labels = l ->
	{
	}, moving = labels;
	final Bench bench = new Bench();
	final MarkScene scene;

	MarksBench() throws Exception
	{
		scene = new MarkScene(bench.client, GpuInside.<GpuPluginConfig>get(bench.gpu, "config"), FontManager::getRunescapeFont, this);
	}

	@Override
	public Ground ground()
	{
		return ground;
	}

	@Override
	public void still(Layer to)
	{
		marks.forEach(to::tiles);
		labels.accept(to);
	}

	@Override
	public void moving(Layer to)
	{
		moving.accept(to);
	}

	/** A character of the recording, as the game would hand it over. */
	static final class Character
	{
		private final Renderable renderable = proxy(Renderable.class, Map.of());
		private final GameObject object = proxy(GameObject.class, Map.of("getRenderable", renderable));
		private Model model;
		private String name;
		private int argb, x, y;
		/** The boat it is on, or -1. */
		private int boat;

		Renderable renderable()
		{
			return renderable;
		}

		int boat()
		{
			return boat;
		}

		/** As the game does it. */
		void to(MarkScene scene, net.runelite.api.Scene from)
		{
			scene.character(from, object, model, 0, 0, 0, 0);
		}
	}

	List<Character> outlined = List.of();
	private float outlineWidth = 1, feather = 1;
	private boolean hulls, clickboxes;

	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, Map<String, Object> says)
	{
		return (T) Proxy.newProxyInstance(MarksBench.class.getClassLoader(), new Class<?>[]{type}, (p, m, a) ->
			m.getName().equals("hashCode") ? System.identityHashCode(p) : m.getName().equals("equals") ? p == a[0] : says.get(m.getName()));
	}

	static List<Character> characters(Bench.Shot s) throws Exception
	{
		final Map<String, Integer> on = new HashMap<>();
		int total = 0;
		for (Bench.Things t : s.things)
		{
			if (t.thread == 0)
			{
				total += t.data.length;
			}
		}
		final int[] data = new int[total];
		int pos = 0;
		for (Bench.Things t : s.things)
		{
			if (t.thread == 0)
			{
				System.arraycopy(t.data, 0, data, pos, t.data.length);
				pos += t.data.length;
			}
		}
		final List<Character> l = new ArrayList<>();
		final List<String> lines = new ArrayList<>(Files.readAllLines(s.dir.resolve("entities.txt")));
		if (Files.exists(s.dir.resolve("boats.txt")))
		{
			for (String line : Files.readAllLines(s.dir.resolve("boats.txt")))
			{
				if (line.startsWith("on "))
				{
					final String[] p = line.split(" ", 3);
					lines.add(p[2]);
					on.put(p[2], Integer.parseInt(p[1]));
				}
			}
		}
		for (String line : lines)
		{
			final String[] p = line.split(" ", 10);
			final int from = Integer.parseInt(p[0]), n = (Integer.parseInt(p[1]) - from) / 6;
			if (!p[5].equals("npc") && !p[5].equals("player") && !p[5].equals("self") || n == 0 || from + n * 6 > data.length)
			{
				continue;
			}
			final float[][] v = new float[3][n];
			final int[][] f = new int[3][n / 3];
			for (int i = 0; i < n; i++)
			{
				for (int k = 0; k < 3; k++)
				{
					v[k][i] = Float.intBitsToFloat(data[from + i * 6 + k]);
				}
				f[i % 3][i / 3] = i;
			}
			final Character c = new Character();
			c.x = Integer.parseInt(p[2]);
			c.y = Integer.parseInt(p[3]);
			c.boat = on.getOrDefault(line, -1);
			c.name = String.join(" ", Arrays.copyOfRange(p, 5, p.length));
			c.argb = c.name.startsWith("npc") ? 0xFF00FFFF : 0xFFFF40FF;
			final Map<String, Object> says = new HashMap<>(), box = new HashMap<>();
			says.putAll(Map.of("getVerticesCount", n, "getFaceCount", n / 3, "getVerticesX", v[0], "getVerticesY", v[1],
				"getVerticesZ", v[2], "getFaceIndices1", f[0], "getFaceIndices2", f[1], "getFaceIndices3", f[2], "getFaceColors3", new int[n / 3]));
			for (int k = 0; k < 3; k++)
			{
				int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
				for (float value : v[k])
				{
					low = Math.min(low, (int) value);
					high = Math.max(high, (int) value);
				}
				// As the client does it
				box.put("getCenter" + "XYZ".charAt(k), (low + high) / 2);
				box.put("getExtreme" + "XYZ".charAt(k), Math.max(32, (high - low + 1) / 2));
			}
			says.put("getAABB", proxy(AABB.class, box));
			says.put("useBoundingBox", false);
			c.model = proxy(Model.class, says);
			l.add(c);
		}
		return l;
	}

	@Override
	public void outlines(Outlines to)
	{
		for (Character c : outlined)
		{
			if (clickboxes)
			{
				to.character(c.renderable).clickbox(outlineWidth > 0 ? c.argb : 0, c.argb & 0xFFFFFF | 0x80000000, outlineWidth, 0xFFFFFF00, 0x80FFFF00);
			}
			else if (hulls)
			{
				to.character(c.renderable).hull(c.argb, c.argb & 0xFFFFFF | 0x28000000, 2);
			}
			else
			{
				to.character(c.renderable).outline(c.argb, outlineWidth, feather);
			}
		}
	}

	void handOver()
	{
		outlined.forEach(c -> c.to(scene, bench.scene));
	}

	/** Lines around the characters of the pictures. */
	/**
	 * What outlines add to a whole frame, taking turns. Timing them alone is wrong: binding their mask makes the graphics card
	 * finish what it has kept back of the scene.
	 */
	private void frames(List<Character> all, Bench.Camera camera) throws Exception
	{
		final int n = 1500;
		final int[] counts = {0, 1, 5, all.size()}, q = new int[n * counts.length * 2];
		glGenQueries(q);
		for (int i = 0; i < n * counts.length; i++)
		{
			outlined = all.subList(0, Math.min(counts[i % counts.length], all.size()));
			glFinish();
			glQueryCounter(q[i * 2], GL_TIMESTAMP);
			bench.frame(camera, null, stage ->
			{
				if (stage.equals("a-scenery"))
				{
					handOver();
				}
			});
			glQueryCounter(q[i * 2 + 1], GL_TIMESTAMP);
		}
		for (int k = 0; k < counts.length; k++)
		{
			final double[] g = new double[n - 300];
			for (int i = 300; i < n; i++)
			{
				final int f = (i * counts.length + k) * 2;
				g[i - 300] = (glGetQueryObjecti64(q[f + 1], GL_QUERY_RESULT) - glGetQueryObjecti64(q[f], GL_QUERY_RESULT)) / 1e3;
			}
			Arrays.sort(g);
			System.out.printf("a whole frame with %d outlines of %.0f px: graphics card %.0f us%n", counts[k], outlineWidth, at(g, .5));
		}
	}

	/** A picture made factor times as large each way, then averaged down. */
	private BufferedImage larger(Bench.Camera c, Bench.Shot s, int factor, int samples) throws Exception
	{
		final Bench.Camera big = c.enlarged(factor);
		bench.samples = samples;
		bench.frame(big, s, stage ->
		{
		});
		// Setting up a shot takes over its samples: the second frame has ours
		bench.samples = samples;
		bench.frame(big, s, stage ->
		{
		});
		final BufferedImage from = bench.picture(), to = new BufferedImage(c.width, c.height, BufferedImage.TYPE_INT_RGB);
		final int[] row = new int[c.width * factor * factor];
		for (int y = 0; y < c.height; y++)
		{
			from.getRGB(0, y * factor, c.width * factor, factor, row, 0, c.width * factor);
			for (int x = 0; x < c.width; x++)
			{
				int r = 0, g = 0, b = 0;
				for (int j = 0; j < factor; j++)
				{
					for (int i = 0; i < factor; i++)
					{
						final int v = row[j * c.width * factor + x * factor + i];
						r += v >> 16 & 255;
						g += v >> 8 & 255;
						b += v & 255;
					}
				}
				final int n = factor * factor, half = n / 2;
				to.setRGB(x, y, (r + half) / n << 16 | (g + half) / n << 8 | (b + half) / n);
			}
		}
		return to;
	}

	/** How near antialiasing comes to a picture with 64 samples spread over each pixel, and what more of it costs. */
	private void smooth(Path map, List<Bench.Camera> cameras, Bench.Shot s, List<Mark> marks, Path out) throws Exception
	{
		final Bench.Camera c = cameras.get(s.frame);
		final Map<String, BufferedImage> made = new LinkedHashMap<>();
		for (int[] way : new int[][]{{4, 4}, {1, 0}, {1, 4}, {1, 8}, {1, 16}, {2, 4}, {2, 8}})
		{
			final List<Mark> wide = new ArrayList<>();
			for (Mark m : marks)
			{
				wide.add(new Mark(m.x, m.y, m.plane, m.line, m.fill, m.width * way[0], m.sides));
			}
			for (boolean with : new boolean[]{true, false})
			{
				set(map, with ? List.of(wide) : List.of());
				final BufferedImage p = larger(c, s, way[0], way[1]);
				made.put(way[0] + "x" + way[1] + (with ? "" : " bare"), p);
				if (with)
				{
					ImageIO.write(p, "png", out.resolve("smooth-" + way[0] + "x" + way[1] + ".png").toFile());
				}
			}
			final int n = 600;
			final int[] q = new int[n * 2];
			final Bench.Camera big = c.enlarged(way[0]);
			bench.samples = way[1];
			glGenQueries(q);
			for (int i = 0; i < n; i++)
			{
				glQueryCounter(q[i * 2], GL_TIMESTAMP);
				bench.frame(big, null, stage ->
				{
				});
				glQueryCounter(q[i * 2 + 1], GL_TIMESTAMP);
				if (i % 4 == 3)
				{
					glFinish();
				}
			}
			final double[] t = new double[n - 200];
			for (int i = 200; i < n; i++)
			{
				t[i - 200] = (glGetQueryObjecti64(q[i * 2 + 1], GL_QUERY_RESULT) - glGetQueryObjecti64(q[i * 2], GL_QUERY_RESULT)) / 1e6;
			}
			Arrays.sort(t);
			System.out.printf("%d times as large, %d samples: graphics card %.2f ms a frame (10%%: %.2f)%n", way[0], way[1], at(t, .5), at(t, .1));
		}
		final BufferedImage best = made.get("4x4"), bare = made.get("4x4 bare");
		made.forEach((name, p) ->
		{
			if (name.endsWith("bare") || p == best)
			{
				return;
			}
			double sum = 0, all = 0;
			int n = 0, most = 0, far = 0;
			for (int y = 0; y < c.height; y++)
			{
				for (int x = 0; x < c.width; x++)
				{
					final int a = off(best.getRGB(x, y), p.getRGB(x, y));
					all += a * a;
					// Where marks are, by the good picture
					if (off(best.getRGB(x, y), bare.getRGB(x, y)) > 2)
					{
						sum += a * a;
						n++;
						most = Math.max(most, a);
						far += a > 16 ? 1 : 0;
					}
				}
			}
			System.out.printf("%s: marks off by %.2f of 255 (rms, %d pixels), at most %d, %.1f%% over 16; whole picture %.2f%n", name, Math.sqrt(sum / n), n, most,
				100.0 * far / n, Math.sqrt(all / c.width / c.height));
		});
	}

	private static int off(int a, int b)
	{
		return Math.max(Math.abs((a >> 16 & 255) - (b >> 16 & 255)), Math.max(Math.abs((a >> 8 & 255) - (b >> 8 & 255)), Math.abs((a & 255) - (b & 255))));
	}

	/** Against RuneLite's own clickboxes: every character alone, without a line. */
	private void clickboxes(Path map, List<Bench.Camera> cameras, Bench.Shot s, Path out) throws Exception
	{
		set(map, List.of());
		moving = l -> { };
		clickboxes = true;
		outlineWidth = 0;
		final Bench.Camera camera = cameras.get(s.frame);
		final Bench.Step after = stage ->
		{
			if (stage.equals("a-scenery"))
			{
				handOver();
			}
		};
		outlined = List.of();
		bench.frame(camera, s, after);
		final BufferedImage plain = bench.picture();
		long theirs = 0, ours = 0, both = 0, ns = 0, nsTheirs = 0;
		int boxes = 0;
		final List<Character> all = characters(s);
		for (Character c : all)
		{
			outlined = List.of(c);
			bench.frame(camera, s, after);
			final BufferedImage got = bench.picture();
			final long start = System.nanoTime();
			final Shape shape = Perspective.getClickbox(bench.client, bench.client.getTopLevelWorldView(), c.model, 0, 0, 0, 0);
			nsTheirs += System.nanoTime() - start;
			if (shape == null)
			{
				continue;
			}
			final BufferedImage mask = new BufferedImage(plain.getWidth(), plain.getHeight(), BufferedImage.TYPE_INT_ARGB);
			final Graphics2D g = mask.createGraphics();
			g.scale((double) camera.width / camera.canvasWidth, (double) camera.height / camera.canvasHeight);
			g.fill(shape);
			g.dispose();
			long t = 0, o = 0, b = 0;
			for (int y = 0; y < plain.getHeight(); y++)
			{
				for (int x = 0; x < plain.getWidth(); x++)
				{
					final boolean in = mask.getRGB(x, y) != 0, drawn = off(got.getRGB(x, y), plain.getRGB(x, y)) > 20;
					t += in ? 1 : 0;
					o += drawn ? 1 : 0;
					b += in && drawn ? 1 : 0;
				}
			}
			theirs += t;
			ours += o;
			both += b;
			boxes++;
			if (t > 0 && b < 0.9 * Math.max(t, o))
			{
				System.out.printf("  %s: theirs %d, ours %d, both %d pixels%n", c.name, t, o, b);
			}
		}
		System.out.printf("%d clickboxes: theirs %d, ours %d, both %d pixels; theirs took %d us each%n", boxes, theirs, ours, both, nsTheirs / 1000 / Math.max(1, boxes));
		outlined = all;
		outlineWidth = 1.5f;
		bench.frame(camera, s, after);
		ImageIO.write(bench.picture(), "png", out.resolve("clickboxes.png").toFile());
		clickboxes = false;
	}

	/** Larvae as Demonic Larva Tracker marks them, in different widths. Only pictures. */
	private void larvae(Path map, List<Bench.Camera> cameras, Bench.Shot s, Path out) throws Exception
	{
		set(map, List.of());
		final List<Character> all = characters(s);
		all.removeIf(c -> !c.name.contains("larva"));
		for (Character c : all)
		{
			c.argb = c.name.contains("melee") ? 0xFFFF0000 : c.name.contains("range") ? 0xFF00FF00 : c.name.contains("magic") ? 0xFF0000FF : 0xFFFFFFFF;
		}
		outlined = all;
		feather = 1;
		for (int percent : new int[]{100, 150, 200})
		{
			outlineWidth = percent / 100f;
			moving = l ->
			{
				for (Character c : all)
				{
					l.area(0, c.x >> 7 << 7 | 64, c.y >> 7 << 7 | 64, 1, c.argb, 0, outlineWidth, Layer.Style.WHOLE);
				}
			};
			bench.frame(cameras.get(s.frame), s, stage ->
			{
				if (stage.equals("a-scenery"))
				{
					handOver();
				}
			});
			ImageIO.write(bench.picture(), "png", out.resolve("larvae-" + percent + ".png").toFile());
		}
	}

	private void outlines(Path map, List<Bench.Camera> cameras, List<Path> shots, Path out) throws Exception
	{
		set(map, List.of());
		Bench.Shot most = null;
		List<Character> all = List.of();
		for (Path p : shots)
		{
			final Bench.Shot s = Bench.shot(p);
			if (map.equals(p.resolveSibling(String.format("map-%03d", s.map))))
			{
				final List<Character> c = characters(s);
				if (c.size() > all.size())
				{
					all = c;
					most = s;
				}
			}
		}
		if (most == null)
		{
			System.out.println("no characters on this map");
			return;
		}
		final Bench.Shot s = most;
		outlined = all;
		for (int i = 0; i < 3; i++)
		{
			outlineWidth = new float[]{1, 2, 6}[i];
			feather = new float[]{1, 0, 4}[i];
			bench.frame(cameras.get(s.frame), s, stage ->
			{
				if (stage.equals("a-scenery"))
				{
					handOver();
				}
			});
			ImageIO.write(bench.picture(), "png", out.resolve("outline-" + (int) outlineWidth + ".png").toFile());
		}
		System.out.printf("outlines: %s, %d characters%n", s.dir.getFileName(), all.size());
		if (!LOOKS)
		{
			outlineWidth = feather = 1;
			frames(all, cameras.get(s.frame));
			outlineWidth = 4;
			frames(all, cameras.get(s.frame));
		}
		outlineWidth = feather = 1;
		final List<Bench.Camera> here = List.of(cameras.get(s.frame));
		for (int n : new int[]{1, 5, all.size()})
		{
			outlined = all.subList(0, Math.min(n, all.size()));
			time(outlined.size() + " outlines of 1 px", here);
		}
		outlineWidth = 4;
		time(outlined.size() + " outlines of 4 px", here);
		hulls = true;
		bench.frame(cameras.get(s.frame), s, stage ->
		{
			if (stage.equals("a-scenery"))
			{
				handOver();
			}
		});
		ImageIO.write(bench.picture(), "png", out.resolve("hulls.png").toFile());
		time(outlined.size() + " hulls", here);
		hulls = false;
		outlined = List.of();
	}

	@Override
	public float labelSize()
	{
		return 1;
	}

	@Override
	public int distance()
	{
		return 1000;
	}

	@Override
	public void failed()
	{
		throw new IllegalStateException("marks failed");
	}

	static Ground ground(Path map) throws Exception
	{
		try (DataInputStream in = Bench.open(map.resolve("ground.bin")))
		{
			final int[][][] h = new int[in.readInt()][in.readInt()][];
			in.readInt();
			for (int[][] a : h)
			{
				for (int i = 0; i < a.length; i++)
				{
					a[i] = Bench.ints(in);
				}
			}
			final byte[][][] s = new byte[in.readInt()][in.readInt()][in.readInt()];
			for (byte[][] a : s)
			{
				for (byte[] b : a)
				{
					in.readFully(b);
				}
			}
			return new Ground(h, s, (s[0].length - 104) / 2);
		}
	}

	static List<Mark> tiles(Path map, float width, int fill) throws Exception
	{
		final List<Mark> l = new ArrayList<>();
		for (String line : Files.readAllLines(map.resolve("marks.txt")))
		{
			final String[] p = line.split(" ", 5);
			l.add(new Mark(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), fill, width));
		}
		return l;
	}

	private static double at(double[] sorted, double part)
	{
		return sorted[(int) Math.min(sorted.length - 1, sorted.length * part)];
	}

	void set(Path map, List<List<Mark>> m) throws Exception
	{
		ground = map == null ? flat() : ground(map);
		marks = m;
		scene.changed();
	}

	/** Pictures and time of what moves: squares under NPCs of all sizes, in all styles, and labels. */
	private void moving(Path map, List<Bench.Camera> cameras, Bench.Shot s, Path out) throws Exception
	{
		// A square on the grid is the tile there
		set(map, List.of(List.of(new Mark(54, 54, 0, 0xFF00FF60, 0x5000FF60, 2))));
		bench.frame(cameras.get(s.frame), s, st ->
		{
		});
		final BufferedImage still = bench.picture();
		set(map, List.of());
		moving = l -> l.area(0, 54.5f * 128, 54.5f * 128, 1, 0xFF00FF60, 0x5000FF60, 2, Layer.Style.WHOLE);
		bench.frame(cameras.get(s.frame), s, st ->
		{
		});
		System.out.printf("a tile that could move instead of one that cannot: %d pixels changed%n", Bench.compare(still, bench.picture(), 2)[0]);

		moving = l ->
		{
			l.area(0, 50 * 128 + 20, 50 * 128 + 90, 1, 0xFFFFFF00, 0x14FFFF00, 2, Layer.Style.WHOLE);
			l.area(0, 53 * 128 + 50, 50 * 128 + 10, 2, 0xFF00FFFF, 0x1400FFFF, 2, Layer.Style.DASHES);
			l.area(0, 57 * 128, 50 * 128, 3, 0xFFFF60FF, 0x14FF60FF, 2, Layer.Style.CORNERS);
			l.area(0, 52.5f * 128, 56.5f * 128, 5, 0xFFFF4040, 0x14FF4040, 2, Layer.Style.WHOLE);
			l.around(0, new int[]{48, 49, 50, 50, 51, 51, 50, 50, 49, 49, 48, 48}, new int[]{60, 60, 60, 61, 61, 62, 62, 63, 63, 62, 62, 61}, 12, 0xFFFFFFFF, 1);
		};
		labels = l ->
		{
			l.label(0, 52.5f * 128, 56.5f * 128, "Bandos 12", 0xFFFFFF00);
			l.label(0, 50 * 128 + 20, 50 * 128 + 90, "true tile", 0xFFFFFFFF);
			l.label(0, 57 * 128, 50 * 128, "Quick (jump) ÀÉ gj", 0xFF00FFFF);
		};
		scene.changed();
		bench.frame(cameras.get(s.frame), s, st ->
		{
		});
		ImageIO.write(bench.picture(), "png", out.resolve("moving.png").toFile());

		for (int n : new int[]{10, 100, 400})
		{
			final int[] frame = {0};
			labels = l ->
			{
			};
			moving = l ->
			{
				final int f = frame[0]++;
				for (int i = 0; i < n; i++)
				{
					l.area(0, (30 + i * 7 % 40) * 128 + (f + i * 13) % 128, (30 + i * 11 % 40) * 128 + (f + i * 29) % 128, 1 + i % 4, 0xFF00FFFF, 0x1400FFFF, 1, Layer.Style.WHOLE);
				}
			};
			scene.changed();
			time(n + " NPCs", cameras);
		}
		moving = l ->
		{
		};
		labels = l ->
		{
			for (int i = 0; i < 100; i++)
			{
				l.label(0, (30 + i % 10 * 4) * 128, (30 + i / 10 * 4) * 128, "tile " + i, 0xFFFFFFFF);
			}
		};
		scene.changed();
		time("100 labels", cameras);
		labels = moving;
	}

	private static Ground flat()
	{
		return new Ground(new int[4][105][105], new byte[4][104][104], 0);
	}

	private boolean timing;

	private final SceneHook.Listener listener = new SceneHook.Listener()
	{
		@Override
		public void newContext()
		{
			scene.newContext();
		}

		@Override
		public void sceneStarted(net.runelite.api.Scene sc, float cameraX, float cameraY, float cameraZ, float pitch, float yaw,
			int minLevel, int level, int maxLevel)
		{
			scene.sceneStarted(sc, cameraX, cameraY, cameraZ, pitch, yaw, minLevel, level, maxLevel);
		}

		@Override
		public void boatStarted(net.runelite.api.Scene sc, float[] place)
		{
			scene.boatStarted(sc, place);
		}

		@Override
		public void character(net.runelite.api.Scene sc, GameObject object, Model model, int orient, int x, int y, int z)
		{
			scene.character(sc, object, model, orient, x, y, z);
		}

		@Override
		public void beforeCharacters(net.runelite.api.Scene sc)
		{
			if (!timing)
			{
				scene.beforeCharacters(sc);
			}
		}

		@Override
		public void sceneEnding(net.runelite.api.Scene sc)
		{
			if (!timing)
			{
				scene.sceneEnding(sc);
			}
		}

		@Override
		public void sceneSwapped(net.runelite.api.Scene sc)
		{
			scene.sceneSwapped(sc);
		}

		@Override
		public void failed(Throwable t)
		{
			scene.failed(t);
		}
	};

	private void time(String name, List<Bench.Camera> cameras) throws Exception
	{
		if (LOOKS)
		{
			return;
		}
		final int n = 3000;
		final double[] cpu = new double[n], gpu = new double[n];
		final int[] q = new int[n];
		glGenQueries(q);
		final long[] start = new long[1];
		timing = true;
		try
		{
			for (int i = 0; i < n; i++)
			{
				final int f = i;
				// Measure marks alone in the middle of a real frame without double-running via the hook
				bench.frame(cameras.get(i % cameras.size()), null, stage ->
				{
					if (stage.equals("a-scenery"))
					{
						glBeginQuery(GL_TIME_ELAPSED, q[f]);
						start[0] = System.nanoTime();
						handOver();
						scene.beforeCharacters(bench.scene);
						scene.sceneEnding(bench.scene);
						cpu[f] = (System.nanoTime() - start[0]) / 1e3;
						glEndQuery(GL_TIME_ELAPSED);
					}
				});
				if (i % 20 == 19)
				{
					glFinish();
				}
			}
		}
		finally
		{
			timing = false;
		}
		for (int i = 0; i < n; i++)
		{
			gpu[i] = glGetQueryObjecti64(q[i], GL_QUERY_RESULT) / 1e3;
		}
		final double[] c = Arrays.copyOfRange(cpu, 1000, n), g = Arrays.copyOfRange(gpu, 1000, n);
		Arrays.sort(c);
		Arrays.sort(g);
		System.out.printf("%s, %d pieces: CPU %.1f us (99%%: %.1f), graphics card %.1f us (99%%: %.1f), bake %.2f ms%n",
			name, scene.pieces(), at(c, .5), at(c, .99), at(g, .5), at(g, .99), scene.baked / 1e6);
	}

	/** x and y on the picture, from the GPU plugin's own matrix. */
	private double[] project(Bench.Camera c, double x, double y, double z)
	{
		final double dx = x - c.x, dy = y - c.y, dz = z - c.z;
		final double sp = Math.sin(c.pitch), cp = Math.cos(c.pitch), sy = Math.sin(c.yaw), cy = Math.cos(c.yaw);
		final double x1 = dx * cy + dz * sy, z1 = dz * cy - dx * sy, y2 = dy * cp - z1 * sp, z2 = z1 * cp + dy * sp;
		// viewport with its extra pixel on each side
		final int w = (int) Math.ceil((double) c.width / c.canvasWidth * c.viewWidth) + 2, h = (int) Math.ceil((double) c.height / c.canvasHeight * c.viewHeight) + 2;
		return new double[]{(x1 / z2 * c.scale * 2 / c.viewWidth + 1) * w / 2 - 1, (y2 / z2 * c.scale * 2 / c.viewHeight + 1) * h / 2 - 1};
	}

	private void wiggle(List<Bench.Camera> cameras, List<Mark> m, double cx, double cz, boolean line, String name) throws Exception
	{
		set(null, List.of(m));
		final int frames = 400, around = 10;
		final double[][] e = new double[frames][];
		for (int i = 0; i < frames; i++)
		{
			final Bench.Camera c = cameras.get(0).copy();
			c.yaw += i * .00045f;
			c.x = (float) (52 * 128 + 64 + Math.sin(c.yaw) * Math.cos(c.pitch) * 1500);
			c.z = (float) (53 * 128 + 64 - Math.cos(c.yaw) * Math.cos(c.pitch) * 1500);
			final double[] want = project(c, cx, 0, cz);
			bench.frame(c, null, stage ->
			{
				if (stage.equals("a-scenery"))
				{
					glClearColor(0, 0, 0, 1);
					glClear(GL_COLOR_BUFFER_BIT);
				}
			});
			final BufferedImage p = bench.picture();
			double w = 0, wx = 0, wy = 0;
			for (int y = (int) want[1] - 130; y < want[1] + 130; y++)
			{
				for (int x = (int) want[0] - 160; x < want[0] + 160; x++)
				{
					final int v = p.getRGB(x, y) & 255;
					w += v;
					wx += v * (x + .5);
					wy += v * (y + .5);
				}
			}
			e[i] = new double[]{wx / w - want[0], wy / w - want[1]};
			if (line)
			{
				// Only across it: along it the centre moves with every pixel that is a little brighter
				final double[] to = project(c, cx + 64, 0, cz);
				final double len = Math.hypot(to[0] - want[0], to[1] - want[1]), nx = (want[1] - to[1]) / len, ny = (to[0] - want[0]) / len;
				e[i] = new double[]{e[i][0] * nx + e[i][1] * ny, 0};
			}
		}
		// The centre of a border is not the centre of the tile, and slowly moves as the view turns. Wiggle is what
		// differs from the frames around
		double sum = 0, most = 0;
		for (int i = around; i < frames - around; i++)
		{
			double mx = 0, my = 0;
			for (int k = i - around; k <= i + around; k++)
			{
				mx += e[k][0] / (2 * around + 1);
				my += e[k][1] / (2 * around + 1);
			}
			final double d = Math.hypot(e[i][0] - mx, e[i][1] - my);
			sum += d * d;
			most = Math.max(most, d);
		}
		System.out.printf("%s: wiggle %.4f px, at most %.4f%n", name, Math.sqrt(sum / (frames - 2 * around)), most);
	}

	/** Two tiles sharing a side, all around: the pixel in the middle of each one's line must keep its colour. */
	private void shared(List<Bench.Camera> cameras) throws Exception
	{
		set(null, List.of(List.of(new Mark(51, 53, 0, 0xFFFF2020, 0, 3), new Mark(51, 54, 0, 0xFFFFFFFF, 0, 3))));
		int wrong = 0;
		final int frames = 1500;
		for (int i = 0; i < frames; i++)
		{
			final Bench.Camera c = cameras.get(0).copy();
			c.yaw = i * .0042f;
			c.pitch = .4f + .5f * i / frames;
			c.x = (float) (52 * 128 + 64 + Math.sin(c.yaw) * Math.cos(c.pitch) * 1500);
			c.y = (float) (-Math.sin(c.pitch) * 1500);
			c.z = (float) (53 * 128 + 64 - Math.cos(c.yaw) * Math.cos(c.pitch) * 1500);
			bench.frame(c, null, stage ->
			{
			});
			final BufferedImage p = bench.picture();
			final double[] m = project(c, 51.5 * 128, 0, 54 * 128), w = project(c, 51 * 128, 0, 54 * 128);
			final double len = Math.hypot(m[0] - w[0], m[1] - w[1]);
			// Left of west to east is north, the white tile; the picture's y goes down
			final double nx = (m[1] - w[1]) / len, ny = -(m[0] - w[0]) / len;
			final int white = p.getRGB((int) (m[0] + 1.5 * nx), (int) (m[1] + 1.5 * ny)), red = p.getRGB((int) (m[0] - 1.5 * nx), (int) (m[1] - 1.5 * ny));
			wrong += (white & 255) > 200 && (red & 255) < 100 && (red >> 16 & 255) > 200 ? 0 : 1;
		}
		System.out.printf("red and white tile sharing a side: a wrong colour in %d of %d frames%n", wrong, frames);
	}

	/** See-through lines from low and high: nothing may be darker where pieces meet. */
	private void seeThrough(List<Bench.Camera> cameras, Path out) throws Exception
	{
		final List<Mark> m = new ArrayList<>();
		for (int x = 0; x < 3; x++)
		{
			for (int y = 0; y < 3; y++)
			{
				m.add(new Mark(51 + x, 52 + y, 0, x == 1 && y == 1 ? 0x80FF0000 : 0x80FFFFFF, 0, 8));
			}
		}
		m.add(new Mark(55, 52, 0, 0x80FFFFFF, 0, 8, Mark.WEST | Mark.NORTH));
		m.add(new Mark(56, 52, 0, 0x80FFFFFF, 0, 8, Mark.NORTH | Mark.EAST));
		m.add(new Mark(55, 54, 0, 0x80FFFFFF, 0, 8, Mark.SOUTH | Mark.EAST));
		set(null, List.of(m));
		int k = 0;
		for (float pitch : new float[]{.15f, .4f, 1.1f})
		{
			int over = 0;
			for (int i = 0; i < 60; i++)
			{
				final Bench.Camera c = cameras.get(0).copy();
				c.yaw = .3f + i * .105f;
				c.pitch = pitch;
				c.x = (float) (53 * 128 + 64 + Math.sin(c.yaw) * Math.cos(c.pitch) * 1000);
				c.y = (float) (-Math.sin(c.pitch) * 1000);
				c.z = (float) (53 * 128 + 64 - Math.cos(c.yaw) * Math.cos(c.pitch) * 1000);
				bench.frame(c, null, stage ->
				{
					if (stage.equals("a-scenery"))
					{
						glClearColor(0, 0, 0, 1);
						glClear(GL_COLOR_BUFFER_BIT);
					}
				});
				final BufferedImage p = bench.picture();
				if (i == 0)
				{
					ImageIO.write(p, "png", out.resolve("see-through-" + k++ + ".png").toFile());
				}
				for (int y = 0; y < p.getHeight(); y++)
				{
					for (int x = 0; x < p.getWidth(); x++)
					{
						over += (p.getRGB(x, y) >> 16 & 255) > 131 ? 1 : 0;
					}
				}
			}
			System.out.printf("see-through lines, camera pitch %.2f: %d pixels drawn twice in 60 views%n", pitch, over);
		}
	}

	public static void main(String[] args) throws Exception
	{
		Bench.context();
		final Path recording = Paths.get(args[0]), out = Files.createDirectories(Paths.get(args[1]));
		final MarksBench b = new MarksBench();
		final Bench bench = b.bench;
		final List<Bench.Camera> cameras = Bench.cameras(recording);
		final Path shotDir = Replay.children(recording, "shot-").get(0);
		final Bench.Shot s = Bench.shot(shotDir);
		final Path map = recording.resolve(String.format("map-%03d", s.map));
		bench.settings(s);
		bench.map(map);

		// Nothing changes with the marks empty, though they set and restore everything
		final BufferedImage[] plain = new BufferedImage[3];
		for (int i = 0; i < 3; i++)
		{
			plain[1] = plain[0];
			bench.frame(cameras.get(s.frame), s, st ->
			{
			});
			plain[0] = bench.picture();
			if (i > 0)
			{
				System.out.printf("the same frame again without marks: %d pixels changed%n", Bench.compare(plain[0], plain[1], 0)[0]);
			}
		}
		bench.hook.add(b.listener);
		b.set(map, List.of(List.of(new Mark(75, 12, 0, 0xFFFFFFFF, 0xFFFFFFFF, 2))));
		bench.frame(cameras.get(s.frame), s, st ->
		{
		});
		plain[1] = bench.picture();
		final int[] d = Bench.compare(plain[0], plain[1], 0);
		bench.frame(cameras.get(s.frame + 1), s, st ->
		{
		});
		bench.frame(cameras.get(s.frame), s, st ->
		{
		});
		System.out.printf("and with a frame of another view in between: %d%n", Bench.compare(plain[0], bench.picture(), 0)[0]);
		System.out.printf("a mark out of sight: %d pixels changed%n", d[0]);

		final int fill = 50 << 24;
		final List<Mark> tiles = tiles(map, 2, fill), lines = new ArrayList<>();
		if (args.length > 2)
		{
			tiles.add(new Mark(53, 54, 0, 0xFF00FF60, 0x5000FF60, 2));
			tiles.add(new Mark(54, 54, 0, 0xFF00FF60, 0x5000FF60, 2));
			tiles.add(new Mark(60, 50, 0, 0xFFFFA000, fill, 2));
			tiles.add(new Mark(59, 50, 0, 0xFFFFA000, fill, 2));
			for (int i = 0; i < 8; i++)
			{
				lines.add(new Mark(47, 50 + i, 0, 0xB4FF5EFB, 0, 3, Mark.WEST));
				lines.add(new Mark(47 + i, 58, 0, 0xB4FF5EFB, 0, 3, Mark.SOUTH));
			}
		}
		if (Boolean.getBoolean("smooth"))
		{
			final List<Mark> both = new ArrayList<>(tiles);
			both.addAll(lines);
			b.smooth(map, cameras, s, both, out);
			final int err = glGetError();
			System.out.println("gl error " + err);
			System.exit(err == 0 ? 0 : 1);
		}
		if (Boolean.getBoolean("clickboxes"))
		{
			b.clickboxes(map, cameras, s, out);
			final int err = glGetError();
			System.out.println("gl error " + err);
			System.exit(err == 0 ? 0 : 1);
		}
		if (Boolean.getBoolean("larvae"))
		{
			b.larvae(map, cameras, s, out);
			final int err = glGetError();
			System.out.println("gl error " + err);
			System.exit(err == 0 ? 0 : 1);
		}
		b.set(map, List.of(tiles, lines));
		bench.frame(cameras.get(s.frame), s, st ->
		{
		});
		ImageIO.write(bench.picture(), "png", out.resolve("marks.png").toFile());
		b.time("the recording's marks", cameras);

		final Random r = new Random(1);
		for (int n : OUTLINES ? new int[0] : new int[]{680, 3400})
		{
			final List<Mark> many = new ArrayList<>(tiles);
			while (many.size() < n)
			{
				many.add(new Mark(10 + r.nextInt(84), 10 + r.nextInt(84), 0, 0xFFBCECB8, fill, 2));
			}
			b.set(map, List.of(many));
			b.time(n + " marks", cameras);
		}

		if (!OUTLINES)
		{
			b.moving(map, cameras, s, out);
		}
		b.outlines(map, cameras, Replay.children(recording, "shot-"), out);
		if (LOOKS || OUTLINES)
		{
			final int err = glGetError();
			System.out.println("gl error " + err);
			System.exit(err == 0 ? 0 : 1);
		}
		b.wiggle(cameras, List.of(new Mark(53, 54, 0, 0, 0xFFFFFFFF, 0)), 53.5 * 128, 54.5 * 128, false, "a filled tile");
		b.wiggle(cameras, List.of(new Mark(53, 54, 0, 0xFFFFFFFF, 0, 2)), 53.5 * 128, 54.5 * 128, false, "a border of 2 px");
		b.wiggle(cameras, List.of(new Mark(53, 54, 0, 0xFFFFFFFF, 0, 1.5f, Mark.SOUTH)), 53.5 * 128, 54 * 128, true, "a line of 1.5 px");
		b.shared(cameras);
		b.seeThrough(cameras, out);
		final int err = glGetError();
		System.out.println("gl error " + err);
		System.exit(err == 0 ? 0 : 1);
	}
}
