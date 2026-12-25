package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.Plugin;

/** The lines of the hub plugin Line Markers (Skretzo). */
final class LineTiles extends Takeover
{
	private Plugin from;
	private Field markers, visible, lines, colour, edge, width, location, onMap;
	private Object state;

	LineTiles()
	{
		super("com.linemarkers.LineMarkerPlugin", "com.linemarkers.LineMarkerSceneOverlay", "linemarkers");
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.lineMarkers();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final ClassLoader loader = from.getClass().getClassLoader();
		final Class<?> group = Class.forName("com.linemarkers.LineGroup", false, loader), line = Class.forName("com.linemarkers.Line", false, loader);
		markers = field(from.getClass(), "markers");
		visible = field(group, "visible");
		lines = field(group, "lines");
		colour = field(line, "colour");
		edge = field(line, "edge");
		width = field(line, "width");
		location = field(line, "location");
		onMap = field(from.getClass(), "showMinimap");
		this.from = from;
	}

	@Override
	void stop()
	{
		from = null;
		state = null;
	}

	/** It makes a new list with every change. */
	@Override
	boolean changed(boolean tick)
	{
		final Object now = get(markers, from);
		final boolean other = now != state;
		state = now;
		return other;
	}

	@Override
	void still(Layer to, float scale)
	{
		final WorldView wv = to.view();
		if (!wv.isTopLevel())
		{
			// The plugin marks nothing on boats
			return;
		}
		final List<Mark> marks = new ArrayList<>();
		// Outside instances the plugin lists every line twice
		final Set<List<Object>> seen = new HashSet<>();
		for (Object g : (List<?>) get(markers, from))
		{
			if (!(boolean) get(visible, g))
			{
				continue;
			}
			for (Object l : (List<?>) get(lines, g))
			{
				final WorldPoint p = (WorldPoint) get(location, l);
				final LocalPoint at = p.getPlane() == wv.getPlane() ? LocalPoint.fromWorld(wv, p) : null;
				final Color c = (Color) get(colour, l);
				final Object side = get(edge, l);
				if (at != null && c != null && seen.add(List.of(p, side, c)))
				{
					marks.add(new Mark(at.getSceneX(), at.getSceneY(), p.getPlane(), c.getRGB(), 0,
						(float) (double) get(width, l) * scale, side(side.toString())));
				}
			}
		}
		to.tiles(marks);
	}

	@Override
	String mapOverlay()
	{
		return "com.linemarkers.LineMarkerMinimapOverlay";
	}

	@Override
	void stillOnMap(MapMarks to, WorldView wv)
	{
		if (!wv.isTopLevel() || !(boolean) get(onMap, from))
		{
			return;
		}
		final Set<List<Object>> seen = new HashSet<>();
		for (Object g : (List<?>) get(markers, from))
		{
			if (!(boolean) get(visible, g))
			{
				continue;
			}
			for (Object l : (List<?>) get(lines, g))
			{
				final WorldPoint p = (WorldPoint) get(location, l);
				final LocalPoint at = p.getPlane() == wv.getPlane() ? LocalPoint.fromWorld(wv, p) : null;
				final Color c = (Color) get(colour, l);
				final Object side = get(edge, l);
				if (at != null && c != null && seen.add(List.of(p, side, c)))
				{
					to.tile(at.getSceneX(), at.getSceneY(), side(side.toString()), c.getRGB());
				}
			}
		}
	}

	private static int side(String edge)
	{
		switch (edge.toUpperCase())
		{
			case "WEST":
				return Mark.WEST;
			case "EAST":
				return Mark.EAST;
			case "SOUTH":
				return Mark.SOUTH;
			default:
				return Mark.NORTH;
		}
	}
}
