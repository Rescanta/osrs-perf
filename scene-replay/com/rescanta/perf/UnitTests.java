package com.rescanta.perf;

import com.rescanta.fastmarkers.TilePainter;
import com.rescanta.gpumarkers.MapMarks;
import com.rescanta.gpumarkers.Mark;
import com.rescanta.gpumarkers.Minimap;
import com.rescanta.gpumarkers.Outlines;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import net.runelite.api.AABB;
import net.runelite.api.BufferProvider;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.GameState;
import net.runelite.api.IndexedObjectSet;
import net.runelite.api.Model;
import net.runelite.api.NPC;
import net.runelite.api.Perspective;
import net.runelite.api.Projection;
import net.runelite.api.Renderable;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.Overlay;

/**
 * Fast standalone unit tests (no recording, no OpenGL context required):
 *   MAIN=com.rescanta.perf.UnitTests run.sh
 */
public final class UnitTests
{
	private static int passed, failed;

	private UnitTests()
	{
	}

	public static void main(String[] args) throws Exception
	{
		run("FaceSorter bit-exact vs ModelUploader", UnitTests::testFaceSorterBitExact);
		run("MapEdges smoothing and pinning", UnitTests::testMapEdges);
		run("MapArt 4x scaling and icon ring", UnitTests::testMapArt);
		run("Minimap direct line, short slope, and boat-despawn cache", UnitTests::testMinimap);
		run("Takeover.Mute key-set updates", UnitTests::testTakeoverMute);
		run("TilePainter zero/solid widths and fill", UnitTests::testTilePainter);
		run("DetachedMap hides the game's logout button", UnitTests::testDetachedLogout);
		run("GpuMap leaves the login screen intact after logout", UnitTests::testGpuMapLogout);
		run("Outlines draws around hidden characters and survives a missing model", UnitTests::testHiddenOutlines);
		System.out.printf("UnitTests: %d passed, %d failed%n", passed, failed);
		System.exit(failed == 0 ? 0 : 1);
	}

	@FunctionalInterface
	private interface Check
	{
		void run() throws Exception;
	}

	private static void run(String name, Check check)
	{
		try
		{
			check.run();
			System.out.println("PASS: " + name);
			passed++;
		}
		catch (Throwable t)
		{
			System.out.println("FAIL: " + name + " -> " + t);
			t.printStackTrace(System.out);
			failed++;
		}
	}

	private static void expect(boolean cond, String msg)
	{
		if (!cond)
		{
			throw new AssertionError(msg);
		}
	}

	// ---- 1. FaceSorter vs ModelUploader bit-for-bit verification

