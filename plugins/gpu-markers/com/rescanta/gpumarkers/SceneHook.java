package com.rescanta.gpumarkers;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.FloatProjection;
import net.runelite.api.GameObject;
import net.runelite.api.GameState;
import net.runelite.api.Model;
import net.runelite.api.Projection;
import net.runelite.api.Renderable;
import net.runelite.api.Scene;
import net.runelite.api.SceneTileModel;
import net.runelite.api.SceneTilePaint;
import net.runelite.api.Texture;
import net.runelite.api.TileObject;
import net.runelite.api.WorldView;
import net.runelite.api.hooks.DrawCallbacks;
import net.runelite.client.callback.ClientThread;

/**
 * Stands between the game and RuneLite's GPU plugin or 117 HD: passes every call on and lets listeners draw in between.
 * Client thread only, except where the interface says otherwise (loadScene, drawDynamic).
 */
@Slf4j
@Singleton
public class SceneHook implements DrawCallbacks
{
	/**
	 * Everything runs on the client thread with the GPU plugin's context current. With 117 HD beforeCharacters and
	 * sceneEnding come later, when the interface has been drawn, but at the same place in the picture; afterCharacters does not come.
	 */
	public interface Listener
	{
		/** A new OpenGL context. Objects made in an older one are gone; do not delete them. */
		default void newContext()
		{
		}

		/**
		 * Before sceneStarted, with 117 HD only: its camera as a matrix by columns, where it stands, and where water is (null: not
		 * known yet). Without this call the camera is the GPU plugin's.
		 */
		default void camera(float[] matrix, float[] at, HdScene.Water water)
		{
		}

		/** The GPU plugin has set up the frame: framebuffer, viewport, program and depth test. */
		default void sceneStarted(Scene scene, float cameraX, float cameraY, float cameraZ, float pitch, float yaw,
			int minLevel, int level, int maxLevel)
		{
		}

		/**
		 * A boat, which is a small map of its own. Place: how it is moved and turned on the main map, a matrix by columns.
		 * Only good during this call.
		 */
		default void boatStarted(Scene scene, float[] place)
		{
		}

		/**
		 * A player, NPC or the like is handed over for this frame, to be drawn later. The model is only good during
		 * this call. Turned by orient, then moved to x, y (height) and z, all on the map or boat it is on.
		 */
		default void character(Scene scene, GameObject object, Model model, int orient, int x, int y, int z)
		{
		}

		/**
		 * The ground and all solid scenery are drawn, characters and animated objects not yet. For the main map this comes before
		 * the first boat is drawn, so that boats cover what lies on the water; then for each boat.
		 */
		default void beforeCharacters(Scene scene)
		{
		}

		/** Characters are drawn, see-through things not yet. */
		default void afterCharacters(Scene scene)
		{
		}

		/** All is drawn; the framebuffer is still bound. */
		default void sceneEnding(Scene scene)
		{
		}

		/** The whole interface is painted, nothing of this frame is on the screen yet. The GPU plugin's framebuffer is not bound. */
		default void interfaceDone()
		{
		}

		/**
		 * After interfaceDone, if the game fades the screen: the colour, multiplied by its opacity, that the GPU plugin is about to lay
		 * over the scene but not over the interface. Returns what is left for it to do.
		 */
		default int fading(int colour)
		{
			return colour;
		}

		default void sceneSwapped(Scene scene)
		{
		}

		/** Something that stands on these 8 x 8 tiles was put up or taken away. Counted from the corner of the extended map. */
		default void zoneChanged(Scene scene, int x, int y)
		{
		}

		/** Something did not work; the listener is dropped after this. */
		default void failed(Throwable t)
		{
		}

		/** The hook is letting go while the OpenGL context is still current; free resources here. */
		default void detached()
		{
		}
	}

	private static final String GPU_PLUGIN = "net.runelite.client.plugins.gpu.GpuPlugin";

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	/** For the recorder: sees every call. All but drawDynamic come on the client thread. */
	public interface Tap
	{
		/** Before and after a call is passed on. id: the pass, zone (x << 8 | z) or render thread. */
		void call(String name, Scene scene, int id, GameObject object, boolean after);
	}

