package com.rescanta.gpumarkers;

import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.BufferProvider;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.HintArrowType;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Point;
import net.runelite.api.Scene;
import net.runelite.api.SpritePixels;
import net.runelite.api.Tile;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import static net.runelite.api.gameval.InterfaceID.Toplevel;
import static net.runelite.api.gameval.InterfaceID.ToplevelOsrsStretch;
import static net.runelite.api.gameval.InterfaceID.ToplevelPreEoc;

/**
 * The whole minimap, drawn by the graphics card in the resolution of the screen, into the picture of the scene once that is
 * done, where the map was in the interface of the last frame. The game paints its own into the picture of the interface. Right
 * after that, and before the frame, orbs and menus are painted over it, its pixels are cleared again, so that ours shows there.
 * If anything is not as expected the game's own map simply stays.
 */
@Slf4j
final class GpuMap extends MapPainter implements SceneHook.Listener
{
	interface Source
	{
		/** Marks that stay, up to date. */
		MapMarks still();

		void moving(MapPainter to);

		void mapFailed(Throwable t);
	}

	private static final float TILE = Perspective.LOCAL_TILE_SIZE;
	/** Pixels of the interface: how much more than what is cleared gets drawn, below the frame. Scaled edges mix with it. */
	private static final int MORE = 2;
	/** Where the game has the point the map turns around, from the middle of the map's pixels. */
	private static final float OFF_X = 0.5f, OFF_Y = 0.5f;
	private static final float DOT = 1.65f, OWN = -1.5f;
	/** In getMapDots(). */
	private static final int ITEM = 0, NPC = 1, PLAYER = 2, FRIEND = 3, TEAM = 4, FRIENDS_CHAT = 5, CLAN = 6;
	/** The game points to things further away than this with an arrow at the edge, up to a distance; in pixels of the interface. */
	private static final int ARROW_FROM = 65, ARROW_UNTIL = 300, ARROW_AT = 66;
	/** The tip of the white arrow for the course, from the middle. The game knows 16 courses. */
	private static final float COURSE_AT = 35.5f;
	private static final double COURSE = Math.PI / 8;
	/** At least one in so many pixels of its lower half has to be free to tell a black map. One in so many of all may be bright on one that stays black. */
	private static final int FREE = 10, STRAY = 150;
	/** From the middle of the largest boat to its end, in tiles. */
	private static final int BOAT = 7;
	private static final float FLAG = 0, HINT = 1, WHITE = 2, COLOURED = 3;
	/** Where the point of a coloured arrow at the edge is, in pixels of the interface. */
	private static final int TOWARDS_AT = 73;
	/** Of a line: how long its head is, and how wide to each side; its lines add half their width. */
	private static final float HEAD = 5.5f, HEAD_WIDE = 2.5f;
	/** The game's own ground moves by a quarter of a tile at a time. */
	private static final int STEP = Perspective.LOCAL_TILE_SIZE / 4;

	private final Client client;
	private final SceneHook hook;
	private final SpriteManager sprites;
	private final GpuPluginConfig gpuConfig;
	private final Source source;

	private final MapPictures pictures;
	private final MapSheet sheet;
	private MapRenderer renderer;
	private final MapRenderer.State state = new MapRenderer.State();
	private final MapRenderer.View view = new MapRenderer.View();
	private boolean settings = true, broken;
	private volatile boolean enabled, steps;

	/** Between the game's painting of the map and that of its frame there is an empty layer, for clicks on the compass. */
	final Overlay hole = new Overlay()
	{
		{
			setPosition(OverlayPosition.DYNAMIC);
			setLayer(OverlayLayer.MANUAL);
			drawAfterLayer(Toplevel.COMPASSCLICK);
			drawAfterLayer(ToplevelOsrsStretch.COMPASSCLICK);
			drawAfterLayer(ToplevelPreEoc.COMPASSCLICK);
		}

		@Override
		public Dimension render(Graphics2D graphics)
		{
			if (!apart && !own)
			{
				final Widget map = mapWidget();
				final Widget was = showAgain();
				painted(graphics, was != null && was == map);
			}
			return null;
		}
	};
	/**
	 * The map of Compact Orbs has no such layer before its frame. The game is spared that one until the whole interface is painted,
	 * and what lies below is cleared here, before any of it.
	 */
	final Overlay below = new Overlay()
	{
		{
			setPosition(OverlayPosition.DYNAMIC);
			setPriority(PRIORITY_HIGHEST);
			setLayer(OverlayLayer.UNDER_WIDGETS);
		}

		@Override
		public Dimension render(Graphics2D graphics)
		{
			if (apart)
			{
				paintedApart(graphics);
			}
			return null;
		}
	};
	/**
	 * The game takes many times as long for its map as we do for ours, so it is spared the work: its widget is hidden from the
	 * start of the scene until just after its turn, never while the game handles clicks. Now and then it does paint, to see
	 * whether there should be a map at all.
	 */
	private Widget hidden;
	private boolean hiddenOwn;
	private boolean checkAgain = true;
	/** What was there when it last did. */
	private Scene painted;
	/** The game's turn came in this frame; there is a map to be replaced, at the place below; ours is in the picture of the scene; the hole is there. */
	private boolean seen, placed, inScene, open;
	/** The scene of this frame is drawn or will be; the framebuffer it is in. */
	private boolean started;
	private int framebuffer;
	/** The colour of the game's fade that is in the picture of the scene; with 117 HD, that is to go into it. */
	private int fade;
	/** It is the map of Compact Orbs, and its turn came in this frame and is not finished yet. */
	private boolean apart, finishing;
	/** It is our own detached minimap in VIEWPORT_TRACKER_FRONT. */
	private boolean own;
	private DetachedMap detached;
	/**
	 * Of that one: what was painted over the map when we last looked, which is just before the game paints it again. Kept until the map
	 * is moved: without it, the frame around a black map makes it look like one that is not black.
	 */
	private boolean[] over = {};
	private boolean look, looked;
	/** The game has painted it black, in this frame and in the last one. */
	private boolean judged, dark, wasDark;
	private Font font;

