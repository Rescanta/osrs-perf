package com.rescanta.perf;

import com.google.common.collect.Table;
import com.rescanta.gpumarkers.Ground;
import com.rescanta.gpumarkers.Layer;
import com.rescanta.gpumarkers.MarkScene;
import com.rescanta.gpumarkers.Outlines;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.imageio.ImageIO;
import net.runelite.api.ItemLayer;
import net.runelite.api.Player;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.plugins.grounditems.GroundItemsConfig;
import net.runelite.client.plugins.grounditems.GroundItemsPlugin;
import net.runelite.client.plugins.grounditems.config.DespawnTimerMode;
import net.runelite.client.plugins.grounditems.config.ItemHighlightMode;
import net.runelite.client.plugins.grounditems.config.OwnershipFilterMode;
import net.runelite.client.plugins.grounditems.config.PriceDisplayMode;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import static org.lwjgl.opengl.GL33C.*;

/** Items on the ground, drawn by us and by RuneLite's own overlay: MAIN=com.rescanta.perf.TakeoverBench run.sh RECORDING OUT */
public final class TakeoverBench
{
	private static final int BASE_X = 3200, BASE_Y = 3200;

	/** The map without what was loaded around it. */
	private static <T> T[] part(T[] levels, int from)
	{
		final T[] to = levels.clone();
		for (int l = 0; l < to.length; l++)
		{
			final Object[] rows = Arrays.copyOfRange((Object[]) to[l], from, from + 104);
			for (int i = 0; i < rows.length; i++)
			{
				rows[i] = rows[i] instanceof int[] ? Arrays.copyOfRange((int[]) rows[i], from, from + 104) : Arrays.copyOfRange((byte[]) rows[i], from, from + 104);
			}
			@SuppressWarnings("unchecked") final T level = (T) rows;
			to[l] = level;
		}
		return to;
	}

	/** A recorded scene with the player in it, as plugins see it through the game's interfaces. */
	static final class Place
	{
		final Bench bench;
		final Bench.Shot shot;
		final Bench.Camera camera;
		final Ground ground;
		final WorldView view;

		Place(Path recording, int which) throws Exception
		{
			Bench.context();
			bench = new Bench();
			final Bench.Shot s = shot = Bench.shot(Replay.children(recording, "shot-").get(which));
			final Path map = recording.resolve(String.format("map-%03d", s.map));
			final Bench.Camera camera = this.camera = Bench.cameras(recording).get(s.frame);
			bench.settings(s);
			bench.map(map);

			ground = MarksBench.ground(map);
			final int from = GpuInside.<Integer>get(ground, "offset");
			final int[][][] heights = part(GpuInside.<int[][][]>get(ground, "heights"), from);
			final byte[][][] settings = part(GpuInside.<byte[][][]>get(ground, "settings"), from);
			final Map<String, Function<Object[], Object>> says = bench.viewSays, player = new HashMap<>();
			says.put("getBaseX", a -> BASE_X);
			says.put("getBaseY", a -> BASE_Y);
			says.put("getSizeX", a -> 104);
			says.put("getSizeY", a -> 104);
			says.put("getTileHeights", a -> heights);
			says.put("getTileSettings", a -> settings);
			final byte[][][] extended = GpuInside.get(ground, "settings");
			bench.sceneSays.put("getExtendedTileSettings", a -> extended);
			says.put("getTileHeight", a ->
			{
				final int x = (int) a[0], y = (int) a[1], fx = x & 127, fy = y & 127;
				final int[][] h = heights[(int) a[2]];
				final int south = h[x >> 7][y >> 7] * (128 - fx) + h[Math.min(103, (x >> 7) + 1)][y >> 7] * fx >> 7,
					north = h[x >> 7][Math.min(103, (y >> 7) + 1)] * (128 - fx) + h[Math.min(103, (x >> 7) + 1)][Math.min(103, (y >> 7) + 1)] * fx >> 7;
				return south * (128 - fy) + north * fy >> 7;
			});
			final WorldView wv = view = bench.client.getTopLevelWorldView();
			final LocalPoint me = new LocalPoint(camera.playerX, camera.playerY, wv);
			player.put("getLocalLocation", a -> me);
			player.put("getWorldView", a -> wv);
			final Player self = Bench.stand(Player.class, player);
			bench.clientSays.put("getLocalPlayer", a -> self);
			bench.clientSays.put("getWorldView", a -> wv);
		}
	}