	private final List<Listener> listeners = new CopyOnWriteArrayList<>();
	/** Stays set after unhooking: a map may still be loading on its own thread. */
	private volatile DrawCallbacks gpu;
	private volatile boolean hooked;
	private boolean pendingUnhook;
	/** Null with RuneLite's own GPU plugin. */
	private volatile HdScene hd;
	/** Set from the start of a frame until its marks on the main map are due. */
	private Scene waiting;
	private Boolean complete;
	private volatile Tap tap;
	/** Set if characters go around the GPU plugin's own, slower preparation. */
	private volatile Characters characters;

	/** The caller has to call check() once a frame or more from then on. */
	public void add(Listener listener)
	{
		if (pendingUnhook && client.getDrawCallbacks() == this)
		{
			pendingUnhook = false;
			hooked = true;
		}
		check();
		if (hooked)
		{
			listener.newContext();
		}
		listeners.add(listener);
	}

	public void remove(Listener listener)
	{
		listeners.remove(listener);
		if (listeners.isEmpty())
		{
			if (active())
			{
				unhookSafely();
			}
			hooked = false;
		}
	}

	/** Avoids calling setDrawCallbacks during LOADING, which triggers a 10 s deadlock in 117 HD. */
	private void unhookSafely()
	{
		waiting = null;
		if (client.getGameState() == GameState.LOADING)
		{
			pendingUnhook = true;
			log.info("Deferring unhook until map finishes loading");
			if (clientThread != null)
			{
				clientThread.invokeLater(() ->
				{
					finishPendingUnhook();
					return !pendingUnhook;
				});
			}
		}
		else
		{
			client.setDrawCallbacks(gpu);
			pendingUnhook = false;
			log.info("Unhooked");
		}
	}

	private void finishPendingUnhook()
	{
		if (pendingUnhook && client.getGameState() != GameState.LOADING)
		{
			pendingUnhook = false;
			waiting = null;
			if (listeners.isEmpty() && client.getDrawCallbacks() == this)
			{
				client.setDrawCallbacks(gpu);
				log.info("Unhooked after map load");
			}
		}
	}

	/** Whether listeners get called: the GPU plugin or 117 HD runs and we are in front of it. */
	public boolean active()
	{
		return hooked && client.getDrawCallbacks() == this;
	}

	public void setTap(Tap tap)
	{
		this.tap = tap;
	}

	/** Client thread. */
	void setFastCharacters(boolean on)
	{
		characters = on && Characters.possible() ? characters == null ? new Characters() : characters : null;
	}

	public DrawCallbacks gpu()
	{
		return gpu;
	}

	/** Gets in front of the GPU plugin if it has (re)started. It sets the callbacks itself on every start and stop. */
	public void check()
	{
		finishPendingUnhook();
		final DrawCallbacks now = client.getDrawCallbacks();
		if (now == this)
		{
			return;
		}

		hooked = false;
		if (now == null)
		{
			// Renderer stopped: allow retrying a singleton ZoneRenderer if 117 HD starts again
			strange = null;
			return;
		}
		// Changing the callbacks while a map loads makes the game load it again; 117 HD then waits for itself for 10 seconds
		if (client.getGameState() == GameState.LOADING || !known(now) || !complete())
		{
			return;
		}
		gpu = now;
		hooked = true;
		client.setDrawCallbacks(this);
		log.info("Hooked in front of {}", hd == null ? "the GPU plugin" : "117 HD");
		for (Listener l : listeners)
		{
			call(l, Listener::newContext);
		}
	}

	private DrawCallbacks strange;

	/** RuneLite's GPU plugin or 117 HD, as they were when this was written. */
	private boolean known(DrawCallbacks now)
	{
		final String name = now.getClass().getName();
		hd = null;
		if (name.equals(GPU_PLUGIN))
		{
			return true;
		}
		if (!name.equals(HdScene.RENDERER) || now == strange)
		{
			return false;
		}
		try
		{
			hd = new HdScene(now, scene -> each(l -> l.beforeCharacters(scene)), scene -> each(l -> l.sceneEnding(scene)));
			return true;
		}
		catch (ReflectiveOperationException | RuntimeException | LinkageError e)
		{
			log.warn("117 HD has changed, staying out", e);
			strange = now;
			return false;
		}
	}

