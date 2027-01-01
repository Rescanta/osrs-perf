package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.Model;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Player;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.game.NpcUtil;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.util.Text;
import net.runelite.client.util.WildcardMatcher;

/**
 * What the hub plugin Better NPC Highlight draws in the scene: four kinds of tiles under NPCs, hulls, areas, outlines,
 * clickboxes, names and where dead ones come back. It still decides which NPCs and colours.
 */
final class NpcMarks extends Takeover
{
	/** One of its kinds of highlights, with its settings. */
	private static final class Kind
	{
		/** As in the names of its settings, and in its enum for slayer tasks. */
		private final String name, mode;
		/** Where the NPC is on its way there, or the tiles it is really on. */
		private final boolean really;
		/** All its tiles, or the south-west one. */
		private final boolean whole;
		private Field of;
		private boolean on, rave, task;
		private int raveSpeed;
		private float width;
		private Layer.Style style = Layer.Style.WHOLE;

		private Kind(String name, String mode, boolean really, boolean whole)
		{
			this.name = name;
			this.mode = mode;
			this.really = really;
			this.whole = whole;
		}
	}

	private final Kind[] kinds = {
		new Kind("tile", "TILE", false, true),
		new Kind("trueTile", "TRUE_TILE", true, true),
		new Kind("swTile", "SW_TILE", false, false),
		new Kind("swTrueTile", "SW_TRUE_TILE", true, false)
	};

	private final Kind hull = new Kind("hull", "HULL", false, true), area = new Kind("area", "AREA", false, true),
		outline = new Kind("outline", "OUTLINE", false, true), clickbox = new Kind("clickbox", "CLICKBOX", false, true);
	private float feather;

	private final Client client;
	private final NpcUtil npcUtil;

	private Object container, colors, config;
	private Class<?> configType;
	private Method getNpcList, usesTask, resolveColor;
	private Field npc, ignoreDead, highlight, color, fill;
	private boolean ignoreDeadNpcs, pets, slayer;
	private Color taskColor, taskFill;
	private int distance;
	/** Something we do not draw is on, so the overlay stays, and names with it. */
	private boolean theirs;
	private Letters.Behind behind;

	private Method getNames, specificColor;
	/** For names already seen, what to write above the NPC: nothing for most. */
	private final Map<String, String> names = new HashMap<>();
	private final Map<String, String> cleanNames = new HashMap<>();
	private int namesHash = Integer.MIN_VALUE;

	private Object respawns;
	private Method getDead, getPlaces, getSize, getDied, getTime, getLastTick;
	private boolean timers, seconds;
	private int timerLine, timerFill, timerText;
	private float timerWidth;
	private boolean dots, namesOnMap;

	NpcMarks(Client client, NpcUtil npcUtil)
	{
		super("com.betternpchighlight.BetterNpcHighlightPlugin", "com.betternpchighlight.overlays.BetterNpcHighlightOverlay", "BetterNpcHighlight");
		this.client = client;
		this.npcUtil = npcUtil;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.npcHighlight();
	}

	@Override
	Set<String> muted()
	{
		return theirs ? Set.of("tileHighlight", "trueTileHighlight", "swTileHighlight", "swTrueTileHighlight", "hullHighlight",
			"areaHighlight", "outlineHighlight", "clickboxHighlight", "taskHighlightStyle", "respawnTimer") : null;
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final ClassLoader loader = from.getClass().getClassLoader();
		container = part(from, Class.forName("com.betternpchighlight.data.NameAndIdContainer", false, loader));
		colors = part(part(from, Class.forName(overlay, false, loader)), Class.forName("com.betternpchighlight.managers.ColorManager", false, loader));
		configType = Class.forName("com.betternpchighlight.BetterNpcHighlightConfig", false, loader);
		config = part(from, configType);
		final Class<?> info = Class.forName("com.betternpchighlight.data.NPCInfo", false, loader);
		final Class<?> look = Class.forName("com.betternpchighlight.data.HighlightColor", false, loader);
		getNpcList = method(container.getClass(), "getNpcList");
		usesTask = method(colors.getClass(), "shouldUseSlayerHighlight", info);
		resolveColor = method(colors.getClass(), "resolveColor", boolean.class, Color.class, Color.class, boolean.class, int.class);
		getNames = method(container.getClass(), "getNamesToDisplay");
		specificColor = method(colors.getClass(), "getSpecificColor", info);
		respawns = part(from, Class.forName("com.betternpchighlight.managers.RespawnManager", false, loader));
		getDead = method(respawns.getClass(), "getDeadNpcsToDisplay");
		getLastTick = method(respawns.getClass(), "getLastTickUpdate");
		final Class<?> dead = Class.forName("com.betternpchighlight.data.MemorizedNpc", false, loader);
		getPlaces = method(dead, "getPossibleRespawnLocations");
		getSize = method(dead, "getNpcSize");
		getDied = method(dead, "getDiedOnTick");
		getTime = method(dead, "getRespawnTime");
		npc = field(info, "npc");
		ignoreDead = field(info, "ignoreDead");
		highlight = field(look, "isHighlight");
		color = field(look, "color");
		fill = field(look, "fill");
		for (Kind k : kinds)
		{
			k.of = field(info, k.name);
		}
		hull.of = field(info, hull.name);
		area.of = field(info, area.name);
		outline.of = field(info, outline.name);
		clickbox.of = field(info, clickbox.name);
	}

