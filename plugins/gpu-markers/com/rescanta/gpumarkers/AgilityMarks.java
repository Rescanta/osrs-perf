package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.CameraFocusableEntity;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.ObjectID;
import net.runelite.client.game.AgilityShortcut;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.agility.AgilityConfig;
import net.runelite.client.plugins.agility.AgilityPlugin;

/** RuneLite's Agility: obstacles and shortcuts, traps, marks of grace, the stick and the Sepulchre's NPCs. */
final class AgilityMarks extends Takeover
{
	/** As the plugin has them. */
	private static final int REACH = 5000, TILE_WIDTH = 2, TILE_FILL = 50 << 24;
	private static final int TOO_HIGH_RGB = Color.ORANGE.getRGB(), TOO_HIGH_DARK = Color.ORANGE.darker().getRGB();

	private final Client client;
	private final AgilityConfig config;
	private AgilityPlugin agility;
	private Method getTile, getShortcut, getStick;
	private Set<?> traps = Set.of(), courses = Set.of(), sepulchre = Set.of(), sepulchreSkilling = Set.of(), portals = Set.of();
	private Collection<?> shortcuts = Set.of();
	private boolean highlightShortcuts, showTrapOverlay, showClickboxes, highlightSepulchreObstacles, highlightSepulchreSkilling,
		highlightPortals, highlightMarks, highlightStick, highlightSepulchreNpcs;
	private int portalsRgb, portalsDark, markRgb, markDark, overlayRgb, overlayDark, trapRgb, stickRgb, sepulchreRgb;

	AgilityMarks(Client client, AgilityConfig config)
	{
		super(AgilityPlugin.class.getName(), "net.runelite.client.plugins.agility.AgilityOverlay", "agility");
		this.client = client;
		this.config = config;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.agility();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Class<?> ids = Class.forName("net.runelite.client.plugins.agility.Obstacles"), obstacle = Class.forName("net.runelite.client.plugins.agility.Obstacle");
		traps = (Set<?>) get(field(ids, "TRAP_OBSTACLE_IDS"), null);
		courses = (Set<?>) get(field(ids, "OBSTACLE_IDS"), null);
		sepulchre = (Set<?>) get(field(ids, "SEPULCHRE_OBSTACLE_IDS"), null);
		sepulchreSkilling = (Set<?>) get(field(ids, "SEPULCHRE_SKILL_OBSTACLE_IDS"), null);
		portals = (Set<?>) get(field(ids, "PORTAL_OBSTACLE_IDS"), null);
		// The ids are the keys of a Multimap, which is not ours to compile against
		final Object byId = get(field(ids, "SHORTCUT_OBSTACLE_IDS"), null);
		shortcuts = Set.copyOf(((com.google.common.collect.Multimap<?, ?>) byId).keySet());
		getTile = method(obstacle, "getTile");
		getShortcut = method(obstacle, "getShortcut");
		getStick = method(AgilityPlugin.class, "getStickTile");
		agility = (AgilityPlugin) from;
	}

	@Override
	void settings()
	{
		highlightShortcuts = config.highlightShortcuts();
		showTrapOverlay = config.showTrapOverlay();
		showClickboxes = config.showClickboxes();
		highlightSepulchreObstacles = config.highlightSepulchreObstacles();
		highlightSepulchreSkilling = config.highlightSepulchreSkilling();
		highlightPortals = config.highlightPortals();
		highlightMarks = config.highlightMarks();
		highlightStick = config.highlightStick();
		highlightSepulchreNpcs = config.highlightSepulchreNpcs();
		final Color p = config.getPortalsColor(), m = config.getMarkColor(), o = config.getOverlayColor();
		portalsRgb = argb(p); portalsDark = darkerRgb(p);
		markRgb = argb(m); markDark = darkerRgb(m);
		overlayRgb = argb(o); overlayDark = darkerRgb(o);
		trapRgb = argb(config.getTrapColor());
		stickRgb = argb(config.stickHighlightColor());
		sepulchreRgb = argb(config.sepulchreHighlightColor());
	}

	private static int argb(Color c)
	{
		return c == null ? 0 : c.getRGB();
	}

	private static int darkerRgb(Color c)
	{
		return c == null ? 0 : c.darker().getRGB();
	}

	@Override
	void stop()
	{
		agility = null;
	}

	/** Of the player or what the camera follows. */
	private boolean near(LocalPoint at)
	{
		final CameraFocusableEntity focus = client.getCameraFocusEntity();
		return focus != null && at.distanceTo(focus.getCameraFocus()) < REACH;
	}