	/** Whether the picture is drawn by 117 HD. */
	public boolean hd()
	{
		return hd != null;
	}

	private void each(Call call)
	{
		for (Listener l : listeners)
		{
			call(l, call);
		}
	}

	private interface Hd
	{
		void with(HdScene hd) throws Throwable;
	}

	/** If something is not as expected after all, 117 HD goes on alone. RuneLite's own GPU plugin still gets our marks. */
	private void hd(Hd what)
	{
		try
		{
			what.with(hd);
		}
		catch (Throwable t)
		{
			log.error("117 HD is different from what was expected, staying out", t);
			strange = gpu;
			waiting = null;
			for (Listener l : listeners)
			{
				try
				{
					l.detached();
				}
				catch (Throwable ignored)
				{
				}
			}
			// At once, even while a map loads: without the rest of 117 HD's insides nothing here may draw into it any more
			client.setDrawCallbacks(gpu);
			hooked = false;
			hd = null;
		}
	}

	/** A method this class does not pass on would silently do nothing. */
	private boolean complete()
	{
		if (complete == null)
		{
			complete = true;
			for (Method m : DrawCallbacks.class.getMethods())
			{
				if (Modifier.isStatic(m.getModifiers()))
				{
					continue;
				}
				try
				{
					SceneHook.class.getDeclaredMethod(m.getName(), m.getParameterTypes());
				}
				catch (NoSuchMethodException e)
				{
					log.warn("RuneLite's drawing interface has something new, staying out: {}", m);
					complete = false;
				}
			}
		}
		return complete;
	}

	private interface Call
	{
		void on(Listener l);
	}

	private void call(Listener l, Call call)
	{
		try
		{
			call.on(l);
		}
		catch (Throwable t)
		{
			log.error("{} failed, dropped", l.getClass().getSimpleName(), t);
			listeners.remove(l);
			l.failed(t);
		}
	}

	private static boolean main(Scene scene)
	{
		return scene.getWorldViewId() == WorldView.TOPLEVEL;
	}

	@Override
	public void preSceneDraw(Scene scene, Projection entityProjection,
		float cameraX, float cameraY, float cameraZ, float cameraPitch, float cameraYaw,
		int minLevel, int level, int maxLevel, Set<Integer> hideRoofIds)
	{
		finishPendingUnhook();
		final Tap t = tap;
		if (t != null)
		{
			t.call("start", scene, 0, null, false);
		}
		if (!main(scene))
		{
			sceneryDone();
		}
		gpu.preSceneDraw(scene, entityProjection, cameraX, cameraY, cameraZ, cameraPitch, cameraYaw, minLevel, level, maxLevel, hideRoofIds);
		if (t != null)
		{
			t.call("start", scene, 0, null, true);
		}
		if (main(scene))
		{
			waiting = scene;
			if (hd != null)
			{
				hd(h ->
				{
					h.start();
					final float[] matrix = h.matrix(), at = h.camera();
					final HdScene.Water water = h.water();
					each(l -> l.camera(matrix, at, water));
				});
				if (hd == null)
				{
					return;
				}
			}
			for (Listener l : listeners)
			{
				call(l, i -> i.sceneStarted(scene, cameraX, cameraY, cameraZ, cameraPitch, cameraYaw, minLevel, level, maxLevel));
			}
		}
		else if (entityProjection instanceof FloatProjection)
		{
			final float[] place = ((FloatProjection) entityProjection).getProjection();
			for (Listener l : listeners)
			{
				call(l, i -> i.boatStarted(scene, place));
			}
		}
	}

	/** The marks on the main map, if they are not there yet. */
	private void sceneryDone()
	{
		final Scene scene = waiting;
		waiting = null;
		if (scene != null)
		{
			marks(scene);
		}
	}