	@Override
	void stop()
	{
		container = colors = config = respawns = null;
		namesHash = Integer.MIN_VALUE;
		names.clear();
		cleanNames.clear();
	}

	private Object setting(String name)
	{
		try
		{
			return call(configType.getMethod(name), config);
		}
		catch (NoSuchMethodException e)
		{
			throw new IllegalStateException(e);
		}
	}

	@Override
	void settings()
	{
		ignoreDeadNpcs = (boolean) setting("ignoreDeadNpcs");
		pets = (boolean) setting("highlightPets");
		slayer = (boolean) setting("slayerHighlight");
		taskColor = (Color) setting("taskColor");
		taskFill = (Color) setting("taskFillColor");
		final Object far = setting("renderDistance");
		try
		{
			distance = (int) call(method(far.getClass(), "getDistance"), far);
		}
		catch (NoSuchMethodException e)
		{
			throw new IllegalStateException(e);
		}
		for (Kind k : kinds)
		{
			settings(k);
			k.width = (float) (double) setting(k.name + "Width");
			final String style = ((Enum<?>) setting(k.name + "Lines")).name();
			k.style = style.equals("DASH") ? Layer.Style.DASHES : style.equals("CORNER") ? Layer.Style.CORNERS : Layer.Style.WHOLE;
		}
		settings(hull);
		hull.width = (float) (double) setting("hullWidth");
		settings(area);
		settings(outline);
		outline.width = (int) setting("outlineWidth");
		feather = (int) setting("outlineFeather");

		settings(clickbox);
		theirs = (boolean) setting("drawBeneath") || (boolean) setting("debugNPC");
		final String behindName = ((Enum<?>) setting("fontBackground")).name();
		behind = behindName.equals("OUTLINE") ? Letters.Behind.OUTLINE
			: behindName.equals("SHADOW") ? Letters.Behind.LONG_SHADOW : Letters.Behind.SHADOW;
		namesHash = Integer.MIN_VALUE;
		final String map = ((Enum<?>) setting("npcMinimapMode")).name();
		dots = map.equals("DOT") || map.equals("BOTH");
		namesOnMap = map.equals("NAME") || map.equals("BOTH");
		final String timer = ((Enum<?>) setting("respawnTimer")).name();
		timers = !timer.equals("OFF");
		seconds = timer.equals("SECONDS");
		timerLine = argb((Color) setting("respawnOutlineColor"));
		timerFill = argb((Color) setting("respawnFillColor"));
		timerText = argb((Color) setting("respawnTimerColor"));
		timerWidth = ((Number) setting("respawnTileWidth")).floatValue();
	}

	private void settings(Kind k)
	{
		k.on = (boolean) setting(k.name + "Highlight");
		k.rave = (boolean) setting(k.name + "Rave");
		k.raveSpeed = (int) setting(k.name + "RaveSpeed");
		k.task = false;
		for (Object mode : (Collection<?>) setting("taskHighlightStyle"))
		{
			k.task |= ((Enum<?>) mode).name().equals(k.mode);
		}
	}

	private boolean wanted(Kind kind, Object info, boolean task)
	{
		return task ? kind.task : kind.on && (boolean) get(highlight, get(kind.of, info));
	}

