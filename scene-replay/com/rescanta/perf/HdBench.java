package com.rescanta.perf;

import com.rescanta.gpumarkers.Mark;
import java.awt.image.BufferedImage;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import javax.imageio.ImageIO;
import net.runelite.api.hooks.DrawCallbacks;
import static org.lwjgl.opengl.GL33C.*;
import org.lwjgl.opengl.GL45C;
import sun.misc.Unsafe;

/**
 * The marks as 117 HD gets them: its own camera, command list and memory of what it has set, over the scenery of the GPU plugin.
 * 117 HD itself needs the game to load a map and is not run. Arguments: RECORDING OUT 117HD.jar
 */
public final class HdBench
{
	/** The parts of 117 HD that marks need, without 117 HD running. */
	static final class Fake
	{
		final Object plugin, renderer, map, list, renderState, eye;

		Fake(Path jar) throws Exception
		{
			final Field u = Unsafe.class.getDeclaredField("theUnsafe");
			u.setAccessible(true);
			final Unsafe unsafe = (Unsafe) u.get(null);
			final ClassLoader hd = new URLClassLoader(new URL[]{jar.toUri().toURL()}, HdBench.class.getClassLoader());
			plugin = unsafe.allocateInstance(Class.forName("rs117.hd.HdPlugin", false, hd));
			set(plugin, "viewProjMatrix", new float[16]);
			set(plugin, "cameraPosition", new float[3]);
			renderer = Class.forName("rs117.hd.renderer.zone.ZoneRenderer", true, hd).getDeclaredConstructor().newInstance();
			set(renderer, "plugin", plugin);
			// Its map, of which only the list of water tiles is used
			final Object scenes = unsafe.allocateInstance(Class.forName("rs117.hd.renderer.zone.SceneManager", true, hd)),
				root = unsafe.allocateInstance(Class.forName("rs117.hd.renderer.zone.WorldViewContext", true, hd));
			map = unsafe.allocateInstance(Class.forName("rs117.hd.renderer.zone.ZoneSceneContext", true, hd));
			set(scenes, "root", root);
			set(root, "sceneContext", map);
			set(renderer, "sceneManager", scenes);
			list = GpuInside.get(renderer, "sceneCmd");
			renderState = GpuInside.get(renderer, "renderState");
			eye = GpuInside.get(renderer, "sceneCamera");
		}

		/** As 117 HD makes it; more: pixels of the interface that it draws on each side beyond what is seen. */
		void camera(Bench.Camera c, int more) throws Exception
		{
			final float[] at = GpuInside.get(plugin, "cameraPosition"), matrix = GpuInside.get(plugin, "viewProjMatrix");
			at[0] = c.x;
			at[1] = c.y;
			at[2] = c.z;
			call(eye, "setPosition", (Object) at);
			call(eye, "setOrientation", (Object) new float[]{c.yaw, c.pitch});
			call(eye, "setViewportWidth", c.viewWidth + 2 * more);
			call(eye, "setViewportHeight", c.viewHeight + 2 * more);
			call(eye, "setNearPlane", 50f);
			call(eye, "setZoom", (float) c.scale);
			call(eye, "getViewProjMatrix", (Object) matrix);
		}

		/** What 117 HD has set when it runs its list. */
		void before(int framebuffer, int[] viewport) throws Exception
		{
			call(GpuInside.get(renderState, "framebuffer"), "set", (Object) new int[]{GL_DRAW_FRAMEBUFFER, framebuffer});
			call(GpuInside.get(renderState, "viewport"), "set", (Object) viewport);
			call(GpuInside.get(renderState, "enable"), "set", GL_CULL_FACE);
			call(GpuInside.get(renderState, "enable"), "set", GL_DEPTH_TEST);
			call(GpuInside.get(renderState, "blendFunc"), "set", (Object) new int[]{GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ZERO, GL_ONE});
			call(renderState, "apply");
		}

		/** 117 HD binds the vertex array it remembers again before each list, so it has to be the one that is bound. */
		void remember() throws Exception
		{
			call(GpuInside.get(renderState, "vao"), "setVao", glGetInteger(GL_VERTEX_ARRAY_BINDING));
			call(renderState, "apply");
		}