	private void marks(Scene scene)
	{
		if (hd != null)
		{
			hd(h -> h.beforeCharacters(scene));
		}
		else
		{
			for (Listener l : listeners)
			{
				call(l, i -> i.beforeCharacters(scene));
			}
		}
	}

	@Override
	public void drawPass(Projection entityProjection, Scene scene, int pass)
	{
		if (pass == PASS_OPAQUE)
		{
			if (main(scene))
			{
				sceneryDone();
			}
			else
			{
				marks(scene);
			}
		}
		final Tap t = tap;
		if (t != null)
		{
			t.call("pass", scene, pass, null, false);
		}
		gpu.drawPass(entityProjection, scene, pass);
		if (t != null)
		{
			t.call("pass", scene, pass, null, true);
		}
		if (hd == null && pass == PASS_OPAQUE && main(scene))
		{
			for (Listener l : listeners)
			{
				call(l, i -> i.afterCharacters(scene));
			}
		}
	}

	@Override
	public void postSceneDraw(Scene scene)
	{
		if (hd != null)
		{
			if (main(scene))
			{
				hd(h -> h.last(scene));
			}
			gpu.postSceneDraw(scene);
			return;
		}
		if (main(scene))
		{
			for (Listener l : listeners)
			{
				call(l, i -> i.sceneEnding(scene));
			}
		}
		final Tap t = tap;
		if (t != null)
		{
			t.call("end", scene, 0, null, false);
		}
		gpu.postSceneDraw(scene);
		if (t != null)
		{
			t.call("end", scene, 0, null, true);
		}
	}

	@Override
	public void swapScene(Scene scene)
	{
		final Tap t = tap;
		if (t != null)
		{
			t.call("swap", scene, 0, null, false);
		}
		gpu.swapScene(scene);
		if (t != null)
		{
			t.call("swap", scene, 0, null, true);
		}
		for (Listener l : listeners)
		{
			call(l, i -> i.sceneSwapped(scene));
		}
	}

	// The rest only passes on

	@Override
	public void draw(int overlayColor)
	{
		each(Listener::interfaceDone);
		final int[] fade = {overlayColor};
		if (overlayColor != 0)
		{
			each(l -> fade[0] = l.fading(fade[0]));
		}
		final Tap t = tap;
		if (t != null)
		{
			t.call("draw", null, 0, null, false);
		}
		gpu.draw(fade[0]);
		if (t != null)
		{
			t.call("draw", null, 0, null, true);
		}
	}

	@Override
	public void drawZoneOpaque(Projection entityProjection, Scene scene, int zx, int zz)
	{
		final Tap t = tap;
		if (t != null)
		{
			t.call("zone", scene, zx << 8 | zz, null, false);
		}
		gpu.drawZoneOpaque(entityProjection, scene, zx, zz);
		if (t != null)
		{
			t.call("zone", scene, zx << 8 | zz, null, true);
		}
	}

	@Override
	public void drawZoneAlpha(Projection entityProjection, Scene scene, int level, int zx, int zz)
	{
		final Tap t = tap;
		if (t != null)
		{
			t.call("alpha", scene, level << 16 | zx << 8 | zz, null, false);
		}
		gpu.drawZoneAlpha(entityProjection, scene, level, zx, zz);
		if (t != null)
		{
			t.call("alpha", scene, level << 16 | zx << 8 | zz, null, true);
		}
	}

	@Override
	public void drawDynamic(Projection worldProjection, Scene scene, TileObject tileObject, Renderable r, Model m, int orient, int x, int y, int z)
	{
		gpu.drawDynamic(worldProjection, scene, tileObject, r, m, orient, x, y, z);
	}

	@Override
	public void drawDynamic(int renderThreadId, Projection worldProjection, Scene scene, TileObject tileObject, Renderable r, Model m, int orient, int x, int y, int z)
	{
		final Tap t = tap;
		if (t != null)
		{
			t.call("dynamic", scene, renderThreadId, null, false);
		}
		final Characters fast = hooked && hd == null ? characters : null;
		if (fast == null || !fast.animated(gpu, renderThreadId, worldProjection, scene, tileObject, m, orient, x, y, z))
		{
			gpu.drawDynamic(renderThreadId, worldProjection, scene, tileObject, r, m, orient, x, y, z);
		}
		if (t != null)
		{
			t.call("dynamic", scene, renderThreadId, null, true);
		}
	}

