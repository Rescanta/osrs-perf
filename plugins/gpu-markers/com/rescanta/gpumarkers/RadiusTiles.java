package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Objects;
import net.runelite.api.Client;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.Plugin;

/** The squares of the hub plugin Radius Markers (Skretzo). The world map stays with it. */
final class RadiusTiles extends Takeover
{
	/** A square of the plugin: a radius, a colour and whether it is shown. */
	private static final class Kind
	{
		private final Field radius, colour, visible;
		/** The switch for all markers; null has none. */
		private final String include;
		private boolean included;

		private Kind(Class<?> marker, String name, String include) throws ReflectiveOperationException
		{
			radius = name.equals("spawn") ? null : field(marker, name + "Radius");
			colour = field(marker, name + "Colour");
			visible = field(marker, name + "Visible");
			this.include = include;
		}

		private boolean on(Object marker)
		{
			return included && (boolean) get(visible, marker);
		}

		private int radius(Object marker)
		{
			return radius == null ? 0 : (int) get(radius, marker);
		}

		private int colour(Object marker)
		{
			return ((Color) get(colour, marker)).getRGB();
		}
	}

	private final Client client;
	private final ConfigManager configManager;

	private Plugin from;
	private Field markers, shown, npcId, attackType;
	private Method getWorldPoint, getInstanceWorldPoints, exclude;
	private Kind retreat, aggression, most, wander, spawn, interaction, hunt, attack;
	private float width;
	private int state;
	private boolean onMap;

	/** Takes the squares: around size x size tiles, without the corner tiles if cut. */
	private interface Squares
	{
		void add(int west, int south, int size, boolean cut, int argb);
	}

	private int[] cornerX = new int[64], cornerY = new int[64];

	RadiusTiles(Client client, ConfigManager configManager)
	{
		super("com.radiusmarkers.RadiusMarkerPlugin", "com.radiusmarkers.RadiusMarkerSceneOverlay", "radiusmarkers");
		this.client = client;
		this.configManager = configManager;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.radiusMarkers();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Class<?> marker = Class.forName("com.radiusmarkers.ColourRadiusMarker", false, from.getClass().getClassLoader());
		markers = field(from.getClass(), "markers");
		getInstanceWorldPoints = method(from.getClass(), "getInstanceWorldPoints", WorldPoint.class);
		exclude = method(from.getClass(), "exclude", NPC.class);
		shown = field(marker, "visible");
		npcId = field(marker, "npcId");
		attackType = field(marker, "attackType");
		getWorldPoint = method(marker, "getWorldPoint");
		retreat = new Kind(marker, "retreatInteraction", "includeRetreatInteractionRange");
		aggression = new Kind(marker, "aggression", "includeAggressionRange");
		most = new Kind(marker, "max", "includeMaxRange");
		wander = new Kind(marker, "wander", "includeWanderRange");
		spawn = new Kind(marker, "spawn", null);
		interaction = new Kind(marker, "interaction", "includeInteractionRange");
		hunt = new Kind(marker, "hunt", "includeHuntRange");
		attack = new Kind(marker, "attack", "includeAttackRange");
		this.from = from;
	}

	@Override
	void stop()
	{
		from = null;
	}

	@Override
	void settings()
	{
		// RuneLite stores the defaults of a plugin's settings when it starts
		for (Kind k : new Kind[]{retreat, aggression, most, wander, spawn, interaction, hunt, attack})
		{
			k.included = k.include == null || Boolean.parseBoolean(configManager.getConfiguration(group, k.include));
		}
		final String w = configManager.getConfiguration(group, "borderWidth");
		width = w == null ? 2 : Float.parseFloat(w);
		onMap = Boolean.parseBoolean(configManager.getConfiguration(group, "showMinimap"));
	}

	private Collection<?> markers()
	{
		return (Collection<?>) get(markers, from);
	}

	@Override
	boolean changed(boolean tick)
	{
		if (!tick)
		{
			return false;
		}
		int now = 1;
		for (Object m : markers())
		{
			now = now * 31 + ((boolean) get(shown, m) ? 1 : 0);
			now = now * 31 + call(getWorldPoint, m).hashCode();
			now = now * 31 + (int) get(npcId, m);
			now = now * 31 + Objects.hashCode(get(attackType, m));
			for (Kind k : new Kind[]{retreat, aggression, most, wander, spawn})
			{
				now = now * 31 + (k.on(m) ? k.radius(m) * 31 + k.colour(m) : 0);
			}
		}
		final boolean other = now != state;
		state = now;
		return other;
	}

	private boolean melee(Object marker)
	{
		final Object type = get(attackType, marker);
		return type instanceof Enum<?> && "MELEE".equals(((Enum<?>) type).name());
	}

