package com.rescanta.perf;

import com.rescanta.gpumarkers.Ground;
import com.rescanta.gpumarkers.Layer;
import com.rescanta.gpumarkers.MarkScene;
import com.rescanta.gpumarkers.Outlines;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import net.runelite.client.config.Config;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import static org.lwjgl.opengl.GL33C.*;

/**
 * A route of the hub plugin Shortest Path, drawn by us and by its own overlay, in all its styles: pictures, and time on the
 * client thread. MAIN=com.rescanta.perf.PathBench run.sh RECORDING OUT SHORTEST-PATH.jar, the jar from ~/.runelite/plugins.
 * -Dshot=N picks the recorded picture.
 */
public final class PathBench
{
	private static final int BASE = 3200;
	private static final String[] LOOKS = {"TILES", "LINES", "ARROW_LINE", "TURN_MARKERS", "TRACER"};

	private final ClassLoader loader;
	private final Map<String, Object> settings = new HashMap<>();
	private final Object scheduler, planner, theirSettings, plugin, sailing;
	private final Overlay overlay;
	private List<Object> path = new ArrayList<>();
	private boolean done = true;
	private Set<Integer> targets = Set.of();

	private Class<?> type(String name) throws ClassNotFoundException
	{
		return Class.forName("shortestpath." + name, true, loader);
	}

	private Object make(String name, Object... args) throws ReflectiveOperationException
	{
		for (Constructor<?> c : type(name).getDeclaredConstructors())
		{
			if (c.getParameterCount() == args.length)
			{
				c.setAccessible(true);
				return c.newInstance(args);
			}
		}
		throw new NoSuchMethodException(name);
	}

	private Object one(String type, String name) throws ReflectiveOperationException
	{
		return type(type).getField(name).get(null);
	}