	private static void testFaceSorterBitExact() throws Exception
	{
		final Class<?> uploaderClass = Class.forName("net.runelite.client.plugins.gpu.ModelUploader");
		final Class<?> rtClass = Class.forName("net.runelite.client.plugins.gpu.GpuPlugin$RenderThread");
		final Class<?> sorterClass = Class.forName("com.rescanta.gpumarkers.FaceSorter");

		final Object uploader = Bench.make(uploaderClass.getName());
		final Object rt = Bench.make(rtClass.getName());
		final Constructor<?> sorterCtor = sorterClass.getDeclaredConstructor();
		sorterCtor.setAccessible(true);
		final Object sorter = sorterCtor.newInstance();

		final Method uploadTemp = uploaderClass.getDeclaredMethod("uploadTempModel",
			Model.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class, IntBuffer.class);
		uploadTemp.setAccessible(true);
		final Method uploadSorted = uploaderClass.getDeclaredMethod("uploadSortedModel",
			rtClass, Projection.class, Model.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class,
			IntBuffer.class, IntBuffer.class, boolean.class);
		uploadSorted.setAccessible(true);

		final Method sorterPlain = sorterClass.getDeclaredMethod("plain",
			Model.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class, IntBuffer.class);
		sorterPlain.setAccessible(true);
		final Method sorterSorted = sorterClass.getDeclaredMethod("sorted",
			Projection.class, Model.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class,
			IntBuffer.class, IntBuffer.class, boolean.class);
		sorterSorted.setAccessible(true);

		final IntBuffer refOpaque = ByteBuffer.allocateDirect(1 << 20).order(ByteOrder.nativeOrder()).asIntBuffer();
		final IntBuffer refAlpha = ByteBuffer.allocateDirect(1 << 20).order(ByteOrder.nativeOrder()).asIntBuffer();
		final IntBuffer ourOpaque = ByteBuffer.allocateDirect(1 << 20).order(ByteOrder.nativeOrder()).asIntBuffer();
		final IntBuffer ourAlpha = ByteBuffer.allocateDirect(1 << 20).order(ByteOrder.nativeOrder()).asIntBuffer();

		final Projection proj1 = new Projection()
		{
			@Override
			public float[] project(float x, float y, float z)
			{
				return project(x, y, z, new float[3]);
			}

			@Override
			public float[] project(float x, float y, float z, float[] out)
			{
				out[0] = (x - 200f) * 0.8f + (z - 100f) * 0.2f;
				out[1] = (y + 300f) * 0.8f;
				out[2] = (z - 100f) * 0.9f + 200f;
				return out;
			}
		};
		final Projection proj2 = new Projection()
		{
			@Override
			public float[] project(float x, float y, float z)
			{
				return project(x, y, z, new float[3]);
			}

			@Override
			public float[] project(float x, float y, float z, float[] out)
			{
				final float dx = x - 500f, dy = y + 100f, dz = z - 600f;
				out[0] = dx * 0.6f - dz * 0.8f;
				out[1] = dy * 0.7f + dz * 0.3f;
				out[2] = dx * 0.5f + dz * 0.5f + 500f;
				return out;
			}
		};

		final Random r = new Random(42);
		for (int c = 0; c < 12; c++)
		{
			final boolean withTrans = (c & 1) != 0;
			final boolean withTex = (c & 2) != 0;
			final boolean withOverride = (c & 4) != 0;
			final boolean withPriorities = c >= 4;
			final boolean byPriority = c >= 8;
			final int modelTrans = (c % 3 == 0) ? 40 : 0;
			final int orient = (c * 257) & 2047;
			final Model m = syntheticModel(r, 80, 120, withTrans, withTex, withOverride, withPriorities, modelTrans, c == 11);

			// Plain path (Characters only routes non-transparent models without priority sorting here)
			if (!withTrans && modelTrans == 0)
			{
				refOpaque.clear();
				ourOpaque.clear();
				uploadTemp.invoke(uploader, m, orient, 500, -100, 600, 200, -300, 100, refOpaque);
				sorterPlain.invoke(sorter, m, orient, 500, -100, 600, 200, -300, 100, ourOpaque);
				assertSameInts("plain case " + c, refOpaque, ourOpaque);
			}

			// Sorted path across both projections
			int pi = 0;
			for (Projection p : new Projection[]{proj1, proj2})
			{
				refOpaque.clear();
				refAlpha.clear();
				ourOpaque.clear();
				ourAlpha.clear();
				uploadSorted.invoke(uploader, rt, p, m, orient, 500, -100, 600, 200, -300, 100, refOpaque, refAlpha, byPriority);
				sorterSorted.invoke(sorter, p, m, orient, 500, -100, 600, 200, -300, 100, ourOpaque, ourAlpha, byPriority);
				assertSameInts("sorted opaque case " + c + " proj=" + pi, refOpaque, ourOpaque);
				assertSameInts("sorted alpha case " + c + " proj=" + pi, refAlpha, ourAlpha);
				pi++;
			}
		}
	}

	private static void assertSameInts(String label, IntBuffer ref, IntBuffer ours)
	{
		expect(ref.position() == ours.position(), label + ": length " + ours.position() + " != " + ref.position());
		for (int i = 0; i < ref.position(); i++)
		{
			final int a = ref.get(i), b = ours.get(i);
			if (a != b)
			{
				throw new AssertionError(label + " mismatch at int " + i + ": got 0x" + Integer.toHexString(b) + " want 0x" + Integer.toHexString(a));
			}
		}
	}

