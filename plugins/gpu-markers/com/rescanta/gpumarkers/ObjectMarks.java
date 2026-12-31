package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.ObjectComposition;
import net.runelite.api.TileObject;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.objectindicators.ObjectIndicatorsConfig;
import net.runelite.client.plugins.objectindicators.ObjectIndicatorsPlugin;

/** RuneLite's Object Markers: hull, outline, clickbox and tile. */
final class ObjectMarks extends Takeover
{
	private static final int HULL = 1, OUTLINE = 2, CLICKBOX = 4, TILE = 8;

	private final Client client;
	private final ObjectIndicatorsConfig config;
	private Collection<?> objects = List.of();
	private Method getObject, getComposition, getName, getBorder, getFill, getFlags;
	private int flags, plain;
	private float width, feather;

	ObjectMarks(Client client, ObjectIndicatorsConfig config)
	{
		super(ObjectIndicatorsPlugin.class.getName(), "net.runelite.client.plugins.objectindicators.ObjectIndicatorsOverlay", "objectindicators");
		this.client = client;
		this.config = config;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.objectMarkers();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Class<?> marked = Class.forName("net.runelite.client.plugins.objectindicators.ColorTileObject");
		getObject = method(marked, "getTileObject");
		getComposition = method(marked, "getComposition");
		getName = method(marked, "getName");
		getBorder = method(marked, "getBorderColor");
		getFill = method(marked, "getFillColor");
		getFlags = method(marked, "getHighlightFlags");
		// Live: the plugin adds to this one
		objects = (Collection<?>) get(field(from.getClass(), "objects"), from);
	}

	@Override
	void stop()
	{
		objects = List.of();
	}

	@Override
	void settings()
	{
		flags = (config.highlightHull() ? HULL : 0) | (config.highlightOutline() ? OUTLINE : 0)
			| (config.highlightClickbox() ? CLICKBOX : 0) | (config.highlightTile() ? TILE : 0);
		plain = config.markerColor().getRGB();
		width = (float) config.borderWidth();
		feather = config.outlineFeather();
	}

	private int flags(Object marked)
	{
		final int own = (byte) call(getFlags, marked);
		return own == 0 ? flags : own;
	}

	/** An object marked before there were colours has none. */
	private int line(Object marked)
	{
		final Color c = (Color) call(getBorder, marked);
		return c == null ? plain : c.getRGB();
	}

	private int fill(Object marked, int otherwise)
	{
		final Color c = (Color) call(getFill, marked);
		return c == null ? otherwise : c.getRGB();
	}

	private static int faint(int argb)
	{
		return argb & 0xFFFFFF | (argb >>> 24) / 12 << 24;
	}

	/** The object, if it is there and still what was marked. View: null for any. */
	private TileObject shown(Object marked, WorldView view)
	{
		final TileObject object = (TileObject) call(getObject, marked);
		final WorldView wv = object.getWorldView();
		if (wv == null || view != null && wv != view || object.getPlane() != wv.getPlane())
		{
			return null;
		}
		if (!wv.isTopLevel())
		{
			final WorldView top = client.getTopLevelWorldView();
			final WorldEntity entity = top == null || top.worldEntities() == null ? null : top.worldEntities().byIndex(wv.getId());
			if (entity != null && entity.isHiddenForOverlap())
			{
				return null;
			}
		}
		ObjectComposition c = (ObjectComposition) call(getComposition, marked);
		if (c.getImpostorIds() != null)
		{
			c = c.getImpostor();
			if (c == null || c.getName() == null || c.getName().isEmpty() || c.getName().equals("null") || !c.getName().equals(call(getName, marked)))
			{
				return null;
			}
		}
		return object;
	}

	@Override
	void outlines(Outlines to, float scale)
	{
		for (Object o : objects)
		{
			final int f = flags(o);
			final TileObject object = (f & (HULL | OUTLINE | CLICKBOX)) == 0 ? null : shown(o, to.view());
			if (object == null)
			{
				continue;
			}
			final Outlines.Look look = new Outlines.Look();
			if ((f & HULL) != 0)
			{
				look.hull(line(o), fill(o, 50 << 24), width * scale);
			}
			if ((f & OUTLINE) != 0)
			{
				// RuneLite cuts this to whole pixels, and tiles to 2 at most
				look.outline(line(o), width * scale, feather);
			}
			if ((f & CLICKBOX) != 0)
			{
				final int line = line(o), inside = fill(o, faint(line));
				look.clickbox(line, inside, width * scale, line, inside);
			}
			to.object(object, look);
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		for (Object o : objects)
		{
			final TileObject object = (flags(o) & TILE) == 0 ? null : shown(o, to.view());
			if (object == null)
			{
				continue;
			}
			final LocalPoint at = object.getLocalLocation();
			final boolean large = object instanceof GameObject;
			final int line = line(o);
			to.area(object.getPlane(), at.getX(), at.getY(), large ? ((GameObject) object).sizeX() : 1, large ? ((GameObject) object).sizeY() : 1,
				line, fill(o, faint(line)), width * scale, Layer.Style.WHOLE);
		}
	}
}