	@Override
	void still(Layer to, float scale)
	{
		still(to.view(), (west, south, size, cut, argb) -> square(to, west, south, size, cut, argb, width * scale));
	}

	@Override
	void moving(Layer to, float scale)
	{
		moving(to.view(), (west, south, size, cut, argb) -> square(to, west, south, size, cut, argb, width * scale));
	}

	@Override
	String mapOverlay()
	{
		return "com.radiusmarkers.RadiusMarkerMinimapOverlay";
	}

	@Override
	void stillOnMap(MapMarks to, WorldView view)
	{
		if (onMap)
		{
			still(view, to::square);
		}
	}

	@Override
	void onMap(MapPainter to)
	{
		if (onMap)
		{
			final WorldView view = client.getTopLevelWorldView();
			to.on(view);
			moving(view, to::square);
		}
	}

	private void still(WorldView wv, Squares to)
	{
		if (!wv.isTopLevel())
		{
			return;
		}
		for (Object m : markers())
		{
			if (!(boolean) get(shown, m))
			{
				continue;
			}
			for (Object o : (Collection<?>) call(getInstanceWorldPoints, from, call(getWorldPoint, m)))
			{
				final WorldPoint p = (WorldPoint) o;
				if (p.getPlane() != wv.getPlane())
				{
					continue;
				}
				square(to, wv, p, m, retreat, 1, false);
				if (aggression.on(m))
				{
					final NPCComposition c = client.getNpcDefinition((int) get(npcId, m));
					square(to, wv, p, m, aggression, c == null ? 1 : c.getSize(), melee(m));
				}
				square(to, wv, p, m, most, 1, false);
				square(to, wv, p, m, wander, 1, false);
				square(to, wv, p, m, spawn, 1, false);
			}
		}
	}

	private void moving(WorldView wv, Squares to)
	{
		if (!wv.isTopLevel() || !interaction.included && !hunt.included && !attack.included)
		{
			return;
		}
		final Collection<?> all = markers();
		if (all.isEmpty())
		{
			return;
		}
		for (Object m : all)
		{
			if (!(boolean) get(shown, m))
			{
				continue;
			}
			final boolean doInter = interaction.on(m), doHunt = hunt.on(m), doAttack = attack.on(m);
			if (!doInter && !doHunt && !doAttack)
			{
				continue;
			}
			final int id = (int) get(npcId, m);
			final boolean cut = doAttack && melee(m);
			for (NPC npc : wv.npcs())
			{
				if (npc.getId() != id || (boolean) call(exclude, from, npc))
				{
					continue;
				}
				final WorldPoint p = npc.getWorldLocation();
				final NPCComposition comp = npc.getComposition();
				if (comp == null)
				{
					continue;
				}
				final int size = comp.getSize();
				if (doInter)
				{
					square(to, wv, p, m, interaction, size, false);
				}
				if (doHunt)
				{
					square(to, wv, p, m, hunt, 1, false);
				}
				if (doAttack)
				{
					square(to, wv, p, m, attack, size, cut);
				}
			}
		}
	}

	/** Around the tiles within a radius of an NPC whose south-west tile is at p; without the corner tiles if cut. */
	private static void square(Squares to, WorldView wv, WorldPoint p, Object marker, Kind kind, int size, boolean cut)
	{
		final LocalPoint at = kind.on(marker) ? LocalPoint.fromWorld(wv, p) : null;
		if (at != null)
		{
			final int r = kind.radius(marker);
			// The corner tiles are out of reach of a melee attack
			to.add(at.getSceneX() - r, at.getSceneY() - r, 2 * r + size, cut && r > 0, kind.colour(marker));
		}
	}

	private void square(Layer to, int west, int south, int side, boolean cut, int argb, float width)
	{
		if (cornerX.length < side * 4)
		{
			cornerX = new int[side * 4];
			cornerY = new int[side * 4];
		}
		final int east = west + side, north = south + side;
		int n = 0;
		for (int i = 0; i < side; i++, n++)
		{
			cornerX[n] = west + i;
			cornerY[n] = south;
		}
		for (int i = 0; i < side; i++, n++)
		{
			cornerX[n] = east;
			cornerY[n] = south + i;
		}
		for (int i = 0; i < side; i++, n++)
		{
			cornerX[n] = east - i;
			cornerY[n] = north;
		}
		for (int i = 0; i < side; i++, n++)
		{
			cornerX[n] = west;
			cornerY[n] = north - i;
		}
		if (cut)
		{
			cornerX[0]++;
			cornerY[0]++;
			cornerX[side]--;
			cornerY[side]++;
			cornerX[2 * side]--;
			cornerY[2 * side]--;
			cornerX[3 * side]++;
			cornerY[3 * side]--;
		}
		to.around(to.view().getPlane(), cornerX, cornerY, n, argb, width);
	}
}