	/** What the sheet was read from. */
	private Scene scene;
	private int plane;
	private boolean itemsChanged = true;
	private int[] items = new int[32];
	private int itemCount;

	/** The map in the interface. */
	private int left, top, wide, high;
	private boolean shaped, resized;
	/** Start and end of what can be seen of each row. */
	private int[] rows = {};
	private float focusX, focusY, zoom;
	private int yaw;

	private final MapSheet.Records boats = new MapSheet.Records(), tiles = new MapSheet.Records(), stillLines = new MapSheet.Records(), lines = new MapSheet.Records(), dots = new MapSheet.Records(),
		signs = new MapSheet.Records(), words = new MapSheet.Records();
	private Letters letters;
	/** Kinds of boats that were without a picture. */
	private final Set<Integer> strange = new HashSet<>();

	/** For measuring, in ns: reading the map, the work of the last frame before and with OpenGL. */
	long read, prepared, drawn;
	/** For measuring: leave it to the game. */
	volatile boolean off;

	GpuMap(Client client, SceneHook hook, SpriteManager sprites, GpuPluginConfig gpuConfig, Executor aside, Source source)
	{
		this.client = client;
		this.hook = hook;
		this.sprites = sprites;
		this.gpuConfig = gpuConfig;
		this.source = source;
		pictures = new MapPictures(client);
		sheet = new MapSheet(client, pictures, aside);
	}

	/** Whether this sharp minimap is enabled in config and active. */
	void setEnabled(boolean on)
	{
		enabled = on;
	}

	/** Move in steps, as the game's own does, instead of smoothly. */
	void setSteps(boolean on)
	{
		steps = on;
	}

	void setDetached(DetachedMap detached)
	{
		this.detached = detached;
	}

	/** Called from DetachedMap's drawAfterLayer(VIEWPORT_TRACKER_FRONT) right after our 1338 minimap widget draws. */
	void paintedDetached(Graphics2D graphics)
	{
		if (!enabled || broken || off)
		{
			showAgain();
			return;
		}
		if (detached != null && detached.isActive())
		{
			final Widget map = detached.minimapWidget();
			final boolean wasOwn = own;
			own = true;
			apart = finishing = false;
			if (!wasOwn)
			{
				inScene = false;
			}
			final Widget was = showAgain();
			painted(graphics, was != null && was == map);
		}
	}

	/** Whether GpuMap temporarily hid this widget for the current frame. */
	boolean isSpared(Widget w)
	{
		return w != null && hidden == w;
	}

	private Widget mapWidget()
	{
		final Widget w = detached == null ? null : detached.minimapWidget();
		return w != null ? w : Minimap.widget(client);
	}

	/** Restores the game's minimap widget if hidden and resets frame state. */
	void stop()
	{
		showAgain();
		placed = seen = open = inScene = judged = dark = wasDark = looked = look = apart = finishing = own = started = false;
		fade = 0;
		checkAgain = true;
		over = new boolean[0];
	}

	/** No scene any more: login screen or before. */
	void loggedOut()
	{
		stop();
		forget();
	}

	/** Settings of the GPU plugin. */
	void settingsChanged()
	{
		settings = true;
	}

	/** Something lies on the ground, or no longer. */
	void itemsChanged()
	{
		itemsChanged = true;
	}

	/** Let the game paint its map once more. */
	void checkAgain()
	{
		checkAgain = true;
	}

	/** The game's own map. Returns the widget that was hidden, or null. */
	private Widget showAgain()
	{
		final Widget map = hidden;
		final boolean wasOwn = hiddenOwn;
		hidden = null;
		hiddenOwn = false;
		if (map != null && (!wasOwn || (detached != null && detached.minimapWidget() == map)))
		{
			map.setHidden(false);
		}
		return map;
	}

	/** Whether the marks of this frame are on it, and must not be painted by somebody else. */
	boolean open()
	{
		if (apart && finishing && hidden == null)
		{
			judge(client.getBufferProvider());
		}
		return open || dark;
	}