	@Override
	void outlines(Outlines to, float scale)
	{
		final List<?> infos = (List<?>) call(getNpcList, container);
		for (int i = 0; i < infos.size(); i++)
		{
			final Object info = infos.get(i);
			final boolean task = slayer && (boolean) call(usesTask, colors, info);
			final boolean hulled = wanted(hull, info, task), filled = wanted(area, info, task), outlined = wanted(outline, info, task),
				clicked = wanted(clickbox, info, task);
			if (!hulled && !filled && !outlined && !clicked)
			{
				continue;
			}
			final NPC n = (NPC) get(npc, info);
			final NPCComposition composition = n.getTransformedComposition();
			if (composition == null || n.getWorldView() != to.view() || !shown(n, composition, info))
			{
				continue;
			}
			if (hulled || filled)
			{
				final Object of = get((hulled ? hull : area).of, info);
				final boolean hasFill = task ? taskFill != null : get(fill, of) != null;
				int inside = colorArgb(hulled ? hull : area, of, true, task);
				if (!hulled)
				{
					// The plugin's own rules: an area without a fill has the colour of its line, and one that cannot be seen shows a little
					final boolean hasLine = task ? taskColor != null : get(color, of) != null;
					if (!hasFill)
					{
						inside = colorArgb(area, of, false, task);
					}
					if ((hasFill || hasLine) && (inside >>> 24) == 0)
					{
						inside = inside & 0xFFFFFF | 50 << 24;
					}
				}
				to.character(n).hull(hulled ? colorArgb(hull, of, false, task) : 0, inside, hulled ? hull.width * scale : 0);
			}
			if (outlined)
			{
				to.character(n).outline(colorArgb(outline, get(outline.of, info), false, task), outline.width * scale, feather);
			}
			if (clicked)
			{
				final Object of = get(clickbox.of, info);
				final int line = colorArgb(clickbox, of, false, task);
				final int inside = colorArgb(clickbox, of, true, task);
				// The plugin's own: one pixel wide, and darker with the mouse on it
				to.character(n).clickbox(line, inside, scale, line == 0 ? 0 : darker(line), inside);
			}
		}
	}

	private int colorArgb(Kind kind, Object look, boolean inside, boolean task)
	{
		final Color ofTask = inside ? taskFill : taskColor, set = task ? ofTask : (Color) get(inside ? fill : color, look);
		if (set == null)
		{
			return 0;
		}
		if (!task && !kind.rave)
		{
			return set.getRGB();
		}
		final Color now = (Color) call(resolveColor, colors, task, ofTask, set, kind.rave, kind.raveSpeed);
		return now == null ? set.getRGB() : now.getRGB() & 0xFFFFFF | set.getRGB() & 0xFF000000;
	}

	/** Matches java.awt.Color.darker() (factor 0.7) without allocating a Color object. */
	private static int darker(int argb)
	{
		final int r = (int) ((argb >> 16 & 255) * 0.7);
		final int g = (int) ((argb >> 8 & 255) * 0.7);
		final int b = (int) ((argb & 255) * 0.7);
		return argb & 0xFF000000 | r << 16 | g << 8 | b;
	}

	@Override
	void moving(Layer to, float scale)
	{
		final List<?> infos = (List<?>) call(getNpcList, container), names = (List<?>) call(getNames, container);
		final boolean named = !theirs && !names.isEmpty();
		if (named)
		{
			// NameAndIdContainer mutates its list in place, so check contents rather than list identity
			int h = names.size();
			for (int i = 0; i < names.size(); i++)
			{
				final Object p = names.get(i);
				h = h * 31 + (p == null ? 0 : p.hashCode());
			}
			if (h != namesHash)
			{
				namesHash = h;
				this.names.clear();
			}
		}
		for (int i = 0; i < infos.size(); i++)
		{
			final Object info = infos.get(i);
			final boolean task = slayer && (boolean) call(usesTask, colors, info);
			int wanted = 0;
			for (int k = 0; k < kinds.length; k++)
			{
				if (wanted(kinds[k], info, task))
				{
					wanted |= 1 << k;
				}
			}
			if (wanted == 0 && !named)
			{
				continue;
			}
			final NPC n = (NPC) get(npc, info);
			final String name = named ? name(n.getName(), names) : "";
			if (wanted == 0 && name.isEmpty())
			{
				continue;
			}
			final NPCComposition composition = n.getTransformedComposition();
			if (composition == null || n.getWorldView() != to.view() || !shown(n, composition, info))
			{
				continue;
			}
			final int size = composition.getSize();
			for (int k = 0; k < kinds.length; k++)
			{
				if ((wanted & 1 << k) != 0)
				{
					final Kind kind = kinds[k];
					final Object look = get(kind.of, info);
					tile(to, n, size, kind.really, kind.whole, colorArgb(kind, look, false, task), colorArgb(kind, look, true, task),
						kind.width * scale, kind.style);
				}
			}
			final Color color = name.isEmpty() ? null : (Color) call(specificColor, colors, info);
			if (color != null)
			{
				above(to, n, name, argb(color), behind);
			}
		}
		if (timers && to.view().isTopLevel())
		{
			for (Object dead : ((Map<?, ?>) call(getDead, respawns)).values())
			{
				timer(to, dead, scale);
			}
		}
	}