	private PathBench(Path jar, Object client) throws Exception
	{
		loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, PathBench.class.getClassLoader());
		final Object config = Proxy.newProxyInstance(loader, new Class<?>[]{type("ShortestPathConfig"), type("settings.KeyedValues"), Config.class},
			(proxy, m, args) -> m.getName().equals("value") ? settings.get(args[0]) : null);
		theirSettings = type("settings.Settings").getMethod("wrap", type("ShortestPathConfig")).invoke(null, config);
		scheduler = make("scheduler.PathScheduler", client, null, theirSettings, null, null);
		sailing = make("sailing.SailingService", client, null);
		final Object state = make("scheduler.PathRenderState", scheduler, sailing, theirSettings), annotator = make("presentation.PathAnnotator", client, null, null);
		planner = make("presentation.RoutePlanner", annotator);
		overlay = (Overlay) make("overlay.PathTileOverlay", client, null, theirSettings, state, scheduler, annotator, planner);
		plugin = make("ShortestPathPlugin");
		GpuInside.set(plugin, "pathOverlay", overlay);
	}

	/** Another search with this route, as the plugin does it. */
	private void search() throws ReflectiveOperationException
	{
		final List<Object> now = List.copyOf(path);
		final Object goals = type("pathfinder.Targets").getMethod("at", java.util.Collection.class).invoke(null, targets);
		GpuInside.set(scheduler, "pathfinder", Proxy.newProxyInstance(loader, new Class<?>[]{type("pathfinder.ActiveSearch")}, (proxy, m, args) ->
		{
			switch (m.getName())
			{
				case "getPath":
					return now;
				case "isDone":
					return done;
				case "getTargets":
					return goals;
				case "getStart":
					return at(0, 0, 0);
				case "equals":
					return proxy == args[0];
				case "hashCode":
					return System.identityHashCode(proxy);
				default:
					return null;
			}
		}));
	}

	/** The route takes something out of a bank on its way. */
	private void bank(int tile) throws ReflectiveOperationException
	{
		final Object search = GpuInside.get(scheduler, "pathfinder"), plan = planner.getClass().getMethod("planFor", type("pathfinder.ActiveSearch")).invoke(planner, search);
		GpuInside.set(planner, "plan", make("presentation.RoutePlan", GpuInside.get(plan, "path"), GpuInside.get(plan, "hints"),
			make("presentation.RoutePlan$BankStop", 0, tile, List.of("Law rune", "Dramen staff"), Set.of()), Set.of(), -1));
	}

	private static int at(int x, int y, int plane)
	{
		return BASE + x | BASE + y << 15 | plane << 30;
	}

	private void step(int x, int y, int plane, Object transport, boolean sea) throws ReflectiveOperationException
	{
		path.add(make("pathfinder.PathStep", at(x, y, plane), one("pathfinder.BankVisitState", "CARRIED"), transport, sea));
	}

	private Object transport(int from, int to, String type, String text) throws ReflectiveOperationException
	{
		final Object b = make("transport.Transport$TransportBuilder");
		GpuInside.set(b, "origin", from);
		GpuInside.set(b, "destination", to);
		GpuInside.set(b, "type", one("transport.TransportType", type));
		GpuInside.set(b, "displayInfo", text);
		return b.getClass().getMethod("build").invoke(b);
	}

	/** Directions as on a keypad (8 is north), each with how many steps. */
	private int[] walk(int x, int y, int plane, String way) throws ReflectiveOperationException
	{
		for (String part : way.split("[ ,]"))
		{
			final int key = part.charAt(0) - '1', dx = key % 3 - 1, dy = key / 3 - 1;
			for (int i = 0; i < Integer.parseInt(part.substring(1)); i++)
			{
				x += dx;
				y += dy;
				step(x, y, plane, null, false);
			}
		}
		return new int[]{x, y};
	}

	public static void main(String[] args) throws Exception
	{
		final Path out = Files.createDirectories(Paths.get(args[1]));
		final TakeoverBench.Place place = new TakeoverBench.Place(Paths.get(args[0]), Integer.getInteger("shot", 0));
		final Bench bench = place.bench;
		final Bench.Camera camera = place.camera;
		final PathBench b = new PathBench(Paths.get(args[2]), bench.client);
		final int x = camera.playerX >> 7, y = camera.playerY >> 7, plane = camera.plane;

		// Round about, over a tile twice, by a teleport at the end, and a place nearby that was asked for too
		b.step(x, y, plane, null, false);
		final String way = System.getProperty("way", "84 95 68 33 26 14 45 76 85 910 612 88");
		final int[] end = b.walk(x, y, plane, way);
		b.step(end[0] + 2, end[1] - 6, plane, b.transport(at(end[0], end[1], plane), at(end[0] + 2, end[1] - 6, plane), "TELEPORTATION_SPELL", "Varrock Teleport"), false);
		final int[] last = b.walk(end[0] + 2, end[1] - 6, plane, "65 34");
		b.targets = Set.of(at(last[0], last[1], plane), at(x + 5, y + 5, plane));
		b.settings.put("showTileCounter", b.one("TileCounter", "REMAINING"));
		b.settings.put("showTransportInfo", true);
		b.settings.put("colourPath", new Color(255, 0, 0));
		b.search();
		final List<Object> walked = b.path;

		final Object marks = Bench.make("com.rescanta.gpumarkers.PathTiles", bench.client);
		GpuInside.call(marks, "start", b.plugin);
		GpuInside.call(marks, "settings");
		// In ns: ours in every frame, theirs, ours when the route is another one
		final long[] time = new long[3];
		final MarkScene[] all = {null};
		final MarkScene scene = all[0] = new MarkScene(bench.client, GpuInside.<GpuPluginConfig>get(bench.gpu, "config"), FontManager::getRunescapeFont, new MarkScene.Source()
		{
			private void timed(int which, String what, Object... with)
			{
				try
				{
					final long start = System.nanoTime();
					if (Boolean.TRUE.equals(GpuInside.call(marks, what, with)))
					{
						all[0].changed();
					}
					time[which] += System.nanoTime() - start;
				}
				catch (ReflectiveOperationException e)
				{
					throw new IllegalStateException(e);
				}
			}

			@Override
			public Ground ground()
			{
				return place.ground;
			}

			@Override
			public void prepare()
			{
				timed(0, "changed", false);
			}

			@Override
			public void still(Layer to)
			{
				timed(2, "still", to, 1f);
			}

			@Override
			public void moving(Layer to)
			{
				timed(0, "moving", to, 1f);
			}

			@Override
			public void outlines(Outlines to)
			{
			}

			@Override
			public int distance()
			{
				return 104;
			}

			@Override
			public float labelSize()
			{
				return 1;
			}

			@Override
			public void failed()
			{
				System.out.println("failed");
				System.exit(1);
			}
		});

		final Bench.Step nothing = stage ->
		{
		};
		bench.frame(camera, place.shot, nothing);
		for (int pass = 0; pass < LOOKS.length + 3; pass++)
		{
			final boolean own = pass < LOOKS.length;
			final String name = own ? LOOKS[pass].toLowerCase() : pass == LOOKS.length ? "searching" : pass == LOOKS.length + 1 ? "sea" : "unreachable";
			b.settings.put("pathStyle", b.one("TileStyle", own ? LOOKS[pass] : name.equals("sea") ? "LINES" : "TILES"));
			b.settings.put("showTeleportPulse", name.equals("lines"));
			b.done = !name.equals("searching");
			b.path = walked;
			if (name.equals("sea"))
			{
				b.path = new ArrayList<>();
				b.step(x, y, plane, null, false);
				final int[] shore = b.walk(x, y, plane, "93");
				for (int[] leg : new int[][]{{0, 0}, {4, 2}, {6, 8}, {0, 14}, {-9, 14}})
				{
					b.step(shore[0] + leg[0], shore[1] + leg[1], plane, null, true);
				}
				GpuInside.set(b.scheduler, "sailingPivotX", 30);
			}
			b.targets = name.equals("unreachable") ? Set.of(at(x - 9, y + 9, plane)) : name.equals("sea") ? Set.of() : Set.of(at(last[0], last[1], plane), at(x + 5, y + 5, plane));
			b.search();
			if (name.equals("lines"))
			{
				b.bank(at(end[0], end[1], plane));
			}
			GpuInside.call(marks, "changed", true);
			scene.changed();
			bench.hook.add(scene);
			bench.frame(camera, place.shot, nothing);
			final BufferedImage ours = bench.picture();
			scene.free();
			bench.hook.remove(scene);
			scene.settingsChanged();
			bench.frame(camera, place.shot, nothing);
			final BufferedImage theirs = bench.picture();
			// Their picture is enlarged with the rest of the interface
			final BufferedImage canvas = new BufferedImage(camera.canvasWidth, camera.canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE);
			theirs(b.overlay, canvas.createGraphics());
			final Graphics2D g = theirs.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
			g.drawImage(canvas, 0, 0, theirs.getWidth(), theirs.getHeight(), null);
			g.dispose();
			ImageIO.write(ours, "png", out.resolve(name + "-ours.png").toFile());
			ImageIO.write(theirs, "png", out.resolve(name + "-theirs.png").toFile());
		}

		// Time, on the client thread
		final BufferedImage canvas = new BufferedImage(camera.canvasWidth, camera.canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE);
		final Graphics2D g = canvas.createGraphics();
		bench.hook.add(scene);
		b.path = walked;
		b.targets = Set.of(at(last[0], last[1], plane));
		final int n = Integer.getInteger("frames", 3000);
		for (String look : new String[]{"TILES", "LINES", "searching"})
		{
			b.done = !look.equals("searching");
			b.settings.put("pathStyle", b.one("TileStyle", b.done ? look : "TILES"));
			b.search();
			for (int i = 0; i < 2 * n; i++)
			{
				if (i == n)
				{
					time[0] = time[1] = time[2] = 0;
				}
				if (i % 100 == 0)
				{
					// A game tick, and the marks of another plugin have changed
					final long start = System.nanoTime();
					GpuInside.call(marks, "changed", true);
					time[0] += System.nanoTime() - start;
					scene.changed();
				}
				bench.frame(camera, null, nothing);
				final long start = System.nanoTime();
				theirs(b.overlay, g);
				time[1] += System.nanoTime() - start;
				if (i % 4 == 3)
				{
					// Without it the driver keeps the buffers of thousands of frames the graphics card has not drawn yet
					glFinish();
				}
			}
			final int err = glGetError();
			System.out.printf("%d steps, %s: ours %.1f us a frame and %.1f us to work it out, theirs %.1f us a frame, gl error %d%n", walked.size(), look.toLowerCase(),
				time[0] / 1e3 / n, time[2] / 1e3 / (n / 100), time[1] / 1e3 / n, err);
			if (err != 0)
			{
				System.exit(1);
			}
		}
		System.exit(0);
	}

	private static void theirs(Overlay overlay, Graphics2D g)
	{
		g.setFont(FontManager.getRunescapeFont());
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		overlay.render(g);
	}
}