	// ---- from the scene

	@Override
	public void newContext()
	{
		stop();
		renderer = null;
		settings = true;
		forget();
	}

	@Override
	public void detached()
	{
		free();
	}

	@Override
	public void sceneSwapped(Scene scene)
	{
		if (scene.getWorldViewId() == WorldView.TOPLEVEL)
		{
			forget();
		}
	}

	private void forget()
	{
		checkAgain = true;
		looked = look = false;
		scene = painted = null;
		sheet.forget();
		itemsChanged = true;
	}

	@Override
	public void zoneChanged(Scene scene, int x, int y)
	{
		if (scene == this.scene)
		{
			sheet.zoneChanged(x, y);
		}
	}

	@Override
	public void sceneStarted(Scene scene, float cameraX, float cameraY, float cameraZ, float pitch, float yaw, int minLevel, int level, int maxLevel)
	{
		if (!enabled || broken || off)
		{
			if (!enabled && renderer != null)
			{
				free();
				settings = true;
				forget();
			}
			else
			{
				stop();
			}
			return;
		}
		if (settings)
		{
			settings = false;
			free();
			// 117 HD has its own colours
			renderer = hook.hd() ? new MapRenderer(0, 0) : new MapRenderer(gpuConfig.colorBlindMode().ordinal(), gpuConfig.colorBlindIntensity());
			forget();
		}
		started = true;
		fade = 0;
		final Widget map = mapWidget();
		final boolean nowOwn = detached != null && detached.isActive();
		final boolean nowApart = !nowOwn && Minimap.isApart(map);
		// Its turn did not come in the last frame, or it is another one now
		placed &= seen && apart == nowApart && own == nowOwn;
		own = nowOwn;
		apart = nowApart;
		wasDark = dark;
		seen = open = inScene = judged = dark = finishing = false;
		final boolean same = placed && painted == client.getTopLevelWorldView().getScene();
		looked &= same && apart;
		// While a menu is open over Compact Orbs, defer probing so we never punch through it
		if (same && apart && checkAgain && client.isMenuOpen() && map != null)
		{
			look = looked = false;
			hidden = map;
			hiddenOwn = false;
			hidden.setHidden(true);
			return;
		}
		// What is over the map has to be known before the game paints it again
		look = checkAgain && same && apart && !looked;
		// Placed in the last frame, and nothing has happened since
		if (same && (!checkAgain || look) && map != null)
		{
			hidden = map;
			hiddenOwn = nowOwn;
			hidden.setHidden(true);
		}
		checkAgain = look;
	}

	/** With 117 HD this comes after the interface, otherwise before it. */
	@Override
	public void sceneEnding(Scene scene)
	{
		if (renderer == null || !(hook.hd() ? open : placed))
		{
			return;
		}
		final long start = System.nanoTime();
		final WorldView main = client.getTopLevelWorldView();
		final LocalPoint middle = Minimap.middle(client);
		if (middle == null)
		{
			return;
		}
		focusX = stepped(middle.getX(), middle.getX());
		focusY = stepped(middle.getY(), middle.getY());
		zoom = (float) client.getMinimapZoom();
		yaw = client.getCameraYawTarget();
		read(main);
		collect(main);
		final long collected = System.nanoTime();
		draw();
		inScene = true;
		prepared = collected - start;
		drawn = System.nanoTime() - collected;
	}

	/** The interface is painted, and nothing of this frame on the screen yet. */
	@Override
	public void interfaceDone()
	{
		if (apart && finishing)
		{
			finishing = false;
			try
			{
				finishApart(client.getBufferProvider());
			}
			catch (RuntimeException | LinkageError e)
			{
				failed(e);
			}
		}
		// The other one only if its turn never came
		showAgain();
	}

	/**
	 * The game's own map is part of the interface, so a fade of the screen leaves it as it is. Ours is in the scene, below the fade.
	 * So the fade is laid over the scene here, and the map drawn once more on top.
	 */
	@Override
	public int fading(int colour)
	{
		final GameState game = client.getGameState();
		if (renderer == null || !open || game != null && game.getState() < GameState.LOADING.getState())
		{
			return colour;
		}
		if (!started)
		{
			// Still the picture of an earlier frame
			return colour == fade ? 0 : colour;
		}
		started = false;
		fade = colour;
		if (!hook.hd())
		{
			state.keep();
			try
			{
				state.into(framebuffer);
				renderer.fade(fade);
				renderer.draw(view);
			}
			finally
			{
				state.putBack();
			}
		}
		return 0;
	}

	@Override
	public void failed(Throwable t)
	{
		stop();
		broken = true;
		source.mapFailed(t);
	}

	/** While the OpenGL context is still there. */
	void free()
	{
		stop();
		if (renderer != null)
		{
			renderer.free();
			renderer = null;
		}
	}

	// ---- between the map and its frame