	@Override
	String mapOverlay()
	{
		return "com.betternpchighlight.overlays.BetterNpcMinimapOverlay";
	}

	@Override
	void onMap(MapPainter to)
	{
		if (!dots && !namesOnMap)
		{
			return;
		}
		final List<?> infos = (List<?>) call(getNpcList, container);
		for (int i = 0; i < infos.size(); i++)
		{
			final Object info = infos.get(i);
			final NPC n = (NPC) get(npc, info);
			final Color color = n.getName() == null ? null : (Color) call(specificColor, colors, info);
			final NPCComposition composition = color == null ? null : n.getTransformedComposition();
			if (composition == null || !composition.isInteractible())
			{
				continue;
			}
			if (dots)
			{
				to.dot(n.getLocalLocation(), color.getRGB());
			}
			if (namesOnMap)
			{
				if (cleanNames.size() > 1000)
				{
					cleanNames.clear();
				}
				to.text(n.getLocalLocation(), cleanNames.computeIfAbsent(n.getName(), Text::removeTags), color.getRGB());
			}
		}
	}

	/** What to write above NPCs of this name, empty for nothing. */
	private String name(String of, List<?> wanted)
	{
		if (of == null)
		{
			return "";
		}
		String known = names.get(of);
		if (known == null)
		{
			known = "";
			for (Object pattern : wanted)
			{
				if (WildcardMatcher.matches((String) pattern, of.toLowerCase()))
				{
					known = Text.removeTags(of);
					break;
				}
			}
			names.put(of, known);
		}
		return known;
	}

	/** The tiles a dead NPC comes back on, and when. */
	private void timer(Layer to, Object dead, float scale)
	{
		final List<?> places = (List<?>) call(getPlaces, dead);
		final WorldPoint place = places.isEmpty() ? null : (WorldPoint) places.get(0);
		final LocalPoint at = place == null ? null : LocalPoint.fromWorld(to.view(), place.getX(), place.getY());
		if (at == null)
		{
			return;
		}
		// Its own floor: from a roof the plugin draws it as high as the roof
		final int size = (int) call(getSize, dead), plane = place.getPlane();
		final int x = at.getX() + (size - 1) * 64, y = at.getY() + (size - 1) * 64;
		to.area(plane, x, y, size, timerLine, timerFill, timerWidth * scale, Layer.Style.WHOLE);
		final int ticks = (int) call(getDied, dead) + (int) call(getTime, dead) - client.getTickCount();
		String text = String.valueOf(Math.max(0, ticks));
		if (seconds)
		{
			final long since = System.currentTimeMillis() - ((Instant) call(getLastTick, respawns)).toEpochMilli();
			final long tenths = Math.max(0, ticks * Constants.GAME_TICK_LENGTH - since) / 100;
			text = tenths / 10 + "." + tenths % 10;
		}
		to.digits(plane, x, y, 0, text, timerText, behind, -to.width(text) / 2, 0);
	}

	/** As the overlay decides it. */
	private boolean shown(NPC n, NPCComposition composition, Object info)
	{
		if (composition.isFollower())
		{
			if (!pets)
			{
				return false;
			}
		}
		else if (ignoreDeadNpcs && (n.isDead() || npcUtil.isDying(n)) && !(boolean) get(ignoreDead, info))
		{
			return false;
		}
		final String name = n.getName();
		if ((name == null || name.isEmpty() || name.equals("null")) && invisible(Outlines.modelOf(n)))
		{
			return false;
		}
		final Player player = client.getLocalPlayer();
		return distance == 0 || player == null || n.getWorldArea().distanceTo(player.getWorldArea()) - 1 <= distance;
	}

	private static boolean invisible(Model model)
	{
		if (model == null)
		{
			return true;
		}
		for (int value : model.getFaceColors3())
		{
			if (value != -1)
			{
				return false;
			}
		}
		return true;
	}

	private static int argb(Color c)
	{
		return c == null ? 0 : c.getRGB();
	}
}
