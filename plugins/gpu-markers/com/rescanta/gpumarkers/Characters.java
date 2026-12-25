package com.rescanta.gpumarkers;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.IntBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Constants;
import net.runelite.api.GameObject;
import net.runelite.api.Model;
import net.runelite.api.Projection;
import net.runelite.api.Renderable;
import net.runelite.api.Scene;
import net.runelite.api.TileObject;
import net.runelite.api.WorldView;
import net.runelite.api.hooks.DrawCallbacks;
import net.runelite.client.callback.RenderCallbackManager;

/**
 * Hands players, NPCs and animated objects to the GPU plugin's buffers as its own drawTemp and drawDynamic do, only that
 * FaceSorter prepares the triangles. What is drawn and how stays with the GPU plugin.
 */
@Slf4j
final class Characters
{
	/** After so many models that went wrong the GPU plugin does them all again. */
	private static final int ENOUGH = 20;
	private static final int OFFSET = (Constants.EXTENDED_SCENE_SIZE - Constants.SCENE_SIZE) / 2 >> 3;

	/** The GPU plugin's insides. Constant, so that a call costs as much as from within. */
	private static final class Gpu
	{
		static final MethodHandle CONTEXT, ROOT, CALLBACKS, THREADS, OPAQUE, CLEAR, ROOM, BUFFER, INTS, NAME, RANGE,
			PROJECTION, CAMERA_X, CAMERA_Y, CAMERA_Z, MAX_LEVEL, ZONES, ADD;

		static
		{
			try
			{
				final String gpu = "net.runelite.client.plugins.gpu.";
				final Class<?> plugin = Class.forName(gpu + "GpuPlugin"), context = Class.forName(gpu + "GpuPlugin$SceneContext"),
					thread = Class.forName(gpu + "GpuPlugin$RenderThread"), list = Class.forName(gpu + "VAOList"), vao = Class.forName(gpu + "VAO"),
					vbo = Class.forName(gpu + "VBO"), zone = Class.forName(gpu + "Zone");
				CONTEXT = method(plugin, "context", Scene.class).asType(MethodType.methodType(Object.class, Object.class, Scene.class));
				ROOT = field(plugin.getDeclaredField("root"), Object.class);
				CALLBACKS = field(plugin.getDeclaredField("renderCallbackManager"), RenderCallbackManager.class);
				THREADS = field(plugin.getDeclaredField("rts"), Object[].class);
				OPAQUE = field(thread.getDeclaredField("vaoO"), Object.class);
				CLEAR = field(thread.getDeclaredField("vaoA"), Object.class);
				ROOM = method(list, "get", int.class).asType(MethodType.methodType(Object.class, Object.class, int.class));
				BUFFER = field(vao.getDeclaredField("vbo"), Object.class);
				INTS = field(vbo.getDeclaredField("vb"), IntBuffer.class);
				NAME = field(vao.getDeclaredField("vao"), int.class);
				RANGE = method(vao, "addRange", float[].class, Scene.class, int.class)
					.asType(MethodType.methodType(void.class, Object.class, float[].class, Scene.class, int.class));
				PROJECTION = field(context.getDeclaredField("projection"), float[].class);
				CAMERA_X = field(context.getDeclaredField("cameraX"), int.class);
				CAMERA_Y = field(context.getDeclaredField("cameraY"), int.class);
				CAMERA_Z = field(context.getDeclaredField("cameraZ"), int.class);
				MAX_LEVEL = field(context.getDeclaredField("maxLevel"), int.class);
				ZONES = field(context.getDeclaredField("zones"), Object[][].class);
				ADD = method(zone, "addTempAlphaModel", int.class, int.class, int.class, int.class, int.class, int.class, int.class)
					.asType(MethodType.methodType(void.class, Object.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class));
				final Field size = vao.getDeclaredField("VERT_SIZE");
				size.setAccessible(true);
				if (size.getInt(null) != FaceSorter.CORNER)
				{
					throw new IllegalStateException("a corner has " + size.getInt(null) + " bytes now");
				}
			}
			catch (ReflectiveOperationException e)
			{
				throw new IllegalStateException(e);
			}
		}

		private static MethodHandle method(Class<?> c, String name, Class<?>... types) throws ReflectiveOperationException
		{
			final Method m = c.getDeclaredMethod(name, types);
			m.setAccessible(true);
			return MethodHandles.lookup().unreflect(m);
		}

		private static MethodHandle field(Field f, Class<?> as) throws ReflectiveOperationException
		{
			f.setAccessible(true);
			return MethodHandles.lookup().unreflectGetter(f).asType(MethodType.methodType(as, Object.class));
		}
	}

	private static final class Cached
	{
		final DrawCallbacks gpu;
		final RenderCallbackManager callbacks;

		Cached(DrawCallbacks gpu, RenderCallbackManager callbacks)
		{
			this.gpu = gpu;
			this.callbacks = callbacks;
		}
	}

	/** The client thread's, then one for each of the GPU plugin's own threads, which draw animated objects. */
	private final FaceSorter[] sorters = new FaceSorter[1 + 16];
	private final AtomicInteger wrong = new AtomicInteger();
	private volatile Cached cached;

	/** Whether this fits the GPU plugin that runs. */
	static boolean possible()
	{
		try
		{
			return Gpu.CONTEXT != null;
		}
		catch (LinkageError e)
		{
			log.warn("RuneLite's GPU plugin has changed, leaving characters to it", e);
			return false;
		}
	}