	/** The game has painted its map, or would have if it had not been spared that. */
	private void painted(Graphics2D graphics, boolean spared)
	{
		seen = true;
		font = graphics.getFont();
		final BufferProvider picture = client.getBufferProvider();
		try
		{
			placed = !broken && !off && renderer != null && place(picture) && (spared || !black(picture, false));
			remember(spared);
			// If it was spared there is nothing but ours, or with 117 HD there will be. Names and the like in the scene are below it
			open = (hook.hd() || inScene) && (placed || spared);
			if (open)
			{
				clear(picture, false);
			}
		}
		catch (RuntimeException | LinkageError e)
		{
			failed(e);
		}
	}

	private void remember(boolean spared)
	{
		if (placed && !spared)
		{
			painted = client.getTopLevelWorldView().getScene();
		}
	}

	/** The map of Compact Orbs is about to be painted, and all that lies on it. */
	private void paintedApart(Graphics2D graphics)
	{
		seen = finishing = true;
		font = graphics.getFont();
		final Widget map = showAgain();
		final boolean spared = map != null;
		final BufferProvider picture = client.getBufferProvider();
		try
		{
			placed = !broken && !off && renderer != null && place(picture);
			remember(spared);
			open = placed && (spared || looked) && (hook.hd() || inScene);
			if (open && spared)
			{
				clear(picture, false);
				hidden = map;
				hiddenOwn = false;
				map.setHidden(true);
			}
		}
		catch (RuntimeException | LinkageError e)
		{
			failed(e);
		}
	}

	/** Everything is painted. If the game has painted its map too, that is taken out from between what lies below and above. */
	private void finishApart(BufferProvider picture)
	{
		if (hidden != null)
		{
			if (look)
			{
				looked = look(picture);
				if (!looked)
				{
					checkAgain = true;
				}
			}
			else
			{
				looked = false;
			}
			judged = true;
			return;
		}
		judge(picture);
		if (open)
		{
			clear(picture, true);
		}
		looked = false;
	}

	/** Whether the game has painted it black. Before anybody else paints on it, as long as we do that. */
	private void judge(BufferProvider picture)
	{
		if (!judged)
		{
			judged = true;
			// A menu that is opened over a black map is not the map coming back
			dark = placed && (wasDark && client.isMenuOpen() || black(picture, over.length == wide * high));
			placed &= !dark;
			open &= !dark;
		}
	}

	private boolean look(BufferProvider picture)
	{
		if (!inside(picture))
		{
			over = new boolean[0];
			return false;
		}
		if (over.length != wide * high)
		{
			over = new boolean[wide * high];
		}
		final int[] pixels = picture.getPixels();
		int free = 0, all = 0;
		for (int y = 0; y < high; y++)
		{
			final int row = (top + y) * picture.getWidth() + left;
			for (int x = rows[y * 2]; x < rows[y * 2 + 1]; x++)
			{
				final boolean hit = pixels[row + x] != 0;
				over[y * wide + x] = hit;
				if (y >= high / 2)
				{
					all++;
					free += hit ? 0 : 1;
				}
			}
		}
		// Snow over the whole screen, as in the God Wars Dungeon, would leave black() nothing to judge by, or a few pixels that happen to be black
		if (free * FREE < all)
		{
			over = new boolean[0];
			return false;
		}
		return true;
	}

	/** Arrows that point to a boat, and kinds of boats whose picture we do not know, if one is to be seen. */
	private boolean unknown(WorldView main)
	{
		if (client.hasHintArrow() && client.getHintArrowType() > HintArrowType.PLAYER)
		{
			return true;
		}
		final LocalPoint middle = Minimap.middle(client);
		if (main.worldEntities() != null)
		{
			for (WorldEntity boat : main.worldEntities())
			{
				if (middle != null && near(boat, middle, client.getMinimapZoom()) && pictures.boat(boat.getConfig().getId()) == null)
				{
					if (strange.add(boat.getConfig().getId()))
					{
						log.info("The game's minimap stays while a boat of kind {} is near", boat.getConfig().getId());
					}
					return true;
				}
			}
		}
		return false;
	}

	/** Whether it can be on the map. Of boats that lie in each other the game shows one, and nobody on the others. */
	private boolean near(WorldEntity boat, LocalPoint middle, double zoom)
	{
		if (boat == null || boat.isHiddenForOverlap())
		{
			return false;
		}
		final double x = boat.getLocalLocation().getX() - middle.getX(), y = boat.getLocalLocation().getY() - middle.getY(), reach = (wide / 2 / zoom + BOAT) * TILE;
		return x * x + y * y < reach * reach;
	}

