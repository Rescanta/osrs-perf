package com.rescanta.perf;

import com.rescanta.gpumarkers.SceneHook;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.runelite.api.Client;
import net.runelite.api.FloatProjection;
import net.runelite.api.GameState;
import net.runelite.api.Point;
import net.runelite.api.Scene;
import net.runelite.api.TextureProvider;
import net.runelite.api.WorldView;
import net.runelite.api.hooks.DrawCallbacks;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.callback.RenderCallbackManager;
import net.runelite.client.ui.ClientUI;
import net.runelite.client.ui.DrawManager;
import net.runelite.rlawt.AWTContext;
import org.lwjgl.PointerBuffer;
import org.lwjgl.egl.EGL10;
import org.lwjgl.egl.EGL12;
import org.lwjgl.egl.EGL14;
import org.lwjgl.egl.EXTDeviceEnumeration;
import org.lwjgl.egl.EXTPlatformBase;
import org.lwjgl.egl.EXTPlatformDevice;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryStack;
import org.mockito.Mockito;
import static org.lwjgl.opengl.GL33C.*;

/**
 * RuneLite's own GPU plugin on the real graphics card, off screen and without the game: plays back what
 * SceneRecorderPlugin saved. The game's side is made of stand-ins that return the recorded values.
 */
final class Bench
{
	/** What the game knows in a frame. Names as in camera.bin. */
	static final class Camera
	{
		long time;
		int map, scale, viewWidth, viewHeight, viewX, viewY, canvasWidth, canvasHeight, width, height, minLevel, level, maxLevel, plane, playerX, playerY;
		float x, y, z, pitch, yaw;
		/** How often it was enlarged. */
		int factor = 1;

		/** The same view with more pixels, as Stretched Mode would do it. */
		Camera enlarged(int factor)
		{
			final Camera c = copy();
			c.width *= factor;
			c.height *= factor;
			c.factor *= factor;
			return c;
		}

		Camera copy()
		{
			final Camera c = new Camera();
			c.time = time;
			c.map = map;
			c.scale = scale;
			c.viewWidth = viewWidth;
			c.viewHeight = viewHeight;
			c.viewX = viewX;
			c.viewY = viewY;
			c.canvasWidth = canvasWidth;
			c.canvasHeight = canvasHeight;
			c.width = width;
			c.height = height;
			c.minLevel = minLevel;
			c.level = level;
			c.maxLevel = maxLevel;
			c.plane = plane;
			c.playerX = playerX;
			c.playerY = playerY;
			c.x = x;
			c.y = y;
			c.z = z;
			c.pitch = pitch;
			c.yaw = yaw;
			return c;
		}
	}

	/** Characters and animated objects of one frame. */
	static final class Things
	{
		int thread;
		float[] ranges;
		int[] data;
	}

	static final class Shot
	{
		Path dir;
		int frame, map, samples;
		Map<String, String> meta = new HashMap<>();
		List<int[]> zones = new ArrayList<>();
		List<Things> things = new ArrayList<>();
		List<Boat> boats = new ArrayList<>();
		/** The one the player is on, or -1. */
		int mine = -1;
	}

	/** A boat in one frame. */
	static final class Boat
	{
		int id, map;
		/** How it lies on the main map, by columns. */
		float[] place = new float[16];
		/** As in Boats: camera (3), floors (3), where it is (2), orientation, tint (4). */
		int[] numbers = new int[13];
		final List<int[]> zones = new ArrayList<>();
		Scene scene;
	}

	/** Ids of world views go up to here. */
	private static final int MOST_VIEWS = 4096;
	/** The world view of each boat, by the number of its map. */
	final Map<Integer, WorldView> boatViews = new HashMap<>();
	private final Map<Integer, Object> boatContexts = new HashMap<>();

	final Map<String, Function<Object[], Object>> clientSays = new HashMap<>(), sceneSays = new HashMap<>(), viewSays = new HashMap<>(), config = new HashMap<>();
	final Client client;
	final Scene scene;
	final SceneHook hook = new SceneHook();
	final Object gpu;
	Camera camera = new Camera();

