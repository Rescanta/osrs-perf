package com.rescanta.gpumarkers;

import com.google.common.collect.Multimap;
import java.awt.Color;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.Plugin;

/**
 * The tiles of the hub plugin Tile Packs. In the version after 3f3f87c each pack can have settings of its own; a tile
 * then carries them, and null stands for the setting of the plugin.
 */
final class PackTiles extends Takeover
{
	/** Settings of the plugin that a tile may override, and the tile's getters for them; null in the older version. */
	private static final String[] NAMES = {"overrideColorActive", "showLabels", "borderWidth", "fillOpacity", "overrideOpacityMode", "overrideOpacity",
		"drawTilesOnMinimmap"};
	private static final int RECOLOR = 0, LABEL = 1, WIDTH = 2, FILL = 3, OPACITY_MODE = 4, OPACITY = 5, MINIMAP = 6;

	private Object manager, config, state;
	private Class<?> configType;
	private Method getPoints, point, color, label, defaultColor;
	private final Method[] own = new Method[NAMES.length];
	private final Object[] settings = new Object[NAMES.length];
	private Color plain;

	PackTiles()
	{
		super("com.tilepacks.TilePacksPlugin", "com.tilepacks.ui.overlay.GroundMarkerOverlay", "tilepacks");
	}

	@Override
	boolean draws(String name)
	{
		return super.draws(name) || name.equals("com.tilepacks.overlay.GroundMarkerOverlay");
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.tilePacks();
	}

	private static Method maybe(Class<?> c, String name)
	{
		try
		{
			return method(c, name);
		}
		catch (NoSuchMethodException e)
		{
			return null;
		}
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Class<?> marker = Class.forName("com.tilepacks.data.ColorTileMarker", false, from.getClass().getClassLoader());
		configType = field(from.getClass(), "config").getType();
		config = get(field(from.getClass(), "config"), from);
		manager = get(field(from.getClass(), "pointManager"), from);
		getPoints = method(manager.getClass(), "getPoints");
		point = method(marker, "getWorldPoint");
		color = method(marker, "getColor");
		label = method(marker, "getLabel");
		defaultColor = maybe(marker, "getDefaultColor");
		for (int i = 0; i < NAMES.length; i++)
		{
			own[i] = maybe(marker, "get" + Character.toUpperCase(NAMES[i].charAt(0)) + NAMES[i].substring(1));
		}
	}

	@Override
	void stop()
	{
		manager = config = state = null;
	}

	@Override
	void settings()
	{
		try
		{
			for (int i = 0; i < NAMES.length; i++)
			{
				settings[i] = call(configType.getMethod(NAMES[i]), config);
			}
			plain = (Color) call(configType.getMethod("overrideColor"), config);
		}
		catch (NoSuchMethodException e)
		{
			throw new IllegalStateException(e);
		}
	}

	private Object of(Object marker, int which)
	{
		final Object mine = own[which] == null ? null : call(own[which], marker);
		return mine == null ? settings[which] : mine;
	}

	@SuppressWarnings("unchecked")
	private Multimap<WorldView, ?> points()
	{
		return (Multimap<WorldView, ?>) call(getPoints, manager);
	}

	/** It makes a new list with every change. */
	@Override
	boolean changed(boolean tick)
	{
		final Object now = points();
		final boolean other = now != state;
		state = now;
		return other;
	}

	@Override
	void still(Layer to, float scale)
	{
		final WorldView wv = to.view();
		final List<Mark> marks = new ArrayList<>();
		for (Object m : points().get(wv))
		{
			final WorldPoint p = (WorldPoint) call(point, m);
			final LocalPoint l = p.getPlane() == wv.getPlane() ? LocalPoint.fromWorld(wv, p) : null;
			if (l == null)
			{
				continue;
			}
			final Color c = color(m);
			marks.add(new Mark(l.getSceneX(), l.getSceneY(), p.getPlane(), c.getRGB() & 0xFFFFFF | opacity(m, c.getAlpha()) << 24,
				clamp((int) of(m, FILL)) << 24, (float) Math.max(0, (double) of(m, WIDTH)) * scale));
			if ((boolean) of(m, LABEL))
			{
				to.label(p.getPlane(), l.getX(), l.getY(), (String) call(label, m), c.getRGB());
			}
		}
		to.tiles(marks);
	}

	private Color color(Object marker)
	{
		final Color packs = defaultColor == null ? null : (Color) call(defaultColor, marker), its = (Color) call(color, marker);
		return (boolean) of(marker, RECOLOR) || its == null ? packs == null ? plain : packs : its;
	}

	@Override
	String mapOverlay()
	{
		return "com.tilepacks.ui.overlay.GroundMarkerMinimapOverlay";
	}

	@Override
	boolean drawsMap(String name)
	{
		return super.drawsMap(name) || name.equals("com.tilepacks.overlay.GroundMarkerMinimapOverlay");
	}

	@Override
	boolean hasMapOverlay(ClassLoader loader)
	{
		if (super.hasMapOverlay(loader))
		{
			return true;
		}
		try
		{
			Class.forName("com.tilepacks.overlay.GroundMarkerMinimapOverlay", false, loader);
			return true;
		}
		catch (ClassNotFoundException e)
		{
			return false;
		}
	}

	@Override
	void stillOnMap(MapMarks to, WorldView wv)
	{
		for (Object m : points().get(wv))
		{
			final WorldPoint p = (WorldPoint) call(point, m);
			final LocalPoint l = p.getPlane() == wv.getPlane() && (boolean) of(m, MINIMAP) ? LocalPoint.fromWorld(wv, p) : null;
			if (l != null)
			{
				to.tile(l.getSceneX(), l.getSceneY(), Mark.ALL, color(m).getRGB());
			}
		}
	}

	private int opacity(Object marker, int alpha)
	{
		final String mode = ((Enum<?>) of(marker, OPACITY_MODE)).name();
		if (mode.equals("OFF"))
		{
			return alpha;
		}
		final int set = clamp(Math.round((int) of(marker, OPACITY) * 255f / 100f));
		return mode.equals("CAP") ? Math.min(alpha, set) : set;
	}

	private static int clamp(int alpha)
	{
		return Math.max(0, Math.min(255, alpha));
	}
}