		void run() throws Exception
		{
			call(list, "execute", renderState);
			call(renderState, "apply");
			call(list, "reset");
		}
	}

	/** Everything a frame of 117 HD relies on afterwards. */
	private static TreeMap<String, String> state()
	{
		final TreeMap<String, String> all = new TreeMap<>();
		final int[] one = {GL_CURRENT_PROGRAM, GL_VERTEX_ARRAY_BINDING, GL_DRAW_FRAMEBUFFER_BINDING, GL_READ_FRAMEBUFFER_BINDING, GL_ACTIVE_TEXTURE, GL_DEPTH_FUNC,
			GL_BLEND_SRC_RGB, GL_BLEND_DST_RGB, GL_BLEND_SRC_ALPHA, GL_BLEND_DST_ALPHA, GL_CULL_FACE_MODE, GL_UNIFORM_BUFFER_BINDING, GL_LOGIC_OP_MODE, GL_DRAW_BUFFER, GL45C.GL_DRAW_INDIRECT_BUFFER_BINDING};
		for (int i : one)
		{
			all.put(String.format("0x%X", i), "" + glGetInteger(i));
		}
		for (int i : new int[]{GL_BLEND, GL_DEPTH_TEST, GL_CULL_FACE, GL_MULTISAMPLE, GL_COLOR_LOGIC_OP, GL_POLYGON_OFFSET_FILL, GL_SCISSOR_TEST, GL_FRAMEBUFFER_SRGB, GL_SAMPLE_ALPHA_TO_COVERAGE})
		{
			all.put(String.format("on 0x%X", i), "" + glIsEnabled(i));
		}
		final int[] four = new int[4];
		glGetIntegerv(GL_VIEWPORT, four);
		all.put("viewport", java.util.Arrays.toString(four));
		glGetIntegerv(GL_COLOR_WRITEMASK, four);
		all.put("color mask", java.util.Arrays.toString(four));
		all.put("depth mask", "" + glGetInteger(GL_DEPTH_WRITEMASK));
		final int unit = glGetInteger(GL_ACTIVE_TEXTURE);
		for (int i = 0; i < 32; i++)
		{
			glActiveTexture(GL_TEXTURE0 + i);
			all.put("unit " + i, glGetInteger(GL_TEXTURE_BINDING_2D) + " " + glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY) + " " + glGetInteger(GL_TEXTURE_BINDING_2D_MULTISAMPLE));
		}
		glActiveTexture(unit);
		return all;
	}

	private static Object call(Object on, String name, Object... args) throws Exception
	{
		for (java.lang.reflect.Method m : on.getClass().getMethods())
		{
			if (m.getName().equals(name) && m.getParameterCount() == args.length && fits(m.getParameterTypes(), args))
			{
				m.setAccessible(true);
				return m.invoke(on, args);
			}
		}
		throw new NoSuchMethodException(name);
	}

	private static boolean fits(Class<?>[] types, Object[] args)
	{
		for (int i = 0; i < types.length; i++)
		{
			if (!types[i].isPrimitive() && args[i] != null && !types[i].isInstance(args[i]) || types[i].isPrimitive() && (args[i] == null || args[i].getClass().isArray()))
			{
				return false;
			}
		}
		return true;
	}

	private static void set(Object on, String name, Object value) throws Exception
	{
		final Field f = on.getClass().getDeclaredField(name);
		f.setAccessible(true);
		f.set(on, value);
	}

	private static void setUp(Object on, String name, Object value) throws Exception
	{
		final Field f = on.getClass().getField(name);
		f.setAccessible(true);
		f.set(on, value);
	}

	public static void main(String[] args) throws Exception
	{
		Bench.context();
		final Path recording = Paths.get(args[0]), out = Files.createDirectories(Paths.get(args[1]));
		final Fake fake = new Fake(Paths.get(args[2]));
		final Object plugin = fake.plugin, renderer = fake.renderer, map117 = fake.map, list = fake.list, renderState = fake.renderState;

		final MarksBench b = new MarksBench();
		// Getting in front of it: not while a map loads, or the game would load it again
		final com.rescanta.gpumarkers.SceneHook front = new com.rescanta.gpumarkers.SceneHook();
		GpuInside.set(front, "client", b.bench.client);
		final com.rescanta.gpumarkers.SceneHook.Listener nobody = new com.rescanta.gpumarkers.SceneHook.Listener()
		{
		};
		final DrawCallbacks regular117 = b.bench.client.getDrawCallbacks();
		b.bench.client.setDrawCallbacks((DrawCallbacks) renderer);
		for (net.runelite.api.GameState game : new net.runelite.api.GameState[]{net.runelite.api.GameState.LOADING, net.runelite.api.GameState.LOGIN_SCREEN, net.runelite.api.GameState.LOGGED_IN})
		{
			b.bench.clientSays.put("getGameState", x -> game);
			front.add(nobody);
			System.out.printf("%s: %s, 117 HD %s%n", game, front.active() ? "in front" : "waits", GpuInside.call(front, "hd"));
			front.remove(nobody);
			b.bench.client.setDrawCallbacks((DrawCallbacks) renderer);
		}
		b.bench.client.setDrawCallbacks(regular117);
		final Bench bench = b.bench;
		final Bench.Shot s = Bench.shot(Replay.children(recording, "shot-").get(0));
		final Path map = recording.resolve(String.format("map-%03d", s.map));
		final Bench.Camera c = Bench.cameras(recording).get(s.frame);
		bench.settings(s);
		bench.map(map);

		final List<Mark> tiles = MarksBench.tiles(map, 2, 50 << 24);
		for (int i = -3; i <= 3; i++)
		{
			tiles.add(new Mark((c.playerX >> 7) + i, (c.playerY >> 7) + 2, c.plane, 0xFF00FF60, 0x5000FF60, 2));
			tiles.add(new Mark((c.playerX >> 7) + i, (c.playerY >> 7) - 2, c.plane, 0xFFFFA000, 0x50FFA000, 2));
		}
		b.outlined = MarksBench.characters(s);
		b.set(map, List.of(tiles));
		// The river: every tile of the lowest level as low as the marks in it
		final com.rescanta.gpumarkers.Ground ground = MarksBench.ground(map);
		final int[][][] heights = GpuInside.get(ground, "heights");
		final int offset = GpuInside.<Integer>get(ground, "offset"), size = heights[0].length - 1;
		final int low = heights[0][(c.playerX >> 7) + offset][(c.playerY >> 7) + 2 + offset];
		final byte[] flags = new byte[4 * size * size];
		int wet = 0;
		for (int x = 0; x < size; x++)
		{
			for (int y = 0; y < size; y++)
			{
				if (Math.abs(heights[0][x][y] - low) < 10 && Math.abs(heights[0][x + 1][y + 1] - low) < 10)
				{
					flags[x + y * size] = 1;
					wet++;
				}
			}
		}
		setUp(map117, "tileFlags", flags);
		setUp(map117, "sizeX", size);
		setUp(map117, "sizeZ", size);
		setUp(map117, "sceneOffset", offset);
		System.out.printf("%d tiles with water, at %d%n", wet, low);
		System.out.printf("%d tiles, %d outlines, %d x %d, %d samples%n", tiles.size(), b.outlined.size(), c.width, c.height, s.samples);

		// No marks, then the regular way
		bench.frame(c, s, st ->
		{
		});
		final BufferedImage none = bench.picture();
		bench.hook.add(b.scene);
		bench.frame(c, s, st ->
		{
			if (st.equals("a-scenery"))
			{
				b.handOver();
			}
		});
		final BufferedImage regular = bench.picture();
		ImageIO.write(regular, "png", out.resolve("gpu.png").toFile());
		b.scene.free();
		bench.hook.remove(b.scene);

		// In Stretched Mode 117 HD draws a little more on each side than is seen. Whole pixels here, so that the pictures can be compared
		final int more = Integer.getInteger("more", 0);
		final int out117 = Math.round((float) more * c.width / c.canvasWidth);
		System.out.printf("interface %d x %d, view %d x %d%n", c.canvasWidth, c.canvasHeight, c.viewWidth, c.viewHeight);
		fake.camera(c, more);
		final float[] at = GpuInside.get(plugin, "cameraPosition"), matrix = GpuInside.get(plugin, "viewProjMatrix");

		b.scene.newContext();
		// 117 HD leaves this as OpenGL has it, unlike the GPU plugin
		GL45C.glClipControl(GL_LOWER_LEFT, GL45C.GL_NEGATIVE_ONE_TO_ONE);
		final TreeMap<?, ?>[] seen = new TreeMap<?, ?>[4];
		final Object scenes = Bench.make("com.rescanta.gpumarkers.HdScene", renderer, (java.util.function.Consumer<net.runelite.api.Scene>) b.scene::beforeCharacters, (java.util.function.Consumer<net.runelite.api.Scene>) b.scene::sceneEnding);
		BufferedImage ours = null;
		final int[] target = new int[5];
		for (int frame = 0; frame < 3; frame++)
		{
			call(list, "reset");
			final int f = frame;
			bench.frame(c, s, st ->
			{
				if (st.equals("a-scenery"))
				{
					GpuInside.call(b.scene, "camera", matrix, at, GpuInside.call(scenes, "water"));
					b.scene.sceneStarted(bench.scene, c.x, c.y, c.z, c.pitch, c.yaw, c.minLevel, c.level, c.maxLevel);
					b.handOver();
					GpuInside.call(scenes, "start");
					GpuInside.call(scenes, "beforeCharacters", bench.scene);
					// As scenePass() does before it runs the list
					final int fbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), program = glGetInteger(GL_CURRENT_PROGRAM);
					final int[] v = new int[4];
					glGetIntegerv(GL_VIEWPORT, v);
					final int[] old = v.clone();
					if (more > 0)
					{
						// Around what the GPU plugin draws, which begins one pixel outside of the picture
						v[0] -= out117;
						v[1] -= out117;
						v[2] += 2 * out117;
						v[3] += 2 * out117;
						glViewport(v[0], v[1], v[2], v[3]);
					}
					target[0] = fbo;
					System.arraycopy(v, 0, target, 1, 4);
					fake.before(fbo, v);
					glDisable(GL_BLEND);
					fake.remember();
					seen[0] = state();
					call(list, "execute", renderState);
					call(renderState, "apply");
					seen[1] = state();
					glViewport(old[0], old[1], old[2], old[3]);
					glUseProgram(program);
					glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE);
					call(list, "reset");
				}
			});
			// What comes at the end of the list
			glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target[0]);
			glEnable(GL_CULL_FACE);
			glEnable(GL_DEPTH_TEST);
			glViewport(target[1], target[2], target[3], target[4]);
			GpuInside.call(scenes, "last", bench.scene);
			fake.remember();
			seen[2] = state();
			ImageIO.write(bench.picture(), "png", out.resolve("before-water.png").toFile());
			glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target[0]);
			call(list, "execute", renderState);
			call(renderState, "apply");
			seen[3] = state();
			ours = bench.picture();
			boolean bad = false;
			for (int i = 0; i < 4; i += 2)
			{
				for (Object k : seen[i].keySet())
				{
					if (!seen[i].get(k).equals(seen[i + 1].get(k)))
					{
						System.out.printf("frame %d, %s: %s was %s, is %s%n", f, i == 0 ? "marks" : "outlines", k, seen[i].get(k), seen[i + 1].get(k));
						bad = true;
					}
				}
			}
			final int e = glGetError();
			if (e != 0)
			{
				System.out.printf("frame %d: gl error 0x%X%n", f, e);
				bad = true;
			}
			if (bad)
			{
				System.exit(1);
			}
		}
		ImageIO.write(ours, "png", out.resolve("hd.png").toFile());
		System.out.printf("pixels with marks: %d; between the GPU plugin's way and 117 HD's: %d differ, by at most %d of 255; by more than 8: %d, 40: %d%n",
			Bench.compare(none, regular, 0)[0], Bench.compare(regular, ours, 0)[0], Bench.compare(regular, ours, 0)[1], Bench.compare(regular, ours, 8)[0], Bench.compare(regular, ours, 40)[0]);
		System.exit(glGetError() == 0 ? 0 : 1);
	}
}