	private static Model syntheticModel(Random r, int verts, int faces, boolean withTrans, boolean withTex,
		boolean withOverride, boolean withPriorities, int modelTrans, boolean includeBehindCamera)
	{
		final float[] vx = new float[verts], vy = new float[verts], vz = new float[verts];
		for (int i = 0; i < verts; i++)
		{
			vx[i] = (r.nextFloat() - 0.5f) * 300f;
			vy[i] = (r.nextFloat() - 0.5f) * 300f;
			vz[i] = includeBehindCamera && i < 10 ? -900f : (r.nextFloat() - 0.5f) * 300f;
		}
		final int[] f1 = new int[faces], f2 = new int[faces], f3 = new int[faces];
		final int[] c1 = new int[faces], c2 = new int[faces], c3 = new int[faces];
		final byte[] trans = withTrans ? new byte[faces] : null;
		final byte[] prio = withPriorities ? new byte[faces] : null;
		final short[] tex = withTex ? new short[faces] : null;
		final byte[] texFaces = withTex ? new byte[faces] : null;
		final int[] tex1 = withTex ? new int[8] : null;
		final int[] tex2 = withTex ? new int[8] : null;
		final int[] tex3 = withTex ? new int[8] : null;
		if (withTex)
		{
			for (int t = 0; t < 8; t++)
			{
				tex1[t] = t * 3;
				tex2[t] = t * 3 + 1;
				tex3[t] = t * 3 + 2;
			}
		}
		for (int i = 0; i < faces; i++)
		{
			f1[i] = r.nextInt(verts);
			f2[i] = r.nextInt(verts);
			f3[i] = r.nextInt(verts);
			c1[i] = r.nextInt(65536);
			c2[i] = r.nextInt(65536);
			c3[i] = i % 19 == 0 ? -2 : i % 11 == 0 ? -1 : r.nextInt(65536);
			if (withTrans)
			{
				trans[i] = (byte) (i % 7 == 0 ? 255 : i % 5 == 0 ? 120 : 0);
			}
			if (withPriorities)
			{
				// Explicitly cover priorities 0..11 including 10 and 11 together
				prio[i] = (byte) (i % 12);
			}
			if (withTex)
			{
				final boolean textured = i % 3 == 0;
				tex[i] = (short) (textured ? 1 + (i % 20) : -1);
				texFaces[i] = (byte) (textured && i % 2 == 0 ? (i % 8) : -1);
			}
		}
		final Map<String, Function<Object[], Object>> says = new HashMap<>();
		says.put("getVerticesCount", a -> verts);
		says.put("getFaceCount", a -> faces);
		says.put("getVerticesX", a -> vx);
		says.put("getVerticesY", a -> vy);
		says.put("getVerticesZ", a -> vz);
		says.put("getFaceIndices1", a -> f1);
		says.put("getFaceIndices2", a -> f2);
		says.put("getFaceIndices3", a -> f3);
		says.put("getFaceColors1", a -> c1);
		says.put("getFaceColors2", a -> c2);
		says.put("getFaceColors3", a -> c3);
		says.put("getFaceTransparencies", a -> trans);
		says.put("getFaceRenderPriorities", a -> prio);
		says.put("getFaceTextures", a -> tex);
		says.put("getTextureFaces", a -> texFaces);
		says.put("getTexIndices1", a -> tex1);
		says.put("getTexIndices2", a -> tex2);
		says.put("getTexIndices3", a -> tex3);
		says.put("getTransparency", a -> (byte) modelTrans);
		says.put("getRadius", a -> 400);
		says.put("getDiameter", a -> 800);
		says.put("getPriority", a -> (byte) 0);
		says.put("getOverrideAmount", a -> withOverride ? (byte) 80 : (byte) 0);
		says.put("getOverrideHue", a -> (byte) 15);
		says.put("getOverrideSaturation", a -> (byte) 4);
		says.put("getOverrideLuminance", a -> (byte) 50);
		return Bench.stand(Model.class, says);
	}

	// ---- 2. MapEdges smoothing & pinning

	private static void testMapEdges() throws Exception
	{
		final Class<?> cls = Class.forName("com.rescanta.gpumarkers.MapEdges");
		final Constructor<?> ctor = cls.getDeclaredConstructor(int.class, int.class);
		ctor.setAccessible(true);
		final Method wall = cls.getDeclaredMethod("wall", int.class, int.class, int.class, int.class);
		wall.setAccessible(true);
		final Method nothing = cls.getDeclaredMethod("nothing", int.class, int.class, int.class);
		nothing.setAccessible(true);
		final Method smooth = cls.getDeclaredMethod("smooth", int[].class, int.class);
		smooth.setAccessible(true);

		// Build a 3-tile L-staircase path (3 squares = 6 triangles)
		final int color = 0xFF808080;
		final int[] flat = new int[6 * 9];
		int p = 0;
		for (int[] sq : new int[][]{{2, 2}, {3, 2}, {3, 3}})
		{
			p = addTri(flat, p, sq[0], sq[1], sq[0] + 1, sq[1], sq[0] + 1, sq[1] + 1, color);
			p = addTri(flat, p, sq[0], sq[1], sq[0] + 1, sq[1] + 1, sq[0], sq[1] + 1, color);
		}

		final Object edges = ctor.newInstance(16, 0);
		final int[] out = (int[]) smooth.invoke(edges, flat, p);
		// Verify smoothing moved at least one stair corner without flipping any triangle orientation
		boolean moved = false;
		for (int i = 0; i < p; i += 9)
		{
			final float x0 = Float.intBitsToFloat(out[i]), y0 = Float.intBitsToFloat(out[i + 1]);
			final float x1 = Float.intBitsToFloat(out[i + 3]), y1 = Float.intBitsToFloat(out[i + 4]);
			final float x2 = Float.intBitsToFloat(out[i + 6]), y2 = Float.intBitsToFloat(out[i + 7]);
			final float area = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
			expect(area > 0.005f, "triangle flipped or collapsed: area=" + area);
			for (int k = 0; k < 9; k += 3)
			{
				if (out[i + k] != flat[i + k] || out[i + k + 1] != flat[i + k + 1])
				{
					moved = true;
				}
			}
		}
		expect(moved, "expected MapEdges.smooth to move staircase corners");

		// Wall pinning keeps corner (3, 3) fixed
		final Object pinned = ctor.newInstance(16, 0);
		wall.invoke(pinned, 3, 2, 3, 3);
		nothing.invoke(pinned, 2, 2, 1);
		final int[] pinnedOut = (int[]) smooth.invoke(pinned, flat, p);
		for (int i = 0; i < p; i += 3)
		{
			final float ox = Float.intBitsToFloat(flat[i]), oy = Float.intBitsToFloat(flat[i + 1]);
			if (ox == 3f && oy == 3f)
			{
				expect(Float.intBitsToFloat(pinnedOut[i]) == 3f && Float.intBitsToFloat(pinnedOut[i + 1]) == 3f,
					"wall-pinned corner (3,3) should not move");
			}
		}

		// Out-of-bounds vertex bails safely without throwing
		final int[] oob = Arrays.copyOf(flat, p);
		oob[0] = Float.floatToRawIntBits(-5f);
		final int[] oobOut = (int[]) smooth.invoke(ctor.newInstance(16, 0), oob, p);
		expect(Arrays.equals(oob, oobOut), "out-of-bounds flat should return untouched copy");
	}