	/** Whether there is a map that we know how to replace, and where. */
	private boolean place(BufferProvider picture)
	{
		// 117 HD's scene FBO only covers the 3D viewport, which excludes the fixed-mode minimap
		if (!client.isResized() && hook.hd())
		{
			return false;
		}
		final WorldView main = client.getTopLevelWorldView();
		final Widget map = mapWidget();
		if (main == null || map == null || client.getMinimapZoom() <= 0 || unknown(main) || Minimap.middle(client) == null)
		{
			return false;
		}
		final Point at = map.getCanvasLocation();
		final int newLeft = at.getX(), newTop = at.getY();
		final boolean nowResized = client.isResized();
		if (newLeft != left || newTop != top || wide != map.getWidth() || high != map.getHeight() || resized != nowResized)
		{
			looked = false;
			over = new boolean[0];
		}
		left = newLeft;
		top = newTop;
		if (!shaped || wide != map.getWidth() || high != map.getHeight() || resized != nowResized)
		{
			wide = map.getWidth();
			high = map.getHeight();
			resized = nowResized;
			final BufferedImage mask = Minimap.mask(client, sprites);
			final boolean[] inside = Minimap.inside(wide, high, mask);
			rows = new int[high * 2];
			for (int y = 0; y < high; y++)
			{
				int from = 0, to = wide;
				while (from < wide && !inside[y * wide + from])
				{
					from++;
				}
				while (to > from && !inside[y * wide + to - 1])
				{
					to--;
				}
				rows[y * 2] = from;
				rows[y * 2 + 1] = to;
			}
			// Not loaded yet: round for now, and asked again
			shaped = mask != null;
		}
		return inside(picture);
	}

	private boolean inside(BufferProvider picture)
	{
		return left >= 0 && top >= 0 && left + wide <= picture.getWidth() && top + high <= picture.getHeight();
	}

	/**
	 * Where the game does not want a map to be seen, it paints it black. Looks at the lower half, and if between only where nothing was
	 * over it. If it was black before, a few other pixels do not count: a number that changes over it.
	 */
	private boolean black(BufferProvider picture, boolean between)
	{
		if (!inside(picture))
		{
			return false;
		}
		final int[] pixels = picture.getPixels();
		int checked = 0, bright = 0;
		for (int y = high / 2; y < high; y++)
		{
			final int row = (top + y) * picture.getWidth() + left;
			for (int x = rows[y * 2]; x < rows[y * 2 + 1]; x++)
			{
				if (between && over[y * wide + x])
				{
					continue;
				}
				checked++;
				if ((pixels[row + x] & 0xFFFFFF) != 0 && (!wasDark || ++bright * STRAY > wide * high))
				{
					return false;
				}
			}
		}
		return checked > 0;
	}

	/** All of the map, or only where nothing was over it. */
	private void clear(BufferProvider picture, boolean between)
	{
		if (between && over.length != wide * high)
		{
			return;
		}
		final int[] pixels = picture.getPixels();
		final int stride = picture.getWidth();
		for (int y = 0; y < high && inside(picture); y++)
		{
			final int row = (top + y) * stride + left;
			if (!between)
			{
				Arrays.fill(pixels, row + rows[y * 2], row + rows[y * 2 + 1], 0);
				continue;
			}
			for (int x = rows[y * 2]; x < rows[y * 2 + 1]; x++)
			{
				if (!over[y * wide + x])
				{
					pixels[row + x] = 0;
				}
			}
		}
	}

	private void read(WorldView main)
	{
		if (scene != main.getScene() || plane != main.getPlane())
		{
			final long start = System.nanoTime();
			scene = main.getScene();
			plane = main.getPlane();
			itemsChanged = true;
			sheet.read(scene, plane);
			read = System.nanoTime() - start;
			log.debug("Read the minimap in {} us", read / 1000);
		}
		else
		{
			sheet.update();
		}
		if (itemsChanged)
		{
			itemsChanged = false;
			itemCount = 0;
			final Tile[][] tiles = scene.getTiles()[plane];
			for (int x = 0; x < tiles.length; x++)
			{
				for (int y = 0; y < tiles[x].length; y++)
				{
					if (tiles[x][y] != null && tiles[x][y].getItemLayer() != null)
					{
						if (itemCount == items.length)
						{
							items = Arrays.copyOf(items, itemCount * 2);
						}
						items[itemCount++] = x << 16 | y;
					}
				}
			}
		}
	}

	// ---- what moves

	private void collect(WorldView main)
	{
		boats.clear();
		tiles.clear();
		stillLines.clear();
		lines.clear();
		dots.clear();
		signs.clear();
		words.clear();
		if (letters == null || !letters.font().equals(font) || letters.overflowed())
		{
			letters = new Letters(font);
		}

		final SpritePixels[] looks = client.getMapDots();
		final int item = tint(looks, ITEM);
		for (int i = 0; i < itemCount; i++)
		{
			dot((items[i] >> 16) + 0.5f, (items[i] & 0xFFFF) + 0.5f, DOT, item);
		}
		final Player me = client.getLocalPlayer();
		actors(main, looks, me);
		boats(main, looks, me);

		for (Map.Entry<WorldView, Lines[]> e : source.still().lines().entrySet())
		{
			on(e.getKey());
			for (Lines l : e.getValue())
			{
				for (int i = 0; there && i < l.tiles.length; i += 2)
				{
					fill(l.tiles[i], l.tiles[i + 1], l.argb);
				}
				for (int i = 0; there && i < l.count * 4; i += 4)
				{
					line(stillLines, l.ends[i], l.ends[i + 1], l.ends[i + 2], l.ends[i + 3], l.argb);
				}
			}
		}
		on(main);
		source.moving(this);

		hintArrow(main);
		final LocalPoint flag = client.getLocalDestinationLocation();
		if (flag != null)
		{
			sign(flag.getX() / TILE, flag.getY() / TILE, FLAG, 0);
		}
		if (me != null && !me.getWorldView().isTopLevel() && spot(me.getLocalLocation()))
		{
			dot(spotX, spotY, OWN, -1);
			course();
		}
		else
		{
			dot(focusX, focusY, OWN, -1);
		}
	}

