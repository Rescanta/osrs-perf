package com.rescanta.gpumarkers;

import java.awt.Font;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Point;
import net.runelite.api.Scene;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.plugins.gpu.GpuPluginConfig;

/** Keeps the marks on the graphics card and draws them between the scenery and the characters, labels above all. */
public final class MarkScene implements SceneHook.Listener
{
	/** Where the marks come from. All are asked for once for the main map and once for each boat in the picture; view() tells which. */
	public interface Source
	{
		/** Of the main map. */
		Ground ground();

		/** Marks that stay as they are until changed(). */
		void still(Layer to);

		/** Marks that move or change often. Asked for every frame. */
		void moving(Layer to);

		/** Characters to be outlined in this frame. */
		void outlines(Outlines to);

		/** Around the player, in tiles. */
		int distance();

		/** Of labels, where 1 is as large as RuneLite draws them. */
		float labelSize();

		/** Called once per drawn frame before checking for bakes. */
		default void prepare()
		{
		}

		void failed();
	}

	private final Client client;
	private final Source source;
	private final GpuPluginConfig gpuConfig;
	private final Supplier<Font> font;

	private final Layer still = new Layer(), moving = new Layer();
	private final Outlines outlines = new Outlines();
	private MarkRenderer renderer;
	private Letters letters;
	private final Icons icons = new Icons();
	private Ground ground;
	private volatile boolean changed = true, decksChanged = true, settings = true;

	/** The marks on a boat. */
	private static final class Deck
	{
		private WorldView view;
		private Ground ground;
		private MarkRenderer.Part part;
		private float[] place;
		private boolean changed = true;
		private long seen;
		/** Somebody else's boat had no marks in this game tick: most never do. */
		private int bare = -1;
		/** How much of the outlines was for it. */
		private int asked;
	}

	/** By the boat's id. */
	private final Map<Integer, Deck> decks = new HashMap<>();
	/** The main map and the boats of this frame. */
	private final List<MarkRenderer.Part> parts = new ArrayList<>();
	private long frame;

	/** For measuring: how long the last bake and the last frame's moving marks took, in ns. */
	public long baked, moved;

	public MarkScene(Client client, GpuPluginConfig gpuConfig, Supplier<Font> font, Source source)
	{
		this.client = client;
		this.gpuConfig = gpuConfig;
		this.font = font;
		this.source = source;
	}

	/** Marks, plane or map. Safe from any thread; decks are marked dirty on the client thread. */
	public void changed()
	{
		changed = true;
		decksChanged = true;
	}

	/** Settings of the GPU plugin, or the font. */
	public void settingsChanged()
	{
		settings = true;
	}

	@Override
	public void newContext()
	{
		renderer = null;
		decks.clear();
		settings = changed = decksChanged = true;
		otherMatrix = null;
		water = null;
	}

	@Override
	public void detached()
	{
		free();
	}

	@Override
	public void sceneSwapped(Scene scene)
	{
		changed();
	}

	private float x, y, distance;
	/** Only with 117 HD. */
	private float[] otherMatrix, otherCamera;
	private HdScene.Water water;

	@Override
	public void camera(float[] matrix, float[] at, HdScene.Water water)
	{
		if (this.water != water)
		{
			this.water = water;
			changed = true;
		}
		otherMatrix = matrix;
		otherCamera = at;
	}

	@Override
	public void sceneStarted(Scene scene, float cameraX, float cameraY, float cameraZ, float pitch, float yaw,
		int minLevel, int level, int maxLevel)
	{
		if (settings)
		{
			settings = false;
			free();
			if (otherMatrix == null)
			{
				renderer = new MarkRenderer(gpuConfig.colorBlindMode().ordinal(), gpuConfig.colorBlindIntensity(), false);
				renderer.fog(Math.min(gpuConfig.drawDistance(), 184), gpuConfig.fogDepth(), client.getExpandedMapLoading());
			}
			else
			{
				renderer = new MarkRenderer(0, 0, true);
			}
			letters = new Letters(font.get());
			changed = true;
		}

		final Player player = client.getLocalPlayer();
		LocalPoint at = player == null ? null : player.getLocalLocation();
		x = cameraX;
		y = cameraZ;
		if (at != null)
		{
			WorldEntity boat = null;
			if (!player.getWorldView().isTopLevel())
			{
				final WorldView top = client.getTopLevelWorldView();
				boat = top == null || top.worldEntities() == null ? null : top.worldEntities().byIndex(player.getWorldView().getId());
				at = boat == null ? null : boat.transformToMainWorld(at);
			}
			if (at != null)
			{
				x = at.getX();
				y = at.getY();
			}
		}
		distance = source.distance() * Perspective.LOCAL_TILE_SIZE;
		renderer.reach(x, y, distance);
		int width = client.getViewportWidth(), height = client.getViewportHeight(), more = 0;
		if (otherMatrix == null)
		{
			renderer.camera(cameraX, cameraY, cameraZ, pitch, yaw, client.getScale(), width, height);
		}
		else
		{
			cameraX = otherCamera[0];
			cameraY = otherCamera[1];
			cameraZ = otherCamera[2];
			renderer.camera(otherMatrix, otherCamera, height);
			// In Stretched Mode a little more is drawn than is seen, on each side
			more = (renderer.across(client.getScale(), 0) - width) / 2;
			width += 2 * more;
			height += 2 * more;
			renderer.camera(otherMatrix, otherCamera, height);
		}

		source.prepare();
		if (letters.overflowed() | icons.overflowed())
		{
			changed();
		}
		if (decksChanged)
		{
			decksChanged = false;
			for (Deck d : decks.values())
			{
				d.changed = true;
				d.bare = -1;
			}
		}
		if (changed)
		{
			changed = false;
			bake();
		}
		frame++;
		parts.clear();
		parts.add(renderer.main);
		final Point mouse = client.getMouseCanvasPosition();
		outlines.start(client.getTopLevelWorldView(), icons, renderer.matrix(), cameraX, cameraY, cameraZ, width, height,
			mouse.getX() - client.getViewportXOffset() + more, mouse.getY() - client.getViewportYOffset() + more);
		if (ground != null)
		{
			source.outlines(outlines);
		}
	}