	private static int addTri(int[] to, int p, float x0, float y0, float x1, float y1, float x2, float y2, int argb)
	{
		to[p++] = Float.floatToRawIntBits(x0); to[p++] = Float.floatToRawIntBits(y0); to[p++] = argb;
		to[p++] = Float.floatToRawIntBits(x1); to[p++] = Float.floatToRawIntBits(y1); to[p++] = argb;
		to[p++] = Float.floatToRawIntBits(x2); to[p++] = Float.floatToRawIntBits(y2); to[p++] = argb;
		return p;
	}

	// ---- 3. MapArt 4x scaling & premultiplied invariant

	private static void testMapArt() throws Exception
	{
		final Class<?> cls = Class.forName("com.rescanta.gpumarkers.MapArt");
		final Method larger = cls.getDeclaredMethod("larger", int[].class, int.class, int.class);
		larger.setAccessible(true);

		// General sprite (8x8 diagonal stripe on transparent background)
		final int[] sprite = new int[64];
		for (int i = 0; i < 8; i++)
		{
			sprite[i * 8 + i] = 0xFFFF8800;
		}
		final int[] scaled = (int[]) larger.invoke(null, sprite, 8, 8);
		expect(scaled.length == 32 * 32, "expected 32x32 output");
		checkPremultiplied("sprite", scaled);

		// Standard 15x15 minimap icon with dark ring
		final int[] icon = new int[15 * 15];
		for (int y = 0; y < 15; y++)
		{
			for (int x = 0; x < 15; x++)
			{
				final int dx = x - 7, dy = y - 7, d2 = dx * dx + dy * dy;
				icon[y * 15 + x] = d2 <= 41 ? 0xFF33AA55 : d2 <= 53 ? 0xFF080808 : 0;
			}
		}
		final int[] scaledIcon = (int[]) larger.invoke(null, icon, 15, 15);
		expect(scaledIcon.length == 60 * 60, "expected 60x60 icon output");
		checkPremultiplied("icon", scaledIcon);
		expect((scaledIcon[0] >>> 24) == 0, "icon corner should remain transparent");
		expect((scaledIcon[30 * 60 + 30] >>> 24) == 255, "icon center should be opaque");
	}

	private static void checkPremultiplied(String label, int[] pixels)
	{
		for (int p : pixels)
		{
			final int a = p >>> 24, r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
			expect(r <= a && g <= a && b <= a, label + " violated premultiplied invariant: 0x" + Integer.toHexString(p));
		}
	}

	// ---- 4. Minimap direct line(), short rotated slope, null safety, and boat-despawn cache

	private static void testMinimap()
	{
		final int size = 152;
		final BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB_PRE);
		final Graphics2D g = img.createGraphics();
		final int[] px = new int[size * size];

		// Direct Minimap.line() must actually paint pixels
		final Minimap m = new Minimap();
		m.shape(size, size, null);
		m.begin(px, size, size, 0, 0, 52 * 128 + 64, 52 * 128 + 64, 4.0, 0, g);
		m.on(null);
		m.line(50, 52, 54, 52, 0xFFFF0000);
		int lit = 0;
		for (int p : px)
		{
			if (p != 0)
			{
				lit++;
			}
		}
		expect(lit > 0, "Minimap.line() drew 0 pixels");

		// Null LocalPoint safety
		m.dot(null, 0x00FF00);
		m.text(null, "test", 0x00FF00);

		// Short (< SHORT) rotated segment must hit its snapped endpoint
		Arrays.fill(px, 0);
		m.begin(px, size, size, 0, 0, 52 * 128 + 64, 52 * 128 + 64, 2.0, 2048, g);
		m.on(null);
		m.line(52, 52, 53, 52, 0xFF00FF00);
		lit = 0;
		for (int p : px)
		{
			if (p != 0)
			{
				lit++;
			}
		}
		expect(lit > 0, "short rotated Minimap.line() drew 0 pixels");