	private void actors(WorldView view, SpritePixels[] looks, Player me)
	{
		final int npc = tint(looks, NPC);
		for (NPC n : view.npcs())
		{
			final NPCComposition c = n == null ? null : n.getTransformedComposition();
			if (c != null && c.isMinimapVisible() && c.isInteractible())
			{
				dot(n.getLocalLocation(), npc);
			}
		}
		for (Player p : view.players())
		{
			if (p != null && p != me)
			{
				dot(p.getLocalLocation(), tint(looks, kind(p, me)));
			}
		}
	}

	private void boats(WorldView main, SpritePixels[] looks, Player me)
	{
		if (main.worldEntities() == null)
		{
			return;
		}
		final LocalPoint middle = new LocalPoint(Math.round(focusX * TILE), Math.round(focusY * TILE), WorldView.TOPLEVEL);
		for (WorldEntity boat : main.worldEntities())
		{
			final MapPictures.Boat picture = near(boat, middle, zoom) ? pictures.boat(boat.getConfig().getId()) : null;
			if (picture == null)
			{
				continue;
			}
			final LocalPoint at = boat.getLocalLocation();
			boats.add(stepped(at.getX(), at.getX()));
			boats.add(stepped(at.getY(), at.getY()));
			boats.add((float) picture.left);
			boats.add((float) picture.low);
			boats.add((float) picture.wide);
			boats.add((float) picture.high);
			boats.add((float) picture.number);
			boats.add(0f);
			// 1024 is north
			boats.add((float) ((boat.getOrientation() - 1024) * Math.PI / 1024));

			final WorldView view = boat.getWorldView();
			// Right after a world hop a boat can be there before its own small map is
			if (view == null || view.getScene() == null)
			{
				continue;
			}
			final int item = tint(looks, ITEM);
			final Tile[][] tiles = view.getScene().getTiles()[view.getPlane()];
			for (int x = 0; x < tiles.length; x++)
			{
				for (int y = 0; y < tiles[x].length; y++)
				{
					if (tiles[x][y] != null && tiles[x][y].getItemLayer() != null)
					{
						dot(new LocalPoint((int) ((x + 0.5f) * TILE), (int) ((y + 0.5f) * TILE), view.getId()), item);
					}
				}
			}
			actors(view, looks, me);
		}
	}

	/** At the helm the mouse on the map chooses a course. */
	private void course()
	{
		if (client.getVarbitValue(VarbitID.SAILING_SIDEPANEL_PLAYER_AT_HELM) == 0)
		{
			return;
		}
		final Point mouse = client.getMouseCanvasPosition();
		final int x = mouse.getX() - left, y = mouse.getY() - top;
		if (y < 0 || y >= high || x < rows[y * 2] || x >= rows[y * 2 + 1])
		{
			return;
		}
		final double turned = yaw * Math.PI / 8192;
		final double to = Math.round((Math.atan2(high / 2 - y, x - wide / 2) + turned) / COURSE) * COURSE;
		sign((float) (focusX + Math.cos(to) * COURSE_AT / zoom), (float) (focusY + Math.sin(to) * COURSE_AT / zoom), WHITE, to - turned);
	}

	private static int kind(Player p, Player me)
	{
		return p.isFriend() ? FRIEND : me != null && p.getTeam() > 0 && p.getTeam() == me.getTeam() ? TEAM
			: p.isFriendsChatMember() ? FRIENDS_CHAT : p.isClanMember() ? CLAN : PLAYER;
	}

	/** The brightest part of the game's dot. RuneLite's Minimap plugin changes these pictures. */
	private static int tint(SpritePixels[] looks, int which)
	{
		final SpritePixels s = looks == null || which >= looks.length ? null : looks[which];
		final int at = s == null ? 0 : s.getWidth() + 1;
		return 0xFF000000 | (s == null || at >= s.getPixels().length ? 0xFFFFFF : s.getPixels()[at]);
	}

	private void dot(float x, float y, float radius, int argb)
	{
		dots.add(x);
		dots.add(y);
		dots.add(radius);
		dots.add(argb);
	}

	/** The flag, or an arrow with its tip there and its direction on the screen. */
	private void sign(float x, float y, float kind, double angle)
	{
		sign(x, y, kind, angle, -1);
	}

	private void sign(float x, float y, float kind, double angle, int argb)
	{
		signs.add(x);
		signs.add(y);
		signs.add(kind);
		signs.add((float) angle);
		signs.add(argb);
	}

