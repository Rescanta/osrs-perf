package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Perspective;
import net.runelite.api.gameval.NpcID;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.ui.overlay.Overlay;

/** What the hub plugin Demonic Larva Tracker puts on larvae. Which larvae and colours is up to it. */
final class LarvaMarks extends Takeover
{
	private static final String[] KINDS = {"Base", "Range", "Magic", "Melee"};
	/** As the plugin has it. */
	private static final int BURNING_WIDTH = 2;

	private final Client client;
	private Map<?, ?> larvae = Map.of();
	private Object config;
	private Class<?> configType;
	private Method isDead, isBurning;
	private Object tracker;
	private Field enabled;

	private boolean outline, tileLine, tileFill, hullLine, hullFill, reallyThere, hideOnDeath, hideDead, showBurning, boxLine, boxFill, boxMouse, names, onMap;
	private float outlineWidth, feather, tileWidth, hullWidth, boxWidth;
	private int burning;
	private final int[] outlines = new int[4], tileLines = new int[4], tileFills = new int[4], hullLines = new int[4], hullFills = new int[4],
		boxLines = new int[4], boxFills = new int[4], nameColors = new int[4];
	private final String[] nameLabels = new String[4];

	LarvaMarks(Client client)
	{
		super("com.demoniclarvatracker.DemonicLarvaTrackerPlugin", "com.demoniclarvatracker.SceneOverlay", "demoniclarvatracker");
		this.client = client;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.larvae();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final ClassLoader loader = from.getClass().getClassLoader();
		configType = Class.forName("com.demoniclarvatracker.DemonicLarvaTrackerConfig", false, loader);
		config = part(from, configType);
		final Class<?> larva = Class.forName("com.demoniclarvatracker.Larva", false, loader);
		isDead = method(larva, "isDead");
		isBurning = method(larva, "isBurning");
		// Live: the plugin adds to this one
		larvae = (Map<?, ?>) get(field(from.getClass(), "larvae"), from);
		enabled = field(from.getClass(), "enabled");
		tracker = from;
	}

	/** Only in and around the Doom of Mokhaiotl. */
	@Override
	boolean overlayThere(Overlay overlay)
	{
		return tracker != null && (boolean) get(enabled, tracker);
	}

