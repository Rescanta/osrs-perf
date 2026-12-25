package com.rescanta.perf;

import com.rescanta.gpumarkers.SceneHook;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.DrawManager;
import org.mockito.Mockito;
import static org.lwjgl.opengl.GL33C.*;

/**
 * check RECORDING: draws every saved frame again and compares it with the pictures the client took.
 * fake FOLDER: makes up a scene, records it with the real recorder and checks that recording.
 */
public final class Replay
{
	/** Out of 255; the game's own picture is not exactly the same twice either. */
	private static final int TOLERANCE = 2;

	private Replay()
	{
	}

	public static void main(String[] args) throws Exception
	{
		Bench.context();
		final Path dir = Paths.get(args[1]);
		final boolean ok;
		switch (args[0])
		{
			case "check":
				ok = check(dir, args.length > 2 ? Paths.get(args[2]) : null);
				break;
			case "fake":
				ok = check(fake(dir), dir);
				break;
			default:
				throw new IllegalArgumentException(args[0]);
		}
		// Mockito and the writer leave threads behind
		System.exit(ok ? 0 : 1);
	}

	static List<Path> children(Path dir, String prefix) throws Exception
	{
		try (Stream<Path> s = Files.list(dir))
		{
			return s.filter(p -> p.getFileName().toString().startsWith(prefix)).sorted().collect(Collectors.toList());
		}
	}

	private static boolean check(Path recording, Path out) throws Exception
	{
		final Bench bench = new Bench();
		final List<Bench.Camera> cameras = Bench.cameras(recording);
		int map = -1, bad = 0;
		for (Path p : children(recording, "shot-"))
		{
			if (!Files.exists(p.resolve("frame.bin")))
			{
				continue;
			}
			final Bench.Shot s = Bench.shot(p);
			if (s.map != map)
			{
				map = s.map;
				bench.map(recording.resolve(String.format("map-%03d", map)));
			}
			bench.settings(s);
			bench.boats(recording, s);
			final StringBuilder line = new StringBuilder(p.getFileName().toString());
			final boolean[] ok = {true};
			bench.frame(cameras.get(s.frame), s, stage ->
			{
				if (stage.startsWith("boat"))
				{
					return;
				}
				final File was = p.resolve(stage + ".png").toFile();
				final BufferedImage now = bench.picture();
				if (out != null)
				{
					Files.createDirectories(out);
					ImageIO.write(now, "png", out.resolve(p.getFileName() + "-" + stage + ".png").toFile());
				}
				final int[] d = Bench.compare(ImageIO.read(was), now, TOLERANCE);
				line.append(String.format("  %s: %d pixels off, by up to %d", stage, d[0], d[1]));
				ok[0] &= d[0] >= 0 && d[0] <= now.getWidth() * now.getHeight() / 10000;
			});
			System.out.println(line);
			bad += ok[0] ? 0 : 1;
		}
		final int err = glGetError();
		System.out.println(bad == 0 ? "all pictures match" : bad + " do not match");
		System.out.println("gl error " + err);
		return bad == 0 && err == 0;
	}

	private static Path fake(Path dir) throws Exception
	{
		final Path made = dir.resolve("made-up"), recorded = dir.resolve("recorded");
		FakeScene.write(made);
		System.setProperty("scenes.dir", recorded.toString());

		final Bench bench = new Bench();
		final SceneRecorderPlugin recorder = new SceneRecorderPlugin();
		final PluginManager plugins = Mockito.mock(PluginManager.class);
		Mockito.when(plugins.getPlugins()).thenReturn(Collections.emptyList());
		GpuInside.set(recorder, "client", bench.client);
		GpuInside.set(recorder, "clientThread", Bench.now());
		GpuInside.set(recorder, "drawManager", Mockito.mock(DrawManager.class));
		GpuInside.set(recorder, "pluginManager", plugins);
		GpuInside.set(recorder, "hook", bench.hook);
		final byte[][][] settings = new byte[4][184][184];
		final int[][][] heights = new int[4][185][185];
		bench.sceneSays.put("getTileHeights", a -> heights);
		bench.sceneSays.put("getExtendedTileSettings", a -> settings);
		bench.sceneSays.put("getMapRegions", a -> new int[0]);

		bench.map(made.resolve("map-000"));
		final Bench.Shot s = Bench.shot(made.resolve("shot-001"));
		bench.settings(s);
		final List<Bench.Camera> cameras = Bench.cameras(made);
		GpuInside.call(recorder, "startUp");
		final ExecutorService writer = GpuInside.get(recorder, "writer");
		for (int i = 0; i < cameras.size(); i += 5)
		{
			bench.frame(cameras.get(i), s, stage ->
			{
			});
			glFinish();
			if (i % 500 == 0)
			{
				GpuInside.set(recorder, "lastShot", 0L);
			}
		}
		GpuInside.call(recorder, "shutDown");
		writer.awaitTermination(60, TimeUnit.SECONDS);
		System.out.println("hook gone: " + !(bench.client.getDrawCallbacks() instanceof SceneHook));
		return children(recorded, "2").get(0);
	}
}