	/** With its tip so many pixels from the middle, pointing away from it. */
	private void edge(float dx, float dy, float away, int at, float kind, int argb)
	{
		final double part = at / away, a = yaw * Math.PI / 8192;
		sign((float) (focusX + dx * part), (float) (focusY + dy * part), kind, Math.atan2(Math.cos(a) * dy - Math.sin(a) * dx, Math.cos(a) * dx + Math.sin(a) * dy), argb);
	}

	/** Blinks above what it points to, or at the edge of the map in its direction. */
	private void hintArrow(WorldView main)
	{
		if (!client.hasHintArrow() || client.getGameCycle() % 20 >= 10)
		{
			return;
		}
		LocalPoint at = null;
		switch (client.getHintArrowType())
		{
			case HintArrowType.NPC:
				at = client.getHintArrowNpc() == null ? null : client.getHintArrowNpc().getLocalLocation();
				break;
			case HintArrowType.PLAYER:
				at = client.getHintArrowPlayer() == null ? null : client.getHintArrowPlayer().getLocalLocation();
				break;
			case HintArrowType.COORDINATE:
				if (client.getHintArrowPoint() != null)
				{
					final int x = client.getHintArrowPoint().getX() - main.getBaseX(), y = client.getHintArrowPoint().getY() - main.getBaseY();
					at = new LocalPoint(x * 128 + 64, y * 128 + 64, WorldView.TOPLEVEL);
				}
				break;
			default:
		}
		if (!spot(at))
		{
			return;
		}
		final float dx = spotX - focusX, dy = spotY - focusY, away = (float) Math.sqrt(dx * dx + dy * dy) * zoom;
		if (away <= ARROW_FROM)
		{
			sign(spotX, spotY, HINT, -Math.PI / 2);
		}
		else if (away < ARROW_UNTIL)
		{
			edge(dx, dy, away, ARROW_AT, HINT, -1);
		}
	}

	/** Of the marks that follow: whether their map is there, and how its tiles lie on the main one. */
	private boolean there;
	private float x0, y0, ax, ay, bx, by;
	private static final int APART = 16;

	@Override
	public void on(WorldView view)
	{
		x0 = y0 = ay = bx = 0;
		ax = by = 1;
		there = true;
		if (view != null && !view.isTopLevel())
		{
			final WorldEntity boat = boat(view.getId());
			// Far apart, because the places are rounded
			final int far = APART * Perspective.LOCAL_TILE_SIZE;
			final LocalPoint o = boat == null ? null : boat.transformToMainWorld(new LocalPoint(0, 0, view.getId())),
				a = boat == null ? null : boat.transformToMainWorld(new LocalPoint(far, 0, view.getId())),
				b = boat == null ? null : boat.transformToMainWorld(new LocalPoint(0, far, view.getId()));
			there = o != null && a != null && b != null;
			if (there)
			{
				x0 = stepped(o.getX(), boat.getLocalLocation().getX());
				y0 = stepped(o.getY(), boat.getLocalLocation().getY());
				ax = (a.getX() - o.getX()) / TILE / APART;
				ay = (a.getY() - o.getY()) / TILE / APART;
				bx = (b.getX() - o.getX()) / TILE / APART;
				by = (b.getY() - o.getY()) / TILE / APART;
			}
		}
	}

	private void line(MapSheet.Records to, int fromX, int fromY, int toX, int toY, int argb)
	{
		MapSheet.line(to, x0 + fromX * ax + fromY * bx, y0 + fromX * ay + fromY * by, x0 + toX * ax + toY * bx, y0 + toX * ay + toY * by, argb);
	}

	@Override
	public void line(int fromX, int fromY, int toX, int toY, int argb)
	{
		if (there && argb >>> 24 > Network.INVISIBLE)
		{
			line(lines, fromX, fromY, toX, toY, argb);
		}
	}

	@Override
	public void fill(int x, int y, int argb)
	{
		if (there && argb >>> 24 > Network.INVISIBLE)
		{
			corner(x, y, argb);
			corner(x + 1, y, argb);
			corner(x, y + 1, argb);
			corner(x, y + 1, argb);
			corner(x + 1, y, argb);
			corner(x + 1, y + 1, argb);
		}
	}

	private void corner(int x, int y, int argb)
	{
		tiles.add(x0 + x * ax + y * bx);
		tiles.add(y0 + x * ay + y * by);
		tiles.add(argb);
	}

	private WorldEntity boat(int view)
	{
		final WorldView main = client.getTopLevelWorldView();
		return main == null || main.worldEntities() == null ? null : main.worldEntities().byIndex(view);
	}

	/** Where the last thing asked for is drawn, in tiles of the main map. */
	private float spotX, spotY;

	/**
	 * False if it is nowhere on the map. With steps, everything goes by the same ones: beside the game's stepping ground its dots,
	 * which do not, tremble. What is on a boat goes along with that, or the crew would tremble on it.
	 */
	private boolean spot(LocalPoint at)
	{
		LocalPoint place = at, mover = at;
		if (at != null && at.getWorldView() != WorldView.TOPLEVEL)
		{
			final WorldEntity boat = boat(at.getWorldView());
			place = boat == null ? null : boat.transformToMainWorld(at);
			mover = boat == null ? null : boat.getLocalLocation();
		}
		if (place == null)
		{
			return false;
		}
		spotX = stepped(place.getX(), mover.getX());
		spotY = stepped(place.getY(), mover.getY());
		return true;
	}