	public static void main(String[] args) throws Exception
	{
		final Path out = Files.createDirectories(Paths.get(args[1]));
		final Place place = new Place(Paths.get(args[0]), 0);
		final Bench bench = place.bench;
		final Bench.Shot s = place.shot;
		final Bench.Camera camera = place.camera;
		final WorldView wv = place.view;
		final Ground ground = place.ground;
		final Map<String, Function<Object[], Object>> config = new HashMap<>();

		final GroundItemsPlugin plugin = new GroundItemsPlugin();
		final Table<WorldPoint, Integer, Object> items = GpuInside.get(plugin, "collectedGroundItems");
		final int x = camera.playerX >> 7, y = camera.playerY >> 7;
		final Object[][] things = {{"Bones", 1, 0, -1}, {"Coins", 1234567, 0, 0xFFFFA000}, {"Rune platebody", 1, 38400, 0xFF66B2FF}, {"Garlic", 1, 1, -1}, {"Adamant arrow", 40, 640, 0xFF99FF99}};
		for (int i = 0; i < 12; i++)
		{
			final WorldPoint at = new WorldPoint(BASE_X + x + (i < 5 ? 2 : i % 4 - 6), BASE_Y + y + (i < 5 ? 1 : i / 4), camera.plane);
			final Map<String, Function<Object[], Object>> layer = new HashMap<>();
			layer.put("getWorldLocation", a -> at);
			layer.put("getWorldView", a -> wv);
			layer.put("getHeight", a -> 0);
			final Object[] t = things[i % things.length];
			final Object b = GpuInside.call(Class.forName("net.runelite.client.plugins.grounditems.GroundItem"), "builder");
			for (Object[] p : new Object[][]{{"id", i + 1000}, {"itemId", i + 1000}, {"name", t[0]}, {"quantity", t[1]}, {"itemLayer", Bench.stand(ItemLayer.class, layer)},
				{"haPrice", t[2]}, {"gePrice", 2L * (int) t[2]}, {"spawnTime", i == 3 ? null : Instant.now().minusSeconds(i * 9)}, {"isPrivate", i % 5 == 1},
				{"despawnTime", Duration.ofSeconds(180)}, {"visibleTime", Duration.ofSeconds(60)}})
			{
				GpuInside.set(b, (String) p[0], p[1]);
			}
			final Object item = GpuInside.call(b, "build");
			GpuInside.set(item, "color", new Color((int) t[3], true));
			GpuInside.set(item, "highlighted", i == 2);
			items.put(at, i + 1000, item);
		}

		final DespawnTimerMode[] timers = {DespawnTimerMode.OFF};
		final boolean[] outline = {false}, tiles = {true};
		config.put("itemHighlightMode", a -> ItemHighlightMode.BOTH);
		config.put("priceDisplayMode", a -> PriceDisplayMode.HA);
		config.put("ownershipFilterMode", a -> OwnershipFilterMode.TAKEABLE);
		config.put("groundItemTimers", a -> timers[0]);
		config.put("textOutline", a -> outline[0]);
		config.put("highlightTiles", a -> tiles[0]);
		final GroundItemsConfig set = Bench.stand(GroundItemsConfig.class, config);

		final Object marks = Bench.make("com.rescanta.gpumarkers.ItemMarks", bench.client, set);
		GpuInside.call(marks, "start", plugin);
		final Overlay overlay = (Overlay) Bench.make("net.runelite.client.plugins.grounditems.GroundItemsOverlay", bench.client, plugin, set);
		final long[] time = {0, 0};
		final MarkScene scene = new MarkScene(bench.client, GpuInside.<GpuPluginConfig>get(bench.gpu, "config"), FontManager::getRunescapeFont, new MarkScene.Source()
		{
			@Override
			public Ground ground()
			{
				return ground;
			}

			@Override
			public void still(Layer to)
			{
			}

			@Override
			public void moving(Layer to)
			{
				try
				{
					final long start = System.nanoTime();
					GpuInside.call(marks, "moving", to, 1f);
					time[0] += System.nanoTime() - start;
				}
				catch (ReflectiveOperationException e)
				{
					throw new IllegalStateException(e);
				}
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
			}
		});

		final Bench.Step nothing = stage ->
		{
		};
		bench.frame(camera, s, nothing);
		for (int pass = 0; pass < 3; pass++)
		{
			timers[0] = pass == 0 ? DespawnTimerMode.OFF : pass == 1 ? DespawnTimerMode.SECONDS : DespawnTimerMode.TICKS;
			outline[0] = pass == 2;
			GpuInside.call(marks, "settings");
			bench.hook.add(scene);
			bench.frame(camera, s, nothing);
			final BufferedImage ours = bench.picture();
			scene.free();
			bench.hook.remove(scene);
			bench.frame(camera, s, nothing);
			final BufferedImage theirs = bench.picture();
			final Graphics2D g = theirs.createGraphics();
			g.scale((double) camera.width / camera.canvasWidth, (double) camera.height / camera.canvasHeight);
			g.setFont(FontManager.getRunescapeFont());
			overlay.render(g);
			g.dispose();
			ImageIO.write(ours, "png", out.resolve("items-" + pass + "-ours.png").toFile());
			ImageIO.write(theirs, "png", out.resolve("items-" + pass + "-theirs.png").toFile());
		}

		// Time, on the client thread
		final BufferedImage canvas = new BufferedImage(camera.canvasWidth, camera.canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE);
		final Graphics2D g = canvas.createGraphics();
		g.setFont(FontManager.getRunescapeFont());
		bench.hook.add(scene);
		final int n = 4000;
		for (DespawnTimerMode timer : new DespawnTimerMode[]{DespawnTimerMode.OFF, DespawnTimerMode.SECONDS})
		{
			timers[0] = timer;
			outline[0] = tiles[0] = timer != DespawnTimerMode.OFF;
			GpuInside.call(marks, "settings");
			for (int i = 0; i < 2 * n; i++)
			{
				if (i == n)
				{
					time[0] = time[1] = 0;
				}
				if (i % 100 == 0)
				{
					// A game tick
					GpuInside.call(marks, "changed", true);
				}
				bench.frame(camera, null, nothing);
				final long start = System.nanoTime();
				overlay.render(g);
				time[1] += System.nanoTime() - start;
				if (i % 4 == 3)
				{
					// Without it the driver keeps the buffers of thousands of frames the graphics card has not drawn yet
					org.lwjgl.opengl.GL11C.glFinish();
				}
				if (i % 2000 == 0)
				{
					System.out.println(Bench.memory("/proc/self/status", "RssAnon:", "RssShmem:") + " MB in memory");
				}
			}
			final int err = glGetError();
			System.out.printf("%d items, timers, tiles and outlines %s: ours %.1f us a frame, theirs %.1f us, gl error %d%n", items.size(), tiles[0] ? "on" : "off",
				time[0] / 1e3 / n, time[1] / 1e3 / n, err);
			if (err != 0)
			{
				System.exit(1);
			}
		}
		System.exit(0);
	}
}