		// Boat-despawn cache invalidation even when facing East (xx == 0)
		final boolean[] boatAlive = {true};
		final Map<String, Function<Object[], Object>> boatEntitySays = new HashMap<>();
		boatEntitySays.put("isHiddenForOverlap", a -> false);
		boatEntitySays.put("transformToMainWorld", a ->
		{
			final LocalPoint lp = (LocalPoint) a[0];
			return new LocalPoint(52 * 128 + lp.getX(), 52 * 128 + lp.getY(), WorldView.TOPLEVEL);
		});
		final WorldEntity boatEntity = Bench.stand(WorldEntity.class, boatEntitySays);
		final IndexedObjectSet<?> entities = Bench.stand(IndexedObjectSet.class, Map.of("byIndex", a -> boatAlive[0] ? boatEntity : null));
		final WorldView top = Bench.stand(WorldView.class, Map.of("getId", a -> WorldView.TOPLEVEL, "isTopLevel", a -> true, "worldEntities", a -> entities));
		final WorldView boatView = Bench.stand(WorldView.class, Map.of("getId", a -> 1, "isTopLevel", a -> false));
		final Client client = Bench.stand(Client.class, Map.of("getTopLevelWorldView", a -> top));
		GpuInside.set(m, "client", client);

		final MapMarks still = new MapMarks();
		still.on(boatView);
		still.tile(0, 0, Mark.ALL, 0xFFFFFF00);
		still.done();

		// Frame 1 (yaw=4096 => cos=0, xx=0): boat alive, pixels drawn and cached
		Arrays.fill(px, 0);
		m.begin(px, size, size, 0, 0, 52 * 128 + 64, 52 * 128 + 64, 4.0, 4096, g);
		m.draw(still);
		int aliveLit = 0;
		for (int p : px)
		{
			if (p != 0)
			{
				aliveLit++;
			}
		}
		expect(aliveLit > 0, "alive boat drew 0 pixels");