	private DrawCallbacks callbacks;
	private final int[] tint = new int[4];
	private int resolveFbo;

	/** In MB: a test may have so much, buffers for the graphics card included, and has to leave so much for everything else. */
	private static final long MOST_MEMORY = Long.getLong("most.memory", 5000), LEAST_FREE = 5000;

	/** Once a test filled the whole computer with pictures it never gave back. */
	private static void watchMemory()
	{
		final Thread t = new Thread(() ->
		{
			try
			{
				while (true)
				{
					final long mine = memory("/proc/self/status", "RssAnon:", "RssShmem:"), free = memory("/proc/meminfo", "MemAvailable:");
					if (mine > MOST_MEMORY || free < LEAST_FREE)
					{
						System.out.println("STOPPED: this test has " + mine + " MB, the computer " + free + " MB left");
						System.out.flush();
						Runtime.getRuntime().halt(3);
					}
					Thread.sleep(50);
				}
			}
			catch (IOException | InterruptedException | RuntimeException e)
			{
				System.out.println("STOPPED: cannot watch the memory: " + e);
				Runtime.getRuntime().halt(3);
			}
		}, "memory");
		t.setDaemon(true);
		t.setPriority(Thread.MAX_PRIORITY);
		t.start();
	}

	static long memory(String file, String... names) throws IOException
	{
		long sum = 0;
		int found = 0;
		for (String l : Files.readAllLines(Path.of(file)))
		{
			for (String name : names)
			{
				if (l.startsWith(name))
				{
					sum += Long.parseLong(l.replaceAll("[^0-9]", ""));
					found++;
				}
			}
		}
		if (found != names.length)
		{
			throw new IOException("no " + String.join(", ", names) + " in " + file);
		}
		return sum / 1024;
	}