	@Override
	void stop()
	{
		larvae = Map.of();
		config = tracker = null;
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

	private boolean on(String name)
	{
		return (boolean) setting(name);
	}

	private void colors(int[] to, String name)
	{
		for (int i = 0; i < KINDS.length; i++)
		{
			to[i] = ((Color) setting(name + KINDS[i])).getRGB();
		}
	}

	@Override
	void settings()
	{
		outline = on("highlightOutline");
		tileLine = on("highlightTileOutline");
		tileFill = on("highlightTileFill");
		hullLine = on("highlightHullOutline");
		hullFill = on("highlightHullFill");
		hideOnDeath = on("hideHighlightOnDeath");
		hideDead = on("hideDeadLarva");
		showBurning = hideDead && on("scorchingBowSpecKills");
		reallyThere = ((Enum<?>) setting("highlightTileMode")).name().equals("TRUE_TILE");
		outlineWidth = (int) setting("highlightOutlineWidth");
		feather = (int) setting("highlightOutlineFeather");
		tileWidth = (float) (double) setting("highlightTileOutlineWidth");
		hullWidth = (float) (double) setting("highlightHullWidth");
		burning = ((Color) setting("colorOutlineBurning")).getRGB();
		colors(outlines, "colorOutline");
		colors(tileLines, "colorTileOutline");
		colors(tileFills, "colorTileFill");
		colors(hullLines, "colorHullOutline");
		colors(hullFills, "colorHullFill");
		boxLine = on("highlightClickBoxOutline");
		boxFill = on("highlightClickBoxFill");
		boxMouse = on("highlightClickboxMouseover");
		boxWidth = (float) (double) setting("highlightClickBoxWidth");
		colors(boxLines, "colorClickBoxOutline");
		colors(boxFills, "colorClickBoxFill");
		names = on("highlightNameLabel");
		onMap = on("highlightMinimap");
		colors(nameColors, "colorMenu");
		for (int i = 1; i < KINDS.length; i++)
		{
			nameLabels[i] = (String) setting("nameLabel" + KINDS[i]);
		}
	}

	private static int kind(NPC npc)
	{
		switch (npc.getId())
		{
			case NpcID.DOM_DEMONIC_ENERGY:
				return 0;
			case NpcID.DOM_DEMONIC_ENERGY_RANGE:
			case NpcID.DOM_DEMONIC_ENERGY_GIANT_RANGE:
				return 1;
			case NpcID.DOM_DEMONIC_ENERGY_MAGE:
			case NpcID.DOM_DEMONIC_ENERGY_GIANT_MAGE:
				return 2;
			case NpcID.DOM_DEMONIC_ENERGY_MELEE:
				return 3;
			default:
				return -1;
		}
	}

	/** As the plugin does it. */
	private static int darker(int argb, double factor)
	{
		return argb & 0xFF000000 | (int) ((argb >> 16 & 255) * factor) << 16 | (int) ((argb >> 8 & 255) * factor) << 8 | (int) ((argb & 255) * factor);
	}

	private boolean burns(Object larva)
	{
		return showBurning && (boolean) call(isBurning, larva) && (boolean) call(isDead, larva);
	}

	private boolean over(NPC npc, Object larva)
	{
		return hideOnDeath && (npc.isDead() || hideDead && (boolean) call(isDead, larva));
	}

	@Override
	void outlines(Outlines to, float scale)
	{
		for (Map.Entry<?, ?> e : larvae.entrySet())
		{
			final NPC npc = (NPC) e.getKey();
			if (npc.getWorldView() != to.view())
			{
				continue;
			}
			if (burns(e.getValue()))
			{
				// The game does not draw this one, the outline shows where it is
				if (!npc.isDead())
				{
					final int height = Perspective.getFootprintTileHeight(client, npc.getLocalLocation(), to.view().getPlane(), npc.getFootprintSize());
					to.hidden(npc, height, new Outlines.Look().outline(burning, BURNING_WIDTH * scale, 0));
				}
				continue;
			}
			final int kind = kind(npc);
			if (kind < 0 || over(npc, e.getValue()))
			{
				continue;
			}
			if (outline)
			{
				to.character(npc).outline(outlines[kind], outlineWidth * scale, feather);
			}
			if (hullLine || hullFill)
			{
				to.character(npc).hull(hullLine ? hullLines[kind] : 0, hullFill ? hullFills[kind] : 0, hullLine ? hullWidth * scale : 0);
			}
			if (boxLine || boxFill)
			{
				final int line = boxLine ? boxLines[kind] : 0, fill = boxFill ? boxFills[kind] : 0;
				to.character(npc).clickbox(line, fill, boxWidth * scale, boxMouse ? darker(line, 0.7) : line, boxMouse ? darker(fill, 0.5) : fill);
			}
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		if (!tileLine && !tileFill && !names)
		{
			return;
		}
		for (Map.Entry<?, ?> e : larvae.entrySet())
		{
			final NPC npc = (NPC) e.getKey();
			final int kind = kind(npc);
			final NPCComposition composition = npc.getTransformedComposition();
			if (kind < 0 || composition == null || npc.getWorldView() != to.view() || burns(e.getValue()) || over(npc, e.getValue()))
			{
				continue;
			}
			if (tileLine || tileFill)
			{
				tile(to, npc, composition.getSize(), reallyThere, true, tileLine ? tileLines[kind] : 0, tileFill ? tileFills[kind] : 0,
					tileWidth * scale, Layer.Style.WHOLE);
			}
			if (names && nameLabels[kind] != null && !nameLabels[kind].isBlank())
			{
				above(to, npc, nameLabels[kind], nameColors[kind], Letters.Behind.LONG_SHADOW);
			}
		}
	}

	@Override
	String mapOverlay()
	{
		return "com.demoniclarvatracker.WidgetOverlay";
	}

	@Override
	void onMap(MapPainter to)
	{
		if (!onMap)
		{
			return;
		}
		for (Map.Entry<?, ?> e : larvae.entrySet())
		{
			final NPC npc = (NPC) e.getKey();
			final int kind = kind(npc);
			if (kind >= 0 && !npc.isDead() && !(hideDead && (boolean) call(isDead, e.getValue())))
			{
				to.dot(npc.getLocalLocation(), nameColors[kind]);
			}
		}
	}
}