	@Override
	public void boatStarted(Scene scene, float[] place)
	{
		final WorldView view = renderer == null || ground == null ? null : client.getWorldView(scene.getWorldViewId());
		if (view == null)
		{
			return;
		}
		Deck d = decks.get(view.getId());
		if (d == null || d.view != view)
		{
			if (d != null)
			{
				d.part.free();
			}
			decks.put(view.getId(), d = new Deck());
			d.view = view;
			d.part = renderer.new Part();
		}
		final Player player = client.getLocalPlayer();
		final boolean mine = player != null && player.getWorldView() == view;
		if (!mine && (d.bare == client.getTickCount() || Math.max(Math.abs(place[12] - x), Math.abs(place[14] - y)) > distance))
		{
			return;
		}
		d.place = place.clone();
		d.part.place(place);
		if (d.changed)
		{
			d.changed = false;
			d.ground = Ground.of(view);
			still.start(d.ground, view, letters, icons, 0, 0, Float.MAX_VALUE);
			source.still(still);
			d.part.still(still);
		}
		d.seen = frame;
		parts.add(d.part);

		final int before = outlines.asked();
		outlines.on(view, d.place);
		source.outlines(outlines);
		d.asked = outlines.asked() - before;
		outlines.on(client.getTopLevelWorldView(), null);
	}

	/** Of a boat, if it is in this frame. */
	private Deck deck(Scene scene)
	{
		final Deck d = decks.get(scene.getWorldViewId());
		return d == null || d.seen != frame ? null : d;
	}

	@Override
	public void character(Scene scene, GameObject object, Model model, int orient, int x, int y, int z)
	{
		if (!outlines.any())
		{
			return;
		}
		if (scene.getWorldViewId() == WorldView.TOPLEVEL)
		{
			outlines.character(object.getRenderable(), model, orient, x, y, z);
			return;
		}
		final Deck d = deck(scene);
		if (d != null)
		{
			outlines.on(d.view, d.place);
			outlines.character(object.getRenderable(), model, orient, x, y, z);
			outlines.on(client.getTopLevelWorldView(), null);
		}
	}

	private void bake()
	{
		final long start = System.nanoTime();
		ground = source.ground();
		// Everywhere on the map: the player moves on without a new bake
		still.start(ground, client.getTopLevelWorldView(), letters, icons, x, y, Float.MAX_VALUE);
		if (ground != null)
		{
			source.still(still);
		}
		renderer.main.still(still);
		if (otherMatrix != null && ground != null)
		{
			renderer.water(ground.water(water), ground.wide(), ground.first());
		}
		baked = System.nanoTime() - start;
	}

	@Override
	public void beforeCharacters(Scene scene)
	{
		if (renderer == null || ground == null)
		{
			return;
		}
		if (scene.getWorldViewId() != WorldView.TOPLEVEL)
		{
			final Deck d = deck(scene);
			if (d != null)
			{
				moving.start(d.ground, d.view, letters, icons, 0, 0, Float.MAX_VALUE);
				source.moving(moving);
				d.part.moving(moving);
				renderer.draw(d.part);
				if (d.asked == 0 && d.part.empty())
				{
					d.bare = client.getTickCount();
				}
			}
			return;
		}
		final long start = System.nanoTime();
		moving.start(ground, client.getTopLevelWorldView(), letters, icons, x, y, distance);
		source.moving(moving);
		renderer.main.moving(moving);
		moved = System.nanoTime() - start;
		renderer.draw(renderer.main);
	}

	@Override
	public void sceneEnding(Scene scene)
	{
		if (renderer != null && ground != null)
		{
			outlines.missed(client);
			// If moving() wrapped the glyph atlas, re-bake still and moving labels before drawing so none render garbled
			if (letters.overflowed() | icons.overflowed())
			{
				bake();
				moving.start(ground, client.getTopLevelWorldView(), letters, icons, x, y, distance);
				source.moving(moving);
				renderer.main.moving(moving);
				for (Deck d : decks.values())
				{
					if (d.seen == frame)
					{
						still.start(d.ground, d.view, letters, icons, 0, 0, Float.MAX_VALUE);
						source.still(still);
						d.part.still(still);
						moving.start(d.ground, d.view, letters, icons, 0, 0, Float.MAX_VALUE);
						source.moving(moving);
						d.part.moving(moving);
					}
					else
					{
						d.changed = true;
					}
				}
			}
			renderer.ending(parts, outlines, letters, icons, source.labelSize());
			// Sailed away, or gone
			for (final Iterator<Deck> i = decks.values().iterator(); i.hasNext(); )
			{
				final Deck d = i.next();
				if (client.getWorldView(d.view.getId()) != d.view)
				{
					d.part.free();
					i.remove();
				}
			}
		}
	}

	@Override
	public void failed(Throwable t)
	{
		source.failed();
	}

	/** While the OpenGL context is still there. */
	public void free()
	{
		if (renderer != null)
		{
			decks.values().forEach(d -> d.part.free());
			renderer.free();
			renderer = null;
		}
		decks.clear();
	}

	public int pieces()
	{
		return renderer == null ? 0 : renderer.pieces();
	}
}