	static void context()
	{
		watchMemory();
		try (MemoryStack st = MemoryStack.stackPush())
		{
			final PointerBuffer devices = st.mallocPointer(8);
			final IntBuffer n = st.mallocInt(1);
			EXTDeviceEnumeration.eglQueryDevicesEXT(devices, n);
			final long display = EXTPlatformBase.eglGetPlatformDisplayEXT(EXTPlatformDevice.EGL_PLATFORM_DEVICE_EXT, devices.get(Integer.getInteger("egl.device", 0)), (IntBuffer) null);
			if (!EGL10.eglInitialize(display, st.mallocInt(1), st.mallocInt(1)))
			{
				throw new IllegalStateException("no EGL");
			}
			EGL12.eglBindAPI(EGL14.EGL_OPENGL_API);
			final PointerBuffer c = st.mallocPointer(1);
			EGL10.eglChooseConfig(display, st.ints(EGL12.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_BIT, EGL10.EGL_SURFACE_TYPE, EGL10.EGL_PBUFFER_BIT, EGL10.EGL_NONE), c, n);
			final long context = EGL10.eglCreateContext(display, c.get(0), EGL10.EGL_NO_CONTEXT, st.ints(EGL10.EGL_NONE));
			if (!EGL10.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, context))
			{
				throw new IllegalStateException("no context");
			}
		}
		GL.createCapabilities();
		System.out.println(glGetString(GL_RENDERER) + ", " + glGetString(GL_VERSION));
	}

	@SuppressWarnings("unchecked")
	static <T> T stand(Class<T> c, Map<String, Function<Object[], Object>> says)
	{
		final InvocationHandler h = (proxy, m, args) ->
		{
			final Function<Object[], Object> f = says.get(m.getName());
			if (f != null)
			{
				return f.apply(args);
			}
			if (m.isDefault())
			{
				return MethodHandles.privateLookupIn(m.getDeclaringClass(), MethodHandles.lookup())
					.unreflectSpecial(m, m.getDeclaringClass()).bindTo(proxy).invokeWithArguments(args == null ? new Object[0] : args);
			}
			if (m.getDeclaringClass() == Object.class)
			{
				return m.getName().equals("hashCode") ? (Object) System.identityHashCode(proxy) : m.getName().equals("equals") ? (Object) (proxy == args[0]) : c.getSimpleName();
			}
			final Class<?> r = m.getReturnType();
			return r.isPrimitive() && r != void.class ? Array.get(Array.newInstance(r, 1), 0) : null;
		};
		return (T) Proxy.newProxyInstance(Bench.class.getClassLoader(), new Class<?>[]{c}, h);
	}

	Bench() throws Exception
	{
		client = stand(Client.class, clientSays);
		scene = stand(Scene.class, sceneSays);
		final Map<String, Function<Object[], Object>> textures = new HashMap<>(), view = viewSays;
		textures.put("getBrightness", a -> brightness);
		final TextureProvider provider = stand(TextureProvider.class, textures);
		final WorldView wv = stand(WorldView.class, view);
		view.put("getPlane", a -> camera.plane);
		view.put("getScene", a -> scene);
		view.put("getId", a -> WorldView.TOPLEVEL);
		view.put("isTopLevel", a -> true);

		clientSays.put("getDrawCallbacks", a -> callbacks);
		clientSays.put("setDrawCallbacks", a ->
		{
			callbacks = (DrawCallbacks) a[0];
			return null;
		});
		clientSays.put("getGameState", a -> GameState.LOGGED_IN);
		clientSays.put("getTopLevelWorldView", a -> wv);
		clientSays.put("getTextureProvider", a -> provider);
		clientSays.put("getCanvasWidth", a -> camera.canvasWidth);
		clientSays.put("getCanvasHeight", a -> camera.canvasHeight);
		clientSays.put("getViewportWidth", a -> camera.viewWidth);
		clientSays.put("getViewportHeight", a -> camera.viewHeight);
		clientSays.put("getViewportXOffset", a -> camera.viewX);
		clientSays.put("getViewportYOffset", a -> camera.viewY);
		clientSays.put("isStretchedEnabled", a -> true);
		clientSays.put("getStretchedDimensions", a -> new Dimension(camera.width, camera.height));
		clientSays.put("getScale", a -> camera.scale);
		clientSays.put("getExpandedMapLoading", a -> 5);
		clientSays.put("getSkyboxColor", a -> sky);
		clientSays.put("isGpu", a -> true);
		clientSays.put("getMouseCanvasPosition", a -> new Point(-1, -1));
		clientSays.put("getCameraFpX", a -> camera.x);
		clientSays.put("getCameraFpY", a -> camera.z);
		clientSays.put("getCameraFpZ", a -> camera.y);
		clientSays.put("getCameraFpPitch", a -> camera.pitch);
		clientSays.put("getCameraFpYaw", a -> camera.yaw);
		sceneSays.put("getWorldViewId", a -> WorldView.TOPLEVEL);
		sceneSays.put("getOverrideHue", a -> (byte) tint[0]);
		sceneSays.put("getOverrideSaturation", a -> (byte) tint[1]);
		sceneSays.put("getOverrideLuminance", a -> (byte) tint[2]);
		sceneSays.put("getOverrideAmount", a -> (byte) tint[3]);

		// The user's settings where they change the picture
		final Class<?> cl = Class.forName("net.runelite.client.plugins.gpu.GpuPlugin");
		final Class<?> aa = Class.forName("net.runelite.client.plugins.gpu.config.AntiAliasingMode");
		config.put("antiAliasingMode", a -> aa.getEnumConstants()[samples == 0 ? 0 : Integer.numberOfTrailingZeros(samples)]);
		config.put("drawDistance", a -> 184);
		config.put("fogDepth", a -> fog);
		config.put("brightTextures", a -> true);
		config.put("anisotropicFilteringLevel", a -> 16);

		final ClientUI ui = Mockito.mock(ClientUI.class);
		final GraphicsConfiguration screen = Mockito.mock(GraphicsConfiguration.class);
		Mockito.when(screen.getDefaultTransform()).thenReturn(new AffineTransform());
		Mockito.when(ui.getGraphicsConfiguration()).thenReturn(screen);

		gpu = cl.getDeclaredConstructor().newInstance();
		GpuInside.set(gpu, "client", client);
		GpuInside.set(gpu, "clientUI", ui);
		GpuInside.set(gpu, "config", stand(Class.forName("net.runelite.client.plugins.gpu.GpuPluginConfig"), config));
		GpuInside.set(gpu, "textureManager", make("net.runelite.client.plugins.gpu.TextureManager"));
		GpuInside.set(gpu, "renderCallbackManager", new RenderCallbackManager());
		GpuInside.set(gpu, "drawManager", Mockito.mock(DrawManager.class));
		GpuInside.set(gpu, "awtContext", new AWTContext(null));
		GpuInside.set(gpu, "root", make("net.runelite.client.plugins.gpu.GpuPlugin$SceneContext", 23, 23));
		final Class<?> rt = Class.forName("net.runelite.client.plugins.gpu.GpuPlugin$RenderThread");
		final Object rts = Array.newInstance(rt, 4);
		for (int i = 0; i < 4; i++)
		{
			Array.set(rts, i, make(rt.getName()));
			GpuInside.set(Array.get(rts, i), "modelUploader", make("net.runelite.client.plugins.gpu.ModelUploader"));
		}
		GpuInside.set(gpu, "rts", rts);
		GpuInside.set(gpu, "fboScene", -1);
		GpuInside.set(gpu, "textureArrayId", -1);

		// The screen, only so that it exists
		AWTContext.screen = glGenFramebuffers();
		glBindFramebuffer(GL_FRAMEBUFFER, AWTContext.screen);
		final int b = glGenRenderbuffers();
		glBindRenderbuffer(GL_RENDERBUFFER, b);
		glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8, 64, 64);
		glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, b);

		GL45C.glClipControl(GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
		GpuInside.call(gpu, "initBuffers");
		GpuInside.call(gpu, "initVao");
		GpuInside.call(gpu, "initProgram");
		callbacks = (DrawCallbacks) gpu;
		GpuInside.set(hook, "client", client);
	}

	int samples = 16, fog = 1, sky;
	double brightness = .8;

	static Object make(String c, Object... args) throws Exception
	{
		for (Constructor<?> k : Class.forName(c).getDeclaredConstructors())
		{
			if (k.getParameterCount() == args.length)
			{
				k.setAccessible(true);
				return k.newInstance(args);
			}
		}
		throw new NoSuchMethodException(c);
	}

	// ---- reading a recording

	static int[] ints(DataInputStream in) throws IOException
	{
		final int[] a = new int[in.readInt()];
		final byte[] b = new byte[a.length * 4];
		in.readFully(b);
		ByteBuffer.wrap(b).asIntBuffer().get(a);
		return a;
	}

	static DataInputStream open(Path p) throws IOException
	{
		return new DataInputStream(new BufferedInputStream(Files.newInputStream(p), 1 << 16));
	}

	static List<Camera> cameras(Path recording) throws IOException
	{
		final List<Camera> all = new ArrayList<>();
		final ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(recording.resolve("camera.bin")));
		for (int at = 0; at + 96 <= b.limit(); at += 96)
		{
			b.position(at);
			final Camera c = new Camera();
			c.time = b.getLong();
			c.map = b.getInt();
			c.x = b.getFloat();
			c.y = b.getFloat();
			c.z = b.getFloat();
			c.pitch = b.getFloat();
			c.yaw = b.getFloat();
			c.scale = b.getInt();
			c.viewWidth = b.getInt();
			c.viewHeight = b.getInt();
			c.viewX = b.getInt();
			c.viewY = b.getInt();
			c.canvasWidth = b.getInt();
			c.canvasHeight = b.getInt();
			c.width = b.getInt();
			c.height = b.getInt();
			c.minLevel = b.getInt();
			c.level = b.getInt();
			c.maxLevel = b.getInt();
			c.plane = b.getInt();
			c.playerX = b.getInt();
			c.playerY = b.getInt();
			all.add(c);
		}
		return all;
	}

	static Shot shot(Path dir) throws IOException
	{
		final Shot s = new Shot();
		s.dir = dir;
		for (String l : Files.readAllLines(dir.resolve("meta.txt")))
		{
			final String[] p = l.split(" ", l.startsWith("uniform") ? 3 : 2);
			s.meta.put(l.startsWith("uniform") ? p[1] : p[0], p[p.length - 1]);
		}
		s.frame = Integer.parseInt(s.meta.get("frame"));
		s.map = Integer.parseInt(s.meta.get("scene"));
		s.samples = Integer.parseInt(s.meta.get("picture").split(" ")[2]);
		try (DataInputStream in = open(dir.resolve("frame.bin")))
		{
			for (int i = in.readInt(); i > 0; i--)
			{
				s.zones.add(ints(in));
			}
			for (int i = in.readInt(); i > 0; i--)
			{
				final Things t = new Things();
				t.thread = in.readInt();
				t.ranges = new float[in.readInt()];
				for (int k = 0; k < t.ranges.length; k++)
				{
					t.ranges[k] = in.readFloat();
				}
				t.data = ints(in);
				s.things.add(t);
			}
		}
		if (Files.exists(dir.resolve("boats.txt")))
		{
			boats(s);
		}
		return s;
	}

	private static void boats(Shot s) throws IOException
	{
		for (String l : Files.readAllLines(s.dir.resolve("boats.txt")))
		{
			final String[] p = l.split(" ");
			if (p[0].equals("mine"))
			{
				s.mine = Integer.parseInt(p[1]);
			}
			else if (p[0].equals("boat"))
			{
				final Boat b = new Boat();
				b.id = Integer.parseInt(p[1]);
				b.map = Integer.parseInt(p[3]);
				for (int i = 0; i < 16; i++)
				{
					b.place[i] = Float.parseFloat(p[5 + i]);
				}
				for (int i = 0; i < 13; i++)
				{
					b.numbers[i] = Integer.parseInt(p[p.length - 13 + i]);
				}
				s.boats.add(b);
			}
		}
		try (DataInputStream in = open(s.dir.resolve("boats.bin")))
		{
			final int n = in.readInt();
			for (int i = 0; i < n; i++)
			{
				final int id = in.readInt();
				in.readInt();
				for (int k = in.readInt(); k > 0; k--)
				{
					s.boats.get(i).zones.add(ints(in));
				}
				if (id != s.boats.get(i).id)
				{
					throw new IOException("boats of " + s.dir);
				}
			}
		}
	}

	/** Gives the GPU plugin the boats of this shot. */
	void boats(Path recording, Shot s) throws Exception
	{
		if (GpuInside.get(gpu, "subs") == null)
		{
			GpuInside.set(gpu, "subs", Array.newInstance(Class.forName("net.runelite.client.plugins.gpu.GpuPlugin$SceneContext"), MOST_VIEWS));
		}
		final Object[] subs = GpuInside.get(gpu, "subs");
		java.util.Arrays.fill(subs, null);
		for (Boat b : s.boats)
		{
			final Path dir = recording.resolve(String.format("boat-%03d", b.map));
			if (!boatContexts.containsKey(b.map))
			{
				String size = null, plane = null;
				for (String l : Files.readAllLines(dir.resolve("meta.txt")))
				{
					size = l.startsWith("size ") ? l : size;
					plane = l.startsWith("plane ") ? l : plane;
				}
				final int x = Integer.parseInt(size.split(" ")[1]), y = Integer.parseInt(size.split(" ")[2]), floor = Integer.parseInt(plane.split(" ")[1]);
				final Object made = make("net.runelite.client.plugins.gpu.GpuPlugin$SceneContext", x >> 3, y >> 3);
				zones(GpuInside.get(made, "zones"), dir.resolve("zones.bin"));
				boatContexts.put(b.map, made);

				final int[][][] heights;
				final byte[][][] settings;
				try (DataInputStream in = open(dir.resolve("ground.bin")))
				{
					heights = new int[in.readInt()][in.readInt()][in.readInt()];
					for (int[][] level : heights)
					{
						for (int i = 0; i < level.length; i++)
						{
							level[i] = ints(in);
						}
					}
					settings = new byte[in.readInt()][in.readInt()][in.readInt()];
					for (byte[][] level : settings)
					{
						for (byte[] row : level)
						{
							in.readFully(row);
						}
					}
				}
				final Map<String, Function<Object[], Object>> scene = new HashMap<>(), view = new HashMap<>();
				scene.put("getWorldViewId", a -> b.id);
				final Scene of = stand(Scene.class, scene);
				view.put("getId", a -> b.id);
				view.put("getPlane", a -> floor);
				view.put("getScene", a -> of);
				view.put("getSizeX", a -> x);
				view.put("getSizeY", a -> y);
				view.put("getTileHeights", a -> heights);
				view.put("getTileSettings", a -> settings);
				boatViews.put(b.map, stand(WorldView.class, view));
			}
			subs[b.id] = boatContexts.get(b.map);
			b.scene = boatViews.get(b.map).getScene();
		}
		clientSays.put("getWorldView", a ->
		{
			final int id = (int) a[0];
			if (id == WorldView.TOPLEVEL)
			{
				return client.getTopLevelWorldView();
			}
			for (Boat b : s.boats)
			{
				if (b.id == id)
				{
					return boatViews.get(b.map);
				}
			}
			return null;
		});
	}

	/** Gives the GPU plugin the ground and scenery of this map. */
	void map(Path dir) throws Exception
	{
		final Object[][] zones = GpuInside.get(GpuInside.get(gpu, "root"), "zones");
		for (int x = 0; x < zones.length; x++)
		{
			for (int z = 0; z < zones[x].length; z++)
			{
				if (GpuInside.<Boolean>get(zones[x][z], "initialized"))
				{
					GpuInside.call(zones[x][z], "free");
				}
				zones[x][z] = make("net.runelite.client.plugins.gpu.Zone");
			}
		}
		zones(zones, dir.resolve("zones.bin"));
		final Path t = dir.resolveSibling("textures.bin");
		if (GpuInside.<Integer>get(gpu, "textureArrayId") == -1 && Files.exists(t))
		{
			textures(t);
		}
	}

	private static void zones(Object[][] zones, Path file) throws Exception
	{
		try (DataInputStream in = open(file))
		{
			for (int i = in.readInt(); i > 0; i--)
			{
				final int[] row = ints(in), data = ints(in);
				final Object zone = zones[row[0]][row[1]], vbo = make("net.runelite.client.plugins.gpu.VBO", data.length * 4);
				GpuInside.call(vbo, "init", GL_STATIC_DRAW);
				GpuInside.call(vbo, "map");
				GpuInside.<IntBuffer>get(vbo, "vb").put(data);
				GpuInside.call(zone, "init", vbo, null);
				GpuInside.set(zone, "levelOffsets", new int[]{row[2], row[3], row[4], row[5]});
				final int[][] ids = new int[4][], from = new int[4][], to = new int[4][];
				int at = 6;
				for (int l = 0; l < 4; l++)
				{
					final int n = row[at++];
					ids[l] = new int[n];
					from[l] = new int[n];
					to[l] = new int[n];
					for (int k = 0; k < n; k++)
					{
						ids[l][k] = row[at++];
						from[l][k] = row[at++];
						to[l][k] = row[at++];
					}
				}
				GpuInside.set(zone, "rids", ids);
				GpuInside.set(zone, "roofStart", from);
				GpuInside.set(zone, "roofEnd", to);
				GpuInside.call(zone, "unmap");
				GpuInside.set(zone, "initialized", true);
			}
		}
	}

	private void textures(Path file) throws IOException
	{
		try (DataInputStream in = open(file))
		{
			final int size = in.readInt(), layers = in.readInt();
			in.readInt();
			final byte[] bytes = new byte[size * size * layers * 4];
			in.readFully(bytes);
			final ByteBuffer b = org.lwjgl.BufferUtils.createByteBuffer(bytes.length);
			b.put(bytes).flip();
			final int id = glGenTextures();
			glActiveTexture(GL_TEXTURE1);
			glBindTexture(GL_TEXTURE_2D_ARRAY, id);
			glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, size, size, layers, 0, GL_RGBA, GL_UNSIGNED_BYTE, b);
			glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
			glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
			glGenerateMipmap(GL_TEXTURE_2D_ARRAY);
			glActiveTexture(GL_TEXTURE0);
			GpuInside.set(gpu, "textureArrayId", id);
			GpuInside.set(gpu, "lastAnisotropicFilteringLevel", -1);
		}
	}

	/** What the frame of this shot had that is not in camera.bin. */
	void settings(Shot s)
	{
		samples = s.samples;
		brightness = Float.parseFloat(s.meta.get("brightness"));
		fog = (int) Float.parseFloat(s.meta.get("fogDepth"));
		final String[] c = s.meta.get("fogColor").split(" ");
		sky = Math.round(Float.parseFloat(c[0]) * 255) << 16 | Math.round(Float.parseFloat(c[1]) * 255) << 8 | Math.round(Float.parseFloat(c[2]) * 255);
		clientSays.put("getGameCycle", a -> Integer.parseInt(s.meta.get("tick")));
		clientSays.put("getExpandedMapLoading", a -> Integer.parseInt(s.meta.get("expandedMapLoadingChunks")));
		config.put("brightTextures", a -> Float.parseFloat(s.meta.get("textureLightMode")) > 0);
		config.put("smoothBanding", a -> Float.parseFloat(s.meta.get("smoothBanding")) == 0);
	}

	// ---- a frame

	interface Step
	{
		void at(String stage) throws Exception;
	}

	/** As the game does it. zones null: all of them, whole. */
	void frame(Camera c, Shot s, Step step) throws Exception
	{
		camera = c;
		hook.check();
		final DrawCallbacks to = callbacks;
		to.preSceneDraw(scene, null, c.x, c.y, c.z, c.pitch, c.yaw, c.minLevel, c.level, c.maxLevel, Collections.emptySet());
		if (c.factor > 1)
		{
			// The GPU plugin adds one pixel on each side, however large they are
			glViewport(-c.factor, -c.factor, c.width + 2 * c.factor, c.height + 2 * c.factor);
		}
		if (s != null && !s.zones.isEmpty())
		{
			zones(s.zones, GpuInside.get(gpu, "root"), 5);
		}
		else
		{
			for (int x = 0; x < 23; x++)
			{
				for (int z = 0; z < 23; z++)
				{
					to.drawZoneOpaque(null, scene, x, z);
				}
			}
		}
		if (s != null)
		{
			if (!s.boats.isEmpty())
			{
				step.at("boats");
			}
			for (Boat b : s.boats)
			{
				if (b.scene == null)
				{
					continue;
				}
				final int[] n = b.numbers;
				final FloatProjection place = stand(FloatProjection.class, Map.of("getProjection", a -> b.place));
				to.preSceneDraw(b.scene, place, n[0], n[1], n[2], c.pitch, c.yaw, n[3], n[4], n[5], Collections.emptySet());
				zones(b.zones, GpuInside.<Object[]>get(gpu, "subs")[b.id], 0);
				step.at("boat");
				to.drawPass(place, b.scene, DrawCallbacks.PASS_OPAQUE);
				to.postSceneDraw(b.scene);
			}
			things(s);
		}
		step.at("a-scenery");
		to.drawPass(null, scene, DrawCallbacks.PASS_OPAQUE);
		step.at("b-characters");
		to.drawPass(null, scene, DrawCallbacks.PRE_PASS_ALPHA);
		to.drawPass(null, scene, DrawCallbacks.PASS_ALPHA);
		to.postSceneDraw(scene);
	}

	/** The parts of each zone that were drawn then: roofs may be off. */
	private void zones(List<int[]> drawn, Object context, int first) throws Exception
	{
		final Object[][] zones = GpuInside.get(context, "zones");
		final int base = GpuInside.<Integer>get(gpu.getClass(), "uniBase");
		for (int[] row : drawn)
		{
			final Object zone = zones[row[0]][row[1]];
			if (row.length == 2 || !GpuInside.<Boolean>get(zone, "initialized"))
			{
				continue;
			}
			final int[] from = new int[row.length / 2 - 1], count = new int[from.length];
			for (int i = 0; i < from.length; i++)
			{
				from[i] = row[2 + 2 * i];
				count[i] = row[3 + 2 * i];
			}
			glUniform3i(base, row[0] - first << 10, 0, row[1] - first << 10);
			glBindVertexArray(GpuInside.<Integer>get(zone, "glVao"));
			glMultiDrawArrays(GL_TRIANGLES, from, count);
		}
	}

	private void things(Shot s) throws Exception
	{
		final Object[] rts = GpuInside.get(gpu, "rts");
		for (Things t : s.things)
		{
			// Always the client thread's list: the others only grow a frame later
			final Object list = GpuInside.get(rts[0], "vaoO");
			int from = 0;
			for (int r = 0; r < t.ranges.length; r += 22)
			{
				final int to = (int) t.ranges[r];
				final Object vao = GpuInside.call(list, "get", (to - from) * 4);
				GpuInside.<IntBuffer>get(GpuInside.get(vao, "vbo"), "vb").put(t.data, from, to - from);
				for (int i = 0; i < 4; i++)
				{
					tint[i] = (int) t.ranges[r + 17 + i];
				}
				GpuInside.call(vao, "addRange", java.util.Arrays.copyOfRange(t.ranges, r + 1, r + 17), scene, (int) t.ranges[r + 21]);
				from = to;
			}
		}
		java.util.Arrays.fill(tint, 0);
	}

	/** The picture so far, antialiased. */
	BufferedImage picture()
	{
		final int width = camera.width, height = camera.height, target = GpuInside.<Integer>get(gpu, "fboScene");
		if (resolveFbo == 0)
		{
			resolveFbo = glGenFramebuffers();
			resolveBuffer = glGenRenderbuffers();
		}
		if (resolveWidth != width || resolveHeight != height)
		{
			resolveWidth = width;
			resolveHeight = height;
			glBindRenderbuffer(GL_RENDERBUFFER, resolveBuffer);
			glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8, width, height);
			glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFbo);
			glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, resolveBuffer);
		}
		glBindFramebuffer(GL_READ_FRAMEBUFFER, target);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFbo);
		glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
		glBindFramebuffer(GL_READ_FRAMEBUFFER, resolveFbo);
		final int[] pixels = new int[width * height];
		glReadPixels(0, 0, width, height, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
		glBindFramebuffer(GL_READ_FRAMEBUFFER, AWTContext.screen);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
		final BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < height; y++)
		{
			image.setRGB(0, height - 1 - y, width, 1, pixels, y * width, width);
		}
		return image;
	}

	private int resolveBuffer, resolveWidth, resolveHeight;

	/** Pixels that differ by more than tolerance, and the largest difference. */
	static int[] compare(BufferedImage a, BufferedImage b, int tolerance)
	{
		int more = 0, most = 0;
		if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight())
		{
			return new int[]{-1, -1};
		}
		for (int y = 0; y < a.getHeight(); y++)
		{
			for (int x = 0; x < a.getWidth(); x++)
			{
				final int p = a.getRGB(x, y), q = b.getRGB(x, y);
				final int d = Math.max(Math.abs((p >> 16 & 255) - (q >> 16 & 255)), Math.max(Math.abs((p >> 8 & 255) - (q >> 8 & 255)), Math.abs((p & 255) - (q & 255))));
				most = Math.max(most, d);
				if (d > tolerance)
				{
					more++;
				}
			}
		}
		return new int[]{more, most};
	}

	static ClientThread now()
	{
		final ClientThread t = Mockito.mock(ClientThread.class);
		Mockito.doAnswer(i ->
		{
			((Runnable) i.getArgument(0)).run();
			return null;
		}).when(t).invoke(Mockito.any(Runnable.class));
		Mockito.doAnswer(i ->
		{
			((Runnable) i.getArgument(0)).run();
			return null;
		}).when(t).invokeLater(Mockito.any(Runnable.class));
		return t;
	}
}
