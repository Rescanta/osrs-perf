package com.rescanta.gpumarkers;

import com.google.common.collect.Multimap;
import java.awt.Color;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.groundmarkers.GroundMarkerConfig;
import net.runelite.client.plugins.groundmarkers.GroundMarkerOverlay;
import net.runelite.client.plugins.groundmarkers.GroundMarkerPlugin;

/** The tiles of RuneLite's Ground Markers. They are private to it, so they are read by reflection. */
final class GroundTiles extends Takeover
{
	private interface Tile
	{
		void at(WorldView wv, WorldPoint point, Color color, String label);
	}

	private final GroundMarkerConfig config;
	/** Live: Ground Markers clears and fills this one. */
	private Multimap<WorldView, ?> points;
	private Method getPoint, getColor, getLabel;
	private int state;

	GroundTiles(GroundMarkerConfig config)
	{
		super(GroundMarkerPlugin.class.getName(), GroundMarkerOverlay.class.getName(), "groundMarker");
		this.config = config;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.groundMarkers();
	}

	@Override
	@SuppressWarnings("unchecked")
	void start(Plugin from) throws ReflectiveOperationException
	{
		points = (Multimap<WorldView, ?>) call(method(GroundMarkerPlugin.class, "getPoints"), from);
	}

	@Override
	void stop()
	{
		points = null;
	}

	private void each(Tile to)
	{
		final Multimap<WorldView, ?> points = this.points;
		if (points == null)
		{
			return;
		}
		Color plain = null;
		try
		{
			for (Map.Entry<WorldView, ?> e : points.entries())
			{
				final Object marker = e.getValue();
				if (getPoint == null)
				{
					getPoint = method(marker.getClass(), "getWorldPoint");
					getColor = method(marker.getClass(), "getColor");
					getLabel = method(marker.getClass(), "getLabel");
				}
				Color color = (Color) call(getColor, marker);
				if (color == null)
				{
					// An old tile without a colour of its own
					color = plain == null ? plain = config.markerColor() : plain;
				}
				to.at(e.getKey(), (WorldPoint) call(getPoint, marker), color, (String) call(getLabel, marker));
			}
		}
		catch (NoSuchMethodException e)
		{
			throw new IllegalStateException("Ground Markers changed", e);
		}
	}

	/** Its tiles change at moments of its own, such as after the menu was used. */
	@Override
	boolean changed(boolean tick)
	{
		if (!tick)
		{
			return false;
		}
		final int[] sum = {0};
		each((wv, p, c, l) -> sum[0] += ((p.hashCode() * 31 + c.getRGB()) * 31 + (l == null ? 0 : l.hashCode())) * 31 + wv.getId());
		final boolean other = sum[0] != state;
		state = sum[0];
		return other;
	}

	@Override
	void still(Layer to, float scale)
	{
		final WorldView wv = to.view();
		final int fill = config.fillOpacity() << 24;
		final float width = (float) config.borderWidth() * scale;
		final List<Mark> marks = new ArrayList<>();
		each((view, p, color, label) ->
		{
			final LocalPoint l = view == wv && p.getPlane() == wv.getPlane() ? LocalPoint.fromWorld(wv, p) : null;
			if (l != null)
			{
				marks.add(new Mark(l.getSceneX(), l.getSceneY(), p.getPlane(), color.getRGB(), fill, width));
				to.label(p.getPlane(), l.getX(), l.getY(), label, color.getRGB());
			}
		});
		to.tiles(marks);
	}

	@Override
	String mapOverlay()
	{
		return "net.runelite.client.plugins.groundmarkers.GroundMarkerMinimapOverlay";
	}

	@Override
	void stillOnMap(MapMarks to, WorldView wv)
	{
		if (config.drawTileOnMinimmap())
		{
			each((view, p, color, label) ->
			{
				final LocalPoint l = view == wv && p.getPlane() == wv.getPlane() ? LocalPoint.fromWorld(wv, p) : null;
				if (l != null)
				{
					to.tile(l.getSceneX(), l.getSceneY(), Mark.ALL, color.getRGB());
				}
			});
		}
	}
}