	private boolean shown(TileObject object, Object obstacle, WorldView view)
	{
		final int id = object.getId();
		return object.getWorldView() == view && ((Tile) call(getTile, obstacle)).getPlane() == view.getPlane()
			&& (highlightShortcuts || !shortcuts.contains(id))
			&& (showTrapOverlay || !traps.contains(id))
			&& (showClickboxes || !courses.contains(id))
			&& (highlightSepulchreObstacles || !sepulchre.contains(id))
			&& (highlightSepulchreSkilling || !sepulchreSkilling.contains(id))
			&& near(object.getLocalLocation());
	}

	/** Prifddinas has stones of which only some are safe at the moment. */
	private boolean dangerous(int id)
	{
		if (id < ObjectID.GRAVEYARD_POR_STEPPINGSTONE_0_WEST || id > ObjectID.GRAVEYARD_POR_STEPPINGSTONE_27_EAST)
		{
			return false;
		}
		final ObjectComposition def = client.getObjectDefinition(id);
		final ObjectComposition now = def != null && def.getImpostorIds() != null ? def.getImpostor() : null;
		return now != null && now.getId() == ObjectID.GRAVEYARD_POR_STEPPINGSTONE_DANGEROUS;
	}

	@Override
	void outlines(Outlines to, float scale)
	{
		final Map<TileObject, ?> obstacles = agility.getObstacles();
		if (obstacles.isEmpty())
		{
			return;
		}
		final boolean mark = highlightMarks && !agility.getMarksOfGrace().isEmpty();
		for (Map.Entry<TileObject, ?> e : obstacles.entrySet())
		{
			final TileObject object = e.getKey();
			final int id = object.getId();
			final boolean portal = portals.contains(id);
			if (traps.contains(id) || portal && !highlightPortals || !shown(object, e.getValue(), to.view()) || dangerous(id))
			{
				continue;
			}
			final AgilityShortcut shortcut = (AgilityShortcut) call(getShortcut, e.getValue());
			final int rgb, dark;
			if (portal)
			{
				rgb = portalsRgb; dark = portalsDark;
			}
			else if (mark)
			{
				rgb = markRgb; dark = markDark;
			}
			else if (shortcut == null || shortcut.getLevel() <= agility.getAgilityLevel())
			{
				rgb = overlayRgb; dark = overlayDark;
			}
			else
			{
				rgb = TOO_HIGH_RGB; dark = TOO_HIGH_DARK;
			}
			final int fill = rgb & 0xFFFFFF | (rgb >>> 24) / 5 << 24;
			// The line gets darker with the mouse on it, and solid
			to.object(object, new Outlines.Look().clickbox(rgb, fill, scale, dark, fill));
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		if (showTrapOverlay)
		{
			final Map<TileObject, ?> obstacles = agility.getObstacles();
			if (!obstacles.isEmpty())
			{
				for (Map.Entry<TileObject, ?> e : obstacles.entrySet())
				{
					final TileObject object = e.getKey();
					if (traps.contains(object.getId()) && shown(object, e.getValue(), to.view()))
					{
						final LocalPoint at = object.getLocalLocation();
						final boolean large = object instanceof GameObject;
						to.area(object.getPlane(), at.getX(), at.getY(), large ? ((GameObject) object).sizeX() : 1, large ? ((GameObject) object).sizeY() : 1,
							trapRgb, TILE_FILL, TILE_WIDTH * scale, Layer.Style.WHOLE);
					}
				}
			}
		}
		if (highlightMarks)
		{
			final List<Tile> marks = agility.getMarksOfGrace();
			for (int i = 0; i < marks.size(); i++)
			{
				item(to, marks.get(i), markRgb, scale);
			}
		}
		if (highlightStick)
		{
			item(to, (Tile) call(getStick, agility), stickRgb, scale);
		}
		if (highlightSepulchreNpcs)
		{
			final Set<NPC> npcs = agility.getNpcs();
			if (!npcs.isEmpty())
			{
				for (NPC npc : npcs)
				{
					final NPCComposition composition = npc.getTransformedComposition();
					if (composition != null && npc.getWorldView() == to.view())
					{
						tile(to, npc, composition.getSize(), false, true, sepulchreRgb, TILE_FILL, TILE_WIDTH * scale, Layer.Style.WHOLE);
					}
				}
			}
		}
	}

	private void item(Layer to, Tile tile, int rgb, float scale)
	{
		if (tile != null && tile.getLocalLocation().getWorldView() == to.view().getId() && tile.getPlane() == to.view().getPlane() && tile.getItemLayer() != null && near(tile.getLocalLocation()))
		{
			final LocalPoint at = tile.getLocalLocation();
			to.area(tile.getPlane(), at.getX(), at.getY(), 1, rgb, TILE_FILL, TILE_WIDTH * scale, Layer.Style.WHOLE);
		}
	}
}
