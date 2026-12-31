package com.rescanta.perf;

import com.rescanta.gpumarkers.Ground;
import com.rescanta.gpumarkers.Layer;
import com.rescanta.gpumarkers.Mark;
import com.rescanta.gpumarkers.MarkScene;
import com.rescanta.gpumarkers.Outlines;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.imageio.ImageIO;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Scene;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.ui.FontManager;
import static org.lwjgl.opengl.GL33C.*;
import org.lwjgl.opengl.GL45C;

/**
 * Marks on boats, with a recording made on one: MAIN=com.rescanta.perf.BoatBench run.sh RECORDING OUT [117HD.jar]. Pictures, where the tiles are
 * compared with RuneLite's own, that nothing else changes, and time.
 */
public final class BoatBench implements MarkScene.Source
{
	private final Bench bench = new Bench();
	private final MarkScene scene;
	private Ground ground;
	private List<MarksBench.Character> characters = List.of();
	/** Of another plugin: half see-through on the left, with a white line that goes up to the right. */
	private static final BufferedImage SIGN = new BufferedImage(24, 20, BufferedImage.TYPE_INT_ARGB);

	static
	{
		for (int i = 0; i < 24 * 20; i++)
		{
			SIGN.setRGB(i % 24, i / 24, Math.abs(i % 24 - (19 - i / 24)) < 2 ? 0xFFFFFFFF : i % 24 < 12 ? 0x80D02020 : 0xFFD02020);
		}
	}

	/** 0 nothing, 1 tiles, 2 tiles, labels, pictures, arrows and outlines. */
	private int what;