	@Override
	public void drawTemp(Projection worldProjection, Scene scene, GameObject gameObject, Model m, int orient, int x, int y, int z)
	{
		for (Listener l : listeners)
		{
			call(l, i -> i.character(scene, gameObject, m, orient, x, y, z));
		}
		final Tap t = tap;
		if (t != null)
		{
			t.call("temp", scene, 0, gameObject, false);
		}
		final Characters fast = hooked && hd == null ? characters : null;
		if (fast == null || !fast.character(gpu, worldProjection, scene, gameObject, m, orient, x, y, z))
		{
			gpu.drawTemp(worldProjection, scene, gameObject, m, orient, x, y, z);
		}
		if (t != null)
		{
			t.call("temp", scene, 0, gameObject, true);
		}
	}

	@Override
	public void invalidateZone(Scene scene, int zx, int zz)
	{
		final Tap t = tap;
		if (t != null)
		{
			t.call("invalidate", scene, zx << 8 | zz, null, false);
		}
		gpu.invalidateZone(scene, zx, zz);
		for (Listener l : listeners)
		{
			call(l, i -> i.zoneChanged(scene, zx, zz));
		}
		if (t != null)
		{
			t.call("invalidate", scene, zx << 8 | zz, null, true);
		}
	}

	@Override
	public void loadScene(WorldView worldView, Scene scene)
	{
		gpu.loadScene(worldView, scene);
	}

	@Override
	public void despawnWorldView(WorldView worldView)
	{
		gpu.despawnWorldView(worldView);
	}

	@Override
	public boolean tileInFrustum(Scene scene, float pitchSin, float pitchCos, float yawSin, float yawCos, int cameraX, int cameraY, int cameraZ, int plane, int msx, int msy)
	{
		return gpu.tileInFrustum(scene, pitchSin, pitchCos, yawSin, yawCos, cameraX, cameraY, cameraZ, plane, msx, msy);
	}

	@Override
	public boolean zoneInFrustum(int zoneX, int zoneZ, int maxY, int minY)
	{
		return gpu.zoneInFrustum(zoneX, zoneZ, maxY, minY);
	}

	@Override
	@SuppressWarnings("deprecation")
	public void preSceneDraw(Scene scene, float cameraX, float cameraY, float cameraZ, float cameraPitch, float cameraYaw,
		int minLevel, int level, int maxLevel, Set<Integer> hideRoofIds)
	{
		gpu.preSceneDraw(scene, cameraX, cameraY, cameraZ, cameraPitch, cameraYaw, minLevel, level, maxLevel, hideRoofIds);
	}

	@Override
	public void draw(Projection projection, Scene scene, Renderable renderable, int orientation, int x, int y, int z, long hash)
	{
		gpu.draw(projection, scene, renderable, orientation, x, y, z, hash);
	}

	@Override
	public void drawScenePaint(Scene scene, SceneTilePaint paint, int plane, int tileX, int tileZ)
	{
		gpu.drawScenePaint(scene, paint, plane, tileX, tileZ);
	}

	@Override
	public void drawSceneTileModel(Scene scene, SceneTileModel model, int tileX, int tileZ)
	{
		gpu.drawSceneTileModel(scene, model, tileX, tileZ);
	}

	@Override
	public void drawScene(double cameraX, double cameraY, double cameraZ, double cameraPitch, double cameraYaw, int plane)
	{
		gpu.drawScene(cameraX, cameraY, cameraZ, cameraPitch, cameraYaw, plane);
	}

	@Override
	public void postDrawScene()
	{
		gpu.postDrawScene();
	}

	@Override
	public void animate(Texture texture, int diff)
	{
		gpu.animate(texture, diff);
	}

	@Override
	public void loadScene(Scene scene)
	{
		gpu.loadScene(scene);
	}
}