		// Frame 2 (same yaw=4096): boat despawns, stale cache MUST invalidate
		boatAlive[0] = false;
		Arrays.fill(px, 0);
		m.begin(px, size, size, 0, 0, 52 * 128 + 64, 52 * 128 + 64, 4.0, 4096, g);
		m.draw(still);
		int deadLit = 0;
		for (int p : px)
		{
			if (p != 0)
			{
				deadLit++;
			}
		}
		expect(deadLit == 0, "despawned boat still rendered " + deadLit + " stale cached pixels");
		g.dispose();
	}

	// ---- 5. Takeover.Mute key-set matching

	public interface DummyConfig
	{
		boolean a();
		boolean b();
	}

	private static final class DummyOverlay extends Overlay
	{
		private DummyConfig config;

		DummyOverlay(DummyConfig config)
		{
			this.config = config;
		}

		@Override
		public Dimension render(Graphics2D graphics)
		{
			return null;
		}
	}

	private static void testTakeoverMute() throws Exception
	{
		final Class<?> muteClass = Class.forName("com.rescanta.gpumarkers.Takeover$Mute");
		final Constructor<?> ctor = muteClass.getDeclaredConstructor(Overlay.class, Set.class);
		ctor.setAccessible(true);
		final Method matches = muteClass.getDeclaredMethod("matches", Overlay.class, Set.class);
		matches.setAccessible(true);
		final Method undo = muteClass.getDeclaredMethod("undo");
		undo.setAccessible(true);

		final DummyConfig real = new DummyConfig()
		{
			@Override public boolean a() { return true; }
			@Override public boolean b() { return true; }
		};
		final DummyOverlay overlay = new DummyOverlay(real);
		final Object m1 = ctor.newInstance(overlay, Set.of("a", "b"));
		expect(!overlay.config.a() && !overlay.config.b(), "both a and b should be muted");
		expect((boolean) matches.invoke(m1, overlay, Set.of("a", "b")), "should match identical set");
		expect(!(boolean) matches.invoke(m1, overlay, Set.of("a")), "must not match narrower key set");

		undo.invoke(m1);
		final Object m2 = ctor.newInstance(overlay, Set.of("a"));
		expect(!overlay.config.a() && overlay.config.b(), "only a should be muted after switch");
		undo.invoke(m2);
		expect(overlay.config.a() && overlay.config.b(), "both restored after undo");
	}

	// ---- 6. TilePainter

	private static void testTilePainter()
	{
		final int w = 32, h = 32;
		final int[] px = new int[w * h];
		final TilePainter tp = new TilePainter();
		tp.begin(px, w, h, 0, 0, w, h, true);
		final int[] xs = {8, 24, 24, 8}, ys = {8, 8, 24, 24};
		expect(!tp.outline(xs, ys, 4, 0, 0xFFFF0000), "width 0 should not be drawn by TilePainter");
		expect(tp.outline(xs, ys, 4, 2, 0xFFFF0000), "width 2 outline should succeed");
		int lit = 0;
		for (int p : px)
		{
			if (p != 0)
			{
				lit++;
			}
		}
		expect(lit > 40, "expected solid outline pixels, got " + lit);
		Arrays.fill(px, 0xFF000000);
		tp.fill(xs, ys, 4, 0x8000FF00);
		expect((px[16 * w + 16] >> 8 & 255) > 100, "interior pixel should receive green fill");
	}

	// ---- 7. DetachedMap

	/** A widget of which only being hidden counts. */
	private static Widget hideable(boolean hidden)
	{
		final boolean[] is = {hidden};
		return (Widget) Proxy.newProxyInstance(UnitTests.class.getClassLoader(), new Class<?>[]{Widget.class}, (self, method, args) ->
		{
			switch (method.getName())
			{
				case "isHidden":
				case "isSelfHidden":
					return is[0];
				case "setHidden":
					is[0] = (boolean) args[0];
					return self;
				case "equals":
					return self == args[0];
				case "hashCode":
					return System.identityHashCode(self);
				default:
					throw new UnsupportedOperationException(method.getName());
			}
		});
	}

	/** With our own button on the detached minimap there is no second one, whoever hid the game's map, and nothing stays hidden after us. */
	private static void testDetachedLogout() throws Exception
	{
		final Class<?> type = Class.forName("com.rescanta.gpumarkers.DetachedMap");
		final Constructor<?> ctor = type.getDeclaredConstructors()[0];
		ctor.setAccessible(true);
		final Method hide = type.getDeclaredMethod("maybeHideVanilla", boolean.class), restore = type.getDeclaredMethod("restoreVanilla");
		hide.setAccessible(true);
		restore.setAccessible(true);
		final Predicate<Widget> spared = w -> false;
		for (int i = 0; i < 8; i++)
		{
			final boolean modern = (i & 1) == 0, mapGone = (i & 2) != 0, buttonGone = (i & 4) != 0;
			final String name = (modern ? "modern" : "classic") + (mapGone ? ", map hidden by another plugin" : "") + (buttonGone ? ", button too" : "") + ": ";
			final Widget map = hideable(mapGone), container = hideable(false), stone = hideable(buttonGone), icon = hideable(buttonGone);
			final Map<Integer, Widget> widgets = new HashMap<>();
			widgets.put(modern ? InterfaceID.ToplevelPreEoc.MINIMAP : InterfaceID.ToplevelOsrsStretch.MINIMAP, map);
			widgets.put(modern ? InterfaceID.ToplevelPreEoc.MAP_MINIMAP : InterfaceID.ToplevelOsrsStretch.MAP_MINIMAP, container);
			widgets.put(InterfaceID.ToplevelPreEoc.STONE10, stone);
			widgets.put(InterfaceID.ToplevelPreEoc.ICON10, icon);
			final Client client = (Client) Proxy.newProxyInstance(UnitTests.class.getClassLoader(), new Class<?>[]{Client.class}, (self, method, args) ->
			{
				switch (method.getName())
				{
					case "getWidget":
						return widgets.get((Integer) args[0]);
					case "getVarbitValue":
						return (int) args[0] == VarbitID.RESIZABLE_STONE_ARRANGEMENT && modern ? 1 : 0;
					default:
						throw new UnsupportedOperationException(method.getName());
				}
			});
			final Object detached = ctor.newInstance(client, null, null, null, spared);
			hide.invoke(detached, true);
			hide.invoke(detached, true);
			expect(container.isHidden() == !mapGone, name + "the game's map");
			expect(icon.isHidden() == (modern || buttonGone) && stone.isHidden() == (modern || buttonGone), name + "the game's button beside ours");
			hide.invoke(detached, false);
			expect(icon.isHidden() == buttonGone && stone.isHidden() == buttonGone, name + "the button after ours is switched off");
			hide.invoke(detached, true);
			restore.invoke(detached);
			expect(!container.isHidden() && icon.isHidden() == buttonGone && stone.isHidden() == buttonGone, name + "all back when we stop");
		}
	}

	// ---- 8. GpuMap logout / Compact Orbs interfaceDone() regression

	private static void testGpuMapLogout() throws Exception
	{
		final int w = 16, h = 16;
		final int[] pixels = new int[w * h];
		final BufferProvider buffer = Bench.stand(BufferProvider.class, Map.of(
			"getPixels", a -> pixels,
			"getWidth", a -> w,
			"getHeight", a -> h));
		final GameState[] state = {GameState.LOGGED_IN};
		final Client client = Bench.stand(Client.class, Map.of(
			"getBufferProvider", a -> buffer,
			"getGameState", a -> state[0]));

		final Class<?> type = Class.forName("com.rescanta.gpumarkers.GpuMap");
		final Constructor<?> ctor = type.getDeclaredConstructors()[0];
		ctor.setAccessible(true);
		final Object gpuMap = ctor.newInstance(client, null, null, null, null, null);
		final Method interfaceDone = type.getMethod("interfaceDone");
		interfaceDone.setAccessible(true);
		final Method fading = type.getMethod("fading", int.class);
		fading.setAccessible(true);
		final Method loggedOut = type.getDeclaredMethod("loggedOut");
		loggedOut.setAccessible(true);

		// Simulate an active Compact Orbs probe frame where paintedApart() ran and finishApart() is due
		final int[] rows = new int[h * 2];
		for (int y = 0; y < h; y++)
		{
			rows[y * 2] = 2;
			rows[y * 2 + 1] = w - 2;
		}
		GpuInside.set(gpuMap, "left", 0);
		GpuInside.set(gpuMap, "top", 0);
		GpuInside.set(gpuMap, "wide", w);
		GpuInside.set(gpuMap, "high", h);
		GpuInside.set(gpuMap, "rows", rows);
		GpuInside.set(gpuMap, "over", new boolean[w * h]);
		GpuInside.set(gpuMap, "apart", true);
		GpuInside.set(gpuMap, "seen", true);
		GpuInside.set(gpuMap, "finishing", true);
		GpuInside.set(gpuMap, "placed", true);
		GpuInside.set(gpuMap, "open", true);
		GpuInside.set(gpuMap, "judged", true);

		// On the logged-in frame itself, interfaceDone() clears the minimap hole once
		Arrays.fill(pixels, 0xFF336699);
		interfaceDone.invoke(gpuMap);
		expect(pixels[8 * w + 8] == 0, "logged-in Compact Orbs frame should still clear the minimap circle");

		// On a subsequent login-screen frame without paintedApart(), interfaceDone() must not touch BufferProvider
		state[0] = GameState.LOGIN_SCREEN;
		Arrays.fill(pixels, 0xFF123456);
		interfaceDone.invoke(gpuMap);
		for (int i = 0; i < pixels.length; i++)
		{
			expect(pixels[i] == 0xFF123456, "login screen pixel " + i + " was cleared: 0x" + Integer.toHexString(pixels[i]));
		}

		// fading() while logged out must leave the overlay colour untouched even if renderer/open were still set
		GpuInside.set(gpuMap, "renderer", new org.objenesis.ObjenesisStd().newInstance(Class.forName("com.rescanta.gpumarkers.MapRenderer")));
		expect((int) fading.invoke(gpuMap, 0x80112233) == 0x80112233, "fading() on login screen should return colour untouched");

		// loggedOut() clears frame state and restores any spared widget
		final Widget spared = hideable(true);
		GpuInside.set(gpuMap, "hidden", spared);
		GpuInside.set(gpuMap, "apart", true);
		GpuInside.set(gpuMap, "finishing", true);
		GpuInside.set(gpuMap, "open", true);
		loggedOut.invoke(gpuMap);
		expect(!spared.isHidden(), "loggedOut() should unhide any spared widget");
		Arrays.fill(pixels, 0xFF654321);
		interfaceDone.invoke(gpuMap);
		for (int i = 0; i < pixels.length; i++)
		{
			expect(pixels[i] == 0xFF654321, "pixel " + i + " changed after loggedOut(): 0x" + Integer.toHexString(pixels[i]));
		}

		// DetachedMap.loggedOut() drops active state and old widget references without reading varbits
		final Class<?> detachedType = Class.forName("com.rescanta.gpumarkers.DetachedMap");
		final Constructor<?> detachedCtor = detachedType.getDeclaredConstructors()[0];
		detachedCtor.setAccessible(true);
		final Object detached = detachedCtor.newInstance(client, null, null, null, (Predicate<Widget>) widget -> false);
		final Method detachedLoggedOut = detachedType.getDeclaredMethod("loggedOut");
		detachedLoggedOut.setAccessible(true);
		final Method isActive = detachedType.getDeclaredMethod("isActive");
		isActive.setAccessible(true);
		final Method destroy = detachedType.getDeclaredMethod("destroy");
		destroy.setAccessible(true);
		GpuInside.set(detached, "enabled", true);
		GpuInside.set(detached, "active", true);
		GpuInside.set(detached, "minimap", hideable(false));
		GpuInside.set(detached, "hidVanilla", hideable(true));
		expect((boolean) isActive.invoke(detached), "DetachedMap should report active before logout");
		detachedLoggedOut.invoke(detached);
		expect(!(boolean) isActive.invoke(detached), "DetachedMap should be inactive after loggedOut()");
		destroy.invoke(detached);
	}

	/** What Outlines holds for the graphics card: how many characters, and their corners. */
	private static int[] outlined(Object outlines) throws Exception
	{
		final IntBuffer corners = (IntBuffer) GpuInside.get(outlines, "directCorners");
		final int used = (int) GpuInside.get(outlines, "cornersUsed");
		final int[] all = new int[used + 1];
		all[0] = (int) GpuInside.get(outlines, "count");
		for (int i = 0; i < used; i++)
		{
			all[i + 1] = corners.get(i);
		}
		return all;
	}

	/** A thrall that Entity Hider hides keeps its outline, as with ModelOutlineRenderer; one that is drawn gets no second one. */
	private static void testHiddenOutlines() throws Exception
	{
		final int floor = -300, turned = 512;
		final WorldView view = Bench.stand(WorldView.class, Map.of("getTileHeight", a -> floor, "getTileSettings", a -> new byte[4][104][104],
			"getSizeX", a -> 104, "getSizeY", a -> 104));
		final Client client = Bench.stand(Client.class, Map.of("getWorldView", a -> view, "getTopLevelWorldView", a -> view));
		final AABB around = Bench.stand(AABB.class, Map.of("getCenterY", a -> -50, "getExtremeX", a -> 30, "getExtremeY", a -> 50, "getExtremeZ", a -> 30));
		final Map<String, Function<Object[], Object>> shape = new HashMap<>();
		shape.put("getVerticesCount", a -> 4);
		shape.put("getFaceCount", a -> 2);
		shape.put("getVerticesX", a -> new float[]{-30, 30, 30, -30});
		shape.put("getVerticesY", a -> new float[]{0, 0, -100, -100});
		shape.put("getVerticesZ", a -> new float[]{-30, 30, 30, -30});
		shape.put("getFaceIndices1", a -> new int[]{0, 0});
		shape.put("getFaceIndices2", a -> new int[]{1, 2});
		shape.put("getFaceIndices3", a -> new int[]{2, 3});
		shape.put("getFaceColors3", a -> new int[2]);
		shape.put("getAABB", a -> around);
		final Model model = Bench.stand(Model.class, shape);
		final int[] worked = {0};
		final Function<LocalPoint, NPC> npc = at -> Bench.stand(NPC.class, Map.of("getLocalLocation", a -> at, "getFootprintSize", a -> 1,
			"getCurrentOrientation", a -> turned, "getModel", a ->
			{
				worked[0]++;
				return model;
			}));
		final LocalPoint at = new LocalPoint(6464, 6464, WorldView.TOPLEVEL);
		final NPC thrall = npc.apply(at), behind = npc.apply(new LocalPoint(6464, 2000, WorldView.TOPLEVEL));

		// The camera looks along z, 1000 in front of the thrall
		final float[] matrix = {1, 0, 0, 0, 0, -1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0};
		final Object o = Bench.make(Outlines.class.getName());
		final Method start = Outlines.class.getDeclaredMethod("start", WorldView.class, Class.forName("com.rescanta.gpumarkers.Icons"), float[].class,
			float.class, float.class, float.class, int.class, int.class, int.class, int.class);
		final Method drawn = Outlines.class.getDeclaredMethod("character", Renderable.class, Model.class, int.class, int.class, int.class, int.class);
		final Method missed = Outlines.class.getDeclaredMethod("missed", Client.class);
		start.setAccessible(true);
		drawn.setAccessible(true);
		missed.setAccessible(true);
		final Outlines outlines = (Outlines) o;
		final Object[] frame = {view, null, matrix, 6464f, (float) floor, 5464f, 800, 600, 0, 0};

		start.invoke(o, frame);
		outlines.character(thrall).outline(0xFFFF0000, 2, 0);
		drawn.invoke(o, thrall, model, turned, at.getX(), floor, at.getY());
		missed.invoke(o, client);
		final int[] shown = outlined(o);
		expect(shown[0] == 1 && shown.length == 17, "a drawn one has one outline: " + Arrays.toString(shown));
		expect(worked[0] == 0, "a drawn one's model is not asked for again");

		start.invoke(o, frame);
		outlines.character(thrall).outline(0xFFFF0000, 2, 0);
		missed.invoke(o, client);
		expect(Arrays.equals(shown, outlined(o)), "a hidden one has the same outline: " + Arrays.toString(outlined(o)));

		worked[0] = 0;
		start.invoke(o, frame);
		outlines.character(behind).outline(0xFFFF0000, 2, 0);
		missed.invoke(o, client);
		expect(outlined(o)[0] == 0 && worked[0] == 0, "nothing is done for one behind the camera");

		// The game threw for the obelisk's flame in Tombs of Amascut
		final Renderable broken = Bench.stand(Renderable.class, Map.of("getModel", a ->
		{
			throw new NullPointerException();
		}));
		start.invoke(o, frame);
		outlines.object(Bench.stand(GameObject.class, Map.of("getRenderable", a -> broken, "getX", a -> at.getX(), "getY", a -> at.getY(), "getZ", a -> floor)),
			new Outlines.Look().outline(0xFFFF0000, 2, 0));
		expect(outlined(o)[0] == 0, "an object without a model is left out");
	}
}