	private BoatBench() throws Exception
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
		if (what == 0)
		{
			return;
		}
		final List<Mark> marks = new ArrayList<>();
		final WorldView view = to.view();
		final boolean boat = !view.isTopLevel();
		final int x0 = boat ? 0 : (int) x / 128 - 12, y0 = boat ? 0 : (int) y / 128 - 12;
		final int wide = boat ? view.getSizeX() : 25, high = boat ? view.getSizeY() : 25;
		for (int i = 0; i < wide; i++)
		{
			for (int j = 0; j < high; j++)
			{
				final int argb = boat ? (i + j & 1) == 0 ? 0xFFFF40FF : 0xFFFFFFFF : (i + j & 1) == 0 ? 0xFF00E5FF : 0xFFFFC400;
				marks.add(new Mark(x0 + i, y0 + j, view.getPlane(), argb, argb & 0xFFFFFF | 0x30000000, 2));
			}
		}
		to.tiles(marks);
		if (what == 2)
		{
			to.label(view.getPlane(), (x0 + wide / 2) * 128 + 64, (y0 + 2) * 128 + 64, boat ? "Deck" : "Sea", 0xFFFFFF);
			// A picture and an arrow in the middle of a tile each, as Quest Helper has them
			to.picture(view.getPlane(), (x0 + wide / 2) * 128 + 64, (y0 + high / 2) * 128 + 64, 0, SIGN);
			to.pointer(view.getPlane(), (x0 + wide / 2) * 128 + 64, (y0 + high / 2 - 2) * 128 + 64, 30, boat ? 0xFFFF40FF : 0xFF00FFFF);
		}
	}

	@Override
	public void moving(Layer to)
	{
	}

	@Override
	public void outlines(Outlines to)
	{
		if (what < 2)
		{
			return;
		}
		final int id = to.view().isTopLevel() ? -1 : to.view().getId();
		if (id == -1)
		{
			around(to);
		}
		for (int i = 0; i < characters.size(); i++)
		{
			final MarksBench.Character c = characters.get(i);
			if (c.boat() != id)
			{
				continue;
			}
			switch (i % 3)
			{
				case 0:
					to.character(c.renderable()).outline(0xFFFFFFFF, 2, 0);
					break;
				case 1:
					to.character(c.renderable()).hull(0xFF00FF00, 0x3000FF00, 2);
					break;
				default:
					to.character(c.renderable()).clickbox(0xFFFFFF00, 0x40FFFF00, 1, 0xFFFFFF00, 0x40FFFF00);
			}
		}
	}

	/** A line around the boat's deck, over everything, turned as the boat is: has to follow the deck's edge. */
	private void around(Outlines to)
	{
		final float sin = Perspective.SINEF[turned], cos = Perspective.COSINEF[turned];
		final float[][] c = new float[4][];
		for (int i = 0; i < 4; i++)
		{
			final float across = i < 2 ? 192 : -192, along = i == 0 || i == 3 ? -448 : 448;
			c[i] = new float[]{atX + across * cos + along * sin, 0, atY + along * cos - across * sin};
		}
		try
		{
			GpuInside.call(to, "above", c, 0xFFFF0000, 1f);
		}
		catch (ReflectiveOperationException e)
		{
			throw new IllegalStateException(e);
		}
	}

	@Override
	public int distance()
	{
		return 60;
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

	private float x, y;
	private int turned, atX, atY;

	private void frame(Bench.Camera c, Bench.Shot s) throws Exception
	{
		final int[] boat = {0};
		bench.frame(c, s, stage ->
		{
			if (stage.equals("boat"))
			{
				final Bench.Boat b = s.boats.get(boat[0]++);
				hand(b.id, b.scene);
			}
			else if (stage.equals("a-scenery"))
			{
				hand(-1, bench.scene);
			}
		});
	}

	/** The same frame with 117 HD's camera and list, over the scenery of the GPU plugin. */
	private BufferedImage hd(HdBench.Fake fake, Bench.Camera c, Bench.Shot s) throws Exception
	{
		scene.newContext();
		scene.changed();
		GL45C.glClipControl(GL_LOWER_LEFT, GL45C.GL_NEGATIVE_ONE_TO_ONE);
		final Object steps = Bench.make("com.rescanta.gpumarkers.HdScene", fake.renderer, (Consumer<Scene>) scene::beforeCharacters, (Consumer<Scene>) scene::sceneEnding);
		fake.camera(c, 0);
		final float[] at = GpuInside.get(fake.plugin, "cameraPosition"), matrix = GpuInside.get(fake.plugin, "viewProjMatrix");
		final int[] boat = {0}, target = new int[5];
		final boolean[] started = {false};
		bench.frame(c, s, stage ->
		{
			if (!started[0] && (stage.equals("boats") || stage.equals("a-scenery")))
			{
				started[0] = true;
				GpuInside.call(steps, "start");
				scene.camera(matrix, at, null);
				scene.sceneStarted(bench.scene, c.x, c.y, c.z, c.pitch, c.yaw, c.minLevel, c.level, c.maxLevel);
				hand(-1, bench.scene);
				GpuInside.call(steps, "beforeCharacters", bench.scene);
				list(fake, target);
			}
			else if (stage.equals("boat"))
			{
				final Bench.Boat b = s.boats.get(boat[0]++);
				scene.boatStarted(b.scene, b.place);
				hand(b.id, b.scene);
				GpuInside.call(steps, "beforeCharacters", b.scene);
				list(fake, target);
			}
		});
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target[0]);
		glEnable(GL_CULL_FACE);
		glEnable(GL_DEPTH_TEST);
		glViewport(target[1], target[2], target[3], target[4]);
		GpuInside.call(steps, "last", bench.scene);
		fake.run();
		final BufferedImage picture = bench.picture();
		// So that it is as before for the GPU plugin
		scene.free();
		scene.newContext();
		return picture;
	}

	private void hand(int boat, Scene to)
	{
		for (MarksBench.Character k : characters)
		{
			if (k.boat() == boat)
			{
				k.to(scene, to);
			}
		}
	}

	/** Runs 117 HD's list in the middle of the GPU plugin's frame. */
	private static void list(HdBench.Fake fake, int[] target) throws Exception
	{
		final int program = glGetInteger(GL_CURRENT_PROGRAM);
		final int[] v = new int[4];
		glGetIntegerv(GL_VIEWPORT, v);
		target[0] = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
		System.arraycopy(v, 0, target, 1, 4);
		fake.before(target[0], v);
		glDisable(GL_BLEND);
		fake.run();
		glUseProgram(program);
		glViewport(v[0], v[1], v[2], v[3]);
		glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE);
	}

	/** How far our tile corners are from RuneLite's, which are whole pixels of the interface: the largest distance and the average. */
	private double[] corners(Bench.Shot s, Bench.Camera c) throws Exception
	{
		final Object deck = GpuInside.<Map<?, ?>>get(scene, "decks").get(s.mine), part = GpuInside.get(deck, "part");
		final float[] m = GpuInside.get(part, "matrix");
		final float[] at = {GpuInside.<Float>get(part, "cameraX"), GpuInside.<Float>get(part, "cameraY"), GpuInside.<Float>get(part, "cameraZ")};
		final Ground deckGround = GpuInside.get(deck, "ground");
		double most = 0, sum = 0;
		int n = 0;
		for (String l : Files.readAllLines(s.dir.resolve("tiles.txt")))
		{
			final int[] t = Arrays.stream(l.split(" ")).mapToInt(Integer::parseInt).toArray();
			final int level = (int) GpuInside.call(deckGround, "level", t[2], t[0], t[1]);
			for (int k = 0; k < 4; k++)
			{
				final int px = t[0] + (k == 1 || k == 2 ? 1 : 0), py = t[1] + (k > 1 ? 1 : 0);
				final double dx = px * 128 - at[0], dy = height(deckGround, level, px, py) - at[1], dz = py * 128 - at[2];
				final double w = m[3] * dx + m[7] * dy + m[11] * dz + m[15];
				final double sx = c.viewX + ((m[0] * dx + m[4] * dy + m[8] * dz) / w + 1) / 2 * c.viewWidth;
				final double sy = c.viewY + (1 - (m[1] * dx + m[5] * dy + m[9] * dz) / w) / 2 * c.viewHeight;
				double near = 1e9;
				for (int i = 3; i + 1 < t.length; i += 2)
				{
					near = Math.min(near, Math.hypot(sx - t[i], sy - t[i + 1]));
				}
				most = Math.max(most, near);
				sum += near;
				n++;
			}
		}
		return new double[]{most, sum / n, n};
	}

	private static int height(Ground g, int level, int x, int y) throws Exception
	{
		final java.lang.reflect.Method m = Ground.class.getDeclaredMethod("height", int.class, int.class, int.class);
		m.setAccessible(true);
		return (int) m.invoke(g, level, x, y);
	}

	public static void main(String[] args) throws Exception
	{
		Bench.context();
		new BoatBench().run(Paths.get(args[0]), Files.createDirectories(Paths.get(args[1])), args.length > 2 ? new HdBench.Fake(Paths.get(args[2])) : null);
		System.exit(0);
	}

	private void run(Path recording, Path out, HdBench.Fake fake) throws Exception
	{
		final List<Bench.Camera> cameras = Bench.cameras(recording);
		final WorldView top = bench.client.getTopLevelWorldView();
		final Map<String, Function<Object[], Object>> player = new HashMap<>();
		final Player self = Bench.stand(Player.class, player);
		int map = -1;
		double most = 0, sum = 0;
		int n = 0;
		Bench.Shot last = null;
		final List<Path> shots = Replay.children(recording, "shot-");
		final int step = Integer.getInteger("step", 1);
		for (int k = 0; k < shots.size(); k += step)
		{
			final Path p = shots.get(k);
			final Bench.Shot s = Bench.shot(p);
			if (s.map != map)
			{
				map = s.map;
				bench.map(recording.resolve(String.format("map-%03d", map)));
				ground = MarksBench.ground(recording.resolve(String.format("map-%03d", map)));
			}
			bench.settings(s);
			bench.boats(recording, s);
			characters = MarksBench.characters(s);
			final Bench.Camera c = cameras.get(s.frame);
			final Bench.Boat mine = s.boats.stream().filter(b -> b.id == s.mine).findFirst().orElse(null);
			if (mine == null)
			{
				continue;
			}
			x = mine.place[12];
			y = mine.place[14];
			atX = mine.numbers[6];
			atY = mine.numbers[7];
			turned = mine.numbers[8];
			final WorldView view = bench.boatViews.get(mine.map);
			player.put("getWorldView", a -> view);
			player.put("getLocalLocation", a -> new LocalPoint(576, 704, view));
			bench.clientSays.put("getLocalPlayer", a -> self);
			final Map<String, Function<Object[], Object>> entity = new HashMap<>(), all = new HashMap<>();
			entity.put("transformToMainWorld", a -> new LocalPoint((int) x, (int) y, top));
			final Object boat = Bench.stand(net.runelite.api.WorldEntity.class, entity);
			all.put("byIndex", a -> boat);
			final Object entities = Bench.stand(net.runelite.api.IndexedObjectSet.class, all);
			bench.viewSays.put("worldEntities", a -> entities);

			frame(c, s);
			final BufferedImage first = bench.picture();
			frame(c, s);
			final BufferedImage bare = bench.picture();
			final int[] same = Bench.compare(first, bare, 0);
			what = 0;
			scene.changed();
			bench.hook.add(scene);
			frame(c, s);
			final int[] changed = Bench.compare(bare, bench.picture(), 0);
			what = 2;
			scene.changed();
			frame(c, s);
			final BufferedImage with = bench.picture();
			final double[] d = corners(s, c);
			// Adding it again makes everything anew
			scene.free();
			bench.hook.remove(scene);
			if (fake != null)
			{
				final BufferedImage hd = hd(fake, c, s);
				final int[] marked = Bench.compare(bare, with, 0), some = Bench.compare(with, hd, 0), much = Bench.compare(with, hd, 40);
				System.out.printf("  117 HD: of %d pixels with marks %d are other than with the GPU plugin, by up to %d, %d by more than 40%n", marked[0], some[0], some[1], much[0]);
				ImageIO.write(hd, "png", out.resolve(p.getFileName() + "-hd.png").toFile());
			}
			most = Math.max(most, d[0]);
			sum += d[1] * d[2];
			n += d[2];
			ImageIO.write(with, "png", out.resolve(p.getFileName() + ".png").toFile());
			final int err = glGetError();
			System.out.printf("%s: %d boats, %d characters, without marks %d pixels other by up to %d (twice the same without us: %d by up to %d), tile corners off by %.2f at most, %.2f on average, gl error %d, %d MB%n", p.getFileName(),
				s.boats.size(), characters.size(), changed[0], changed[1], same[0], same[1], d[0], d[1], err, Bench.memory("/proc/self/status", "RssAnon:", "RssShmem:"));
			if (err != 0)
			{
				System.exit(1);
			}
			last = s;
		}
		if (last == null)
		{
			System.out.println("no boat shots found");
			System.exit(1);
		}
		System.out.printf("all: tile corners off by %.2f pixels of the interface at most, %.2f on average (RuneLite's are rounded to whole ones)%n", most, sum / n);
		time(cameras.get(last.frame), last);
		if (glGetError() != 0)
		{
			System.exit(1);
		}
	}

	/** Time of a frame with and without marks, taking turns: baking them and the frames right after are left out. */
	private void time(Bench.Camera c, Bench.Shot s) throws Exception
	{
		final int turns = 90, warm = 10, counted = 20;
		final String[] names = {"no marks", "tiles", "tiles, labels, outlines"};
		final double[][] cpu = new double[3][turns * counted], gpu = new double[3][turns * counted];
		final int[] q = new int[2 * counted];
		glGenQueries(q);
		bench.hook.add(scene);
		for (int i = 0; i < turns * 3; i++)
		{
			final int k = i % 3;
			what = k;
			scene.changed();
			for (int j = -warm; j < counted; j++)
			{
				glFinish();
				if (j >= 0)
				{
					glQueryCounter(q[j * 2], GL_TIMESTAMP);
				}
				final long start = System.nanoTime();
				frame(c, s);
				if (j >= 0)
				{
					cpu[k][i / 3 * counted + j] = (System.nanoTime() - start) / 1e3;
					glQueryCounter(q[j * 2 + 1], GL_TIMESTAMP);
				}
			}
			for (int j = 0; j < counted; j++)
			{
				gpu[k][i / 3 * counted + j] = (glGetQueryObjecti64(q[j * 2 + 1], GL_QUERY_RESULT) - glGetQueryObjecti64(q[j * 2], GL_QUERY_RESULT)) / 1e3;
			}
		}
		System.out.println(Bench.memory("/proc/self/status", "RssAnon:", "RssShmem:") + " MB in memory after " + 3 * turns * (warm + counted) + " frames");
		for (int k = 0; k < 3; k++)
		{
			// The first third warms the program up
			final double[] a = Arrays.copyOfRange(cpu[k], turns * counted / 3, turns * counted), g = Arrays.copyOfRange(gpu[k], turns * counted / 3, turns * counted);
			Arrays.sort(a);
			Arrays.sort(g);
			System.out.printf("%s: client thread %.0f us, graphics card %.0f us a frame%n", names[k], a[a.length / 2], g[g.length / 2]);
		}
	}
}