	/** In tiles, moved back by as much as the mover is past its last step. */
	private float stepped(int at, int mover)
	{
		return (steps ? at - (mover & STEP - 1) : at) / TILE;
	}

	@Override
	public void dot(LocalPoint at, int rgb)
	{
		if (spot(at))
		{
			dot(spotX, spotY, DOT, 0xFF000000 | rgb);
		}
	}

	@Override
	public void text(LocalPoint at, String text, int rgb)
	{
		if (text != null && !text.isEmpty() && spot(at))
		{
			letters.put(words, spotX, spotY, text, rgb);
		}
	}

	@Override
	void way(LocalPoint from, LocalPoint to, int argb)
	{
		if (argb >>> 24 <= Network.INVISIBLE || !spot(from))
		{
			return;
		}
		final float x0 = spotX, y0 = spotY;
		if (!spot(to))
		{
			return;
		}
		final float x1 = spotX, y1 = spotY, far = (float) Math.hypot(x1 - x0, y1 - y0);
		MapSheet.line(lines, x0, y0, x1, y1, argb);
		if (far > 0)
		{
			final float dx = (x1 - x0) / far / zoom, dy = (y1 - y0) / far / zoom;
			final float bx = x1 - dx * HEAD, by = y1 - dy * HEAD;
			// Close enough together to fill it
			for (float side = -HEAD_WIDE; side <= HEAD_WIDE; side += HEAD_WIDE / 2)
			{
				MapSheet.line(lines, x1, y1, bx - dy * side, by + dx * side, argb);
			}
			MapSheet.line(lines, bx - dy * HEAD_WIDE, by + dx * HEAD_WIDE, bx + dy * HEAD_WIDE, by - dx * HEAD_WIDE, argb);
		}
	}

	@Override
	boolean reaches(LocalPoint at)
	{
		return spot(at) && Math.hypot(spotX - focusX, spotY - focusY) * zoom <= ARROW_FROM;
	}

	@Override
	void arrow(LocalPoint at, int argb)
	{
		if (spot(at))
		{
			sign(spotX, spotY, COLOURED, -Math.PI / 2, argb);
		}
	}

	@Override
	void towards(LocalPoint at, int argb)
	{
		if (spot(at))
		{
			final float dx = spotX - focusX, dy = spotY - focusY, away = (float) Math.hypot(dx, dy) * zoom;
			if (away > 0)
			{
				edge(dx, dy, away, TOWARDS_AT, COLOURED, argb);
			}
		}
	}

	// ---- with OpenGL

	/** Into the picture of the scene, which is bound and has the viewport of the game. */
	private void draw()
	{
		state.keep();
		framebuffer = state.framebuffer;
		final int[] viewport = state.viewport;
		// As the GPU plugin and 117 HD work out the viewport, in pixels of the screen
		double scaleX = 1, scaleY = 1, x = client.getViewportXOffset(), y = client.getViewportYOffset(), w = client.getViewportWidth(), h = client.getViewportHeight();
		if (client.isStretchedEnabled())
		{
			final Dimension d = client.getStretchedDimensions();
			scaleX = d.getWidth() / client.getCanvasWidth();
			scaleY = d.getHeight() / client.getCanvasHeight();
			w = Math.ceil(scaleX * w) + 2;
			h = Math.ceil(scaleY * h) + 2;
			x = Math.floor(scaleX * x) - 1;
			y = Math.floor(scaleY * y) - 1;
		}
		// From there to its pixels, of which there may be more with a scaled desktop
		final double perX = viewport[2] / w, perY = viewport[3] / h;
		scaleX *= perX;
		scaleY *= perY;
		final double fromX = viewport[0] - x * perX, fromY = viewport[1] + viewport[3] + y * perY;
		final int west = (int) Math.floor(fromX + (left - MORE - 1) * scaleX), east = (int) Math.ceil(fromX + (left + wide + MORE + 1) * scaleX);
		final int south = (int) Math.floor(fromY - (top + high + MORE + 1) * scaleY), north = (int) Math.ceil(fromY - (top - MORE - 1) * scaleY);
		view.at(west, south, east - west, north - south, (float) (fromX + (left + wide / 2 + OFF_X) * scaleX), (float) (fromY - (top + high / 2 + OFF_Y) * scaleY),
			(float) ((Math.max(wide, high) / 2f + MORE) * scaleX), (float) scaleX, (float) (scaleY / scaleX));
		view.of(focusX, focusY, zoom, yaw);

		try
		{
			renderer.still(sheet, pictures);
			renderer.moving(boats, tiles, stillLines, lines, dots, signs, words, letters);
			if (fade != 0)
			{
				renderer.fade(fade);
			}
			renderer.draw(view);
		}
		finally
		{
			state.putBack();
		}
	}
}