	/** drawTemp. False if the GPU plugin has to draw it; then nothing has happened yet. Client thread. */
	boolean character(DrawCallbacks gpu, Projection projection, Scene scene, GameObject object, Model model, int orient, int x, int y, int z)
	{
		final Renderable renderable = object.getRenderable();
		final boolean byPriority = renderable.getRenderMode() == Renderable.RENDERMODE_SORTED_NO_DEPTH;
		// Height: to draw players over locs
		return draw(gpu, 0, projection, scene, object, model, orient, x, y, z, byPriority || model.getFaceTransparencies() != null || model.getTransparency() != 0,
			byPriority, object.getX() >> 10, object.getY() >> 10, renderable);
	}

	/** drawDynamic, on the client thread (-1) or one of the GPU plugin's. */
	boolean animated(DrawCallbacks gpu, int thread, Projection projection, Scene scene, TileObject object, Model model, int orient, int x, int y, int z)
	{
		return thread + 1 < sorters.length
			&& draw(gpu, thread + 1, projection, scene, object, model, orient, x, y, z, model.getFaceTransparencies() != null, false, x >> 10, z >> 10, null);
	}

	private boolean draw(DrawCallbacks gpu, int thread, Projection projection, Scene scene, TileObject object, Model model, int orient, int x, int y, int z,
		boolean sort, boolean byPriority, int zoneX, int zoneZ, Renderable high)
	{
		FaceSorter sorter = sorters[thread];
		if (sorter == null)
		{
			sorter = sorters[thread] = new FaceSorter();
		}
		if (wrong.get() >= ENOUGH || !sorter.takes(model))
		{
			return false;
		}
		IntBuffer toOpaque = null, toClear = null;
		int opaqueStart = 0, clearStart = 0;
		boolean inSorter = false;
		try
		{
			final Object context = scene.getWorldViewId() == WorldView.TOPLEVEL
				? (Object) Gpu.ROOT.invokeExact((Object) gpu)
				: (Object) Gpu.CONTEXT.invokeExact((Object) gpu, scene);
			Cached c = this.cached;
			if (c == null || c.gpu != gpu)
			{
				c = new Cached(gpu, (RenderCallbackManager) Gpu.CALLBACKS.invokeExact((Object) gpu));
				this.cached = c;
			}
			if (context == null || !c.callbacks.drawObject(scene, object))
			{
				return true;
			}

			final Object of = ((Object[]) Gpu.THREADS.invokeExact((Object) gpu))[thread];
			final int size = model.getFaceCount() * 3 * FaceSorter.CORNER;
			final int cameraX = (int) Gpu.CAMERA_X.invokeExact(context), cameraY = (int) Gpu.CAMERA_Y.invokeExact(context), cameraZ = (int) Gpu.CAMERA_Z.invokeExact(context);
			final Object opaque = (Object) Gpu.ROOM.invokeExact((Object) Gpu.OPAQUE.invokeExact(of), size);
			final Object clear = sort ? (Object) Gpu.ROOM.invokeExact((Object) Gpu.CLEAR.invokeExact(of), size) : null;
			if (opaque == null || sort && clear == null)
			{
				// Not on the client thread: there is room in the next frame
				return true;
			}
			toOpaque = (IntBuffer) Gpu.INTS.invokeExact((Object) Gpu.BUFFER.invokeExact(opaque));
			opaqueStart = toOpaque.position();
			if (!sort)
			{
				inSorter = true;
				sorter.plain(model, orient, x, y, z, cameraX, cameraY, cameraZ, toOpaque);
				inSorter = false;
				Gpu.RANGE.invokeExact(opaque, (float[]) Gpu.PROJECTION.invokeExact(context), scene, 0);
				return true;
			}
			toClear = (IntBuffer) Gpu.INTS.invokeExact((Object) Gpu.BUFFER.invokeExact(clear));
			clearStart = toClear.position();
			model.calculateBoundsCylinder();
			inSorter = true;
			sorter.sorted(projection, model, orient, x, y, z, cameraX, cameraY, cameraZ, toOpaque, toClear, byPriority);
			inSorter = false;
			final int end = toClear.position();
			Gpu.RANGE.invokeExact(opaque, (float[]) Gpu.PROJECTION.invokeExact(context), scene, byPriority ? Renderable.RENDERMODE_SORTED_NO_DEPTH : 0);
			if (end > clearStart)
			{
				final int offset = scene.getWorldViewId() == WorldView.TOPLEVEL ? OFFSET : 0;
				final Object zone = ((Object[][]) Gpu.ZONES.invokeExact(context))[zoneX + offset][zoneZ + offset];
				Gpu.ADD.invokeExact(zone, (int) Gpu.NAME.invokeExact(clear), clearStart, end, Math.min((int) Gpu.MAX_LEVEL.invokeExact(context), object.getPlane()),
					x & 1023, high == null ? y : y - high.getModelHeight(), z & 1023);
			}
			return true;
		}
		catch (Throwable t)
		{
			// Roll back any vertices written before the failure so the GPU plugin does not duplicate them
			if (toOpaque != null)
			{
				toOpaque.position(opaqueStart);
			}
			if (toClear != null)
			{
				toClear.position(clearStart);
			}
			sorters[thread] = new FaceSorter();
			// OSRS occasionally hands over malformed models (OOB indices/depth) that GpuPlugin also catches and ignores
			if (inSorter && t instanceof ArrayIndexOutOfBoundsException)
			{
				log.debug("Malformed model skipped by FaceSorter, handing to GPU plugin", t);
				return false;
			}
			final int n = wrong.incrementAndGet();
			if (n == 1 || n == ENOUGH)
			{
				log.warn("Model {} of {} that went wrong{}", n, ENOUGH, n == ENOUGH ? ", leaving them to the GPU plugin" : "", t);
			}
			return false;
		}
	}
}
