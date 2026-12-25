package com.rescanta.fastmarkers;

import com.google.common.base.Strings;
import com.google.common.collect.Multimap;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.Stroke;
import java.awt.image.BufferedImage;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.BufferProvider;
import net.runelite.api.Client;
import net.runelite.api.MainBufferProvider;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Point;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.groundmarkers.GroundMarkerConfig;
import net.runelite.client.plugins.groundmarkers.GroundMarkerPlugin;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.OverlayUtil;

/**
 * Draws what GroundMarkerOverlay (RuneLite 1.13.10) draws, with TilePainter in place of Java2D, and
 * without the borders nobody can see. The marked tiles are private to Ground Markers and its package is
 * signed, so they are read by reflection, each only once.
 */
@Slf4j
class FastGroundMarkerOverlay extends Overlay
{
	private static final int MAX_DRAW_DISTANCE = 32;
	/**
	 * Below every other mark on the ground. Line Markers and others have PRIORITY_LOW, as Ground Markers does,
	 * and among equals the overlay added last covers the rest: tiles covered lines.
	 */
	static final float UNDER_OTHER_MARKS = PRIORITY_LOW - 0.1f;
	/** Out of 255. One step of colour at most. */
	private static final int INVISIBLE = 1;

	private final Client client;
	private final GroundMarkerConfig config;
	private final Runnable onFailure;
	private final TilePainter painter = new TilePainter();

	/** Live: Ground Markers clears and fills this one. */
	private final Multimap<WorldView, ?> points;
	private final Map<Object, Mark> marks = new IdentityHashMap<>();

	/** Whether the last frame wrote the pixels directly; null before the first. Only for the log. */
	private Boolean wasDirect;

	private static final class Mark
	{
		private WorldPoint point;
		private Color color;
		private String label;
	}

	/** onFailure is called if drawing throws; the frame is missing its tiles then. */
	@SuppressWarnings("unchecked")
	FastGroundMarkerOverlay(Client client, GroundMarkerConfig config, GroundMarkerPlugin plugin, Runnable onFailure)
		throws ReflectiveOperationException
	{
		this.client = client;
		this.config = config;
		this.onFailure = onFailure;
		final Method getPoints = GroundMarkerPlugin.class.getDeclaredMethod("getPoints");
		getPoints.setAccessible(true);
		this.points = (Multimap<WorldView, ?>) getPoints.invoke(plugin);
		setPosition(OverlayPosition.DYNAMIC);
		setPriority(UNDER_OTHER_MARKS);
		setLayer(OverlayLayer.ABOVE_SCENE);
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		try
		{
			draw(graphics);
		}
		catch (RuntimeException e)
		{
			onFailure.run();
			throw e;
		}
		return null;
	}

	private Mark mark(Object marker)
	{
		Mark mark = marks.get(marker);
		if (mark == null)
		{
			mark = new Mark();
			mark.point = (WorldPoint) get(marker, "getWorldPoint");
			mark.color = (Color) get(marker, "getColor");
			mark.label = (String) get(marker, "getLabel");
			marks.put(marker, mark);
		}
		return mark;
	}

	private static Object get(Object marker, String getter)
	{
		try
		{
			final Method m = marker.getClass().getDeclaredMethod(getter);
			m.setAccessible(true);
			return m.invoke(marker);
		}
		catch (ReflectiveOperationException e)
		{
			throw new IllegalStateException("Ground Markers changed", e);
		}
	}

	private void draw(Graphics2D graphics)
	{
		if (points.isEmpty())
		{
			marks.clear();
			return;
		}
		if (marks.size() > 2 * points.size())
		{
			// Mostly tiles of places left behind
			marks.clear();
		}

		final boolean direct = begin(graphics);
		if (wasDirect == null || wasDirect != direct)
		{
			wasDirect = direct;
			log.info(direct ? "Writing tiles straight into the image" : "Cannot write into this image, drawing tiles the slow way");
		}
		final double width = config.borderWidth();
		final Stroke stroke = new BasicStroke((float) Math.max(0, width));
		final Color fill = new Color(0, 0, 0, config.fillOpacity());
		final Player me = client.getLocalPlayer();
		final WorldPoint player = me != null && me.getWorldView().isTopLevel() ? me.getWorldLocation() : null;
		Color markerColor = null;

		for (Map.Entry<WorldView, ?> entry : points.entries())
		{
			final WorldView wv = entry.getKey();
			final Mark mark = mark(entry.getValue());
			final WorldPoint point = mark.point;
			if (point.getPlane() != wv.getPlane()
				|| player != null && point.distanceTo(player) >= MAX_DRAW_DISTANCE)
			{
				continue;
			}

			final LocalPoint lp = LocalPoint.fromWorld(wv, point);
			if (lp == null)
			{
				continue;
			}

			Color color = mark.color;
			if (color == null)
			{
				// An old tile without a colour of its own
				color = markerColor == null ? markerColor = config.markerColor() : markerColor;
			}

			final Polygon poly = Perspective.getCanvasTilePoly(client, lp);
			if (poly != null)
			{
				if (direct)
				{
					if (width > 0 && color.getAlpha() > INVISIBLE
						&& !painter.outline(poly.xpoints, poly.ypoints, poly.npoints, width, color.getRGB()))
					{
						final Stroke before = graphics.getStroke();
						graphics.setColor(color);
						graphics.setStroke(stroke);
						graphics.draw(poly);
						graphics.setStroke(before);
					}
					painter.fill(poly.xpoints, poly.ypoints, poly.npoints, fill.getRGB());
				}
				else
				{
					OverlayUtil.renderPolygon(graphics, poly, width > 0 ? color : new Color(0, 0, 0, 0), fill, stroke);
				}
			}

			final String label = mark.label;
			if (!Strings.isNullOrEmpty(label))
			{
				final Point at = Perspective.getCanvasTextLocation(client, graphics, lp, label, 0);
				if (at != null)
				{
					OverlayUtil.renderTextLocation(graphics, at, label, color);
				}
			}
		}
	}

	/** Whether the pixels behind graphics can be written directly; sets the painter up if so. */
	private boolean begin(Graphics2D graphics)
	{
		final BufferProvider buffer = client.getBufferProvider();
		final Rectangle clip = graphics.getClipBounds();
		if (!(buffer instanceof MainBufferProvider) || clip == null || !client.isGpu()
			|| !graphics.getTransform().isIdentity())
		{
			return false;
		}

		final Image image = ((MainBufferProvider) buffer).getImage();
		final int width = buffer.getWidth(), height = buffer.getHeight();
		if (!(image instanceof BufferedImage) || buffer.getPixels().length < width * height)
		{
			return false;
		}

		final BufferedImage b = (BufferedImage) image;
		final int type = b.getType();
		if (b.getWidth() != width || b.getHeight() != height
			|| type != BufferedImage.TYPE_INT_ARGB_PRE && type != BufferedImage.TYPE_INT_ARGB)
		{
			return false;
		}

		painter.begin(buffer.getPixels(), width, height, clip.x, clip.y, clip.x + clip.width,
			clip.y + clip.height, type == BufferedImage.TYPE_INT_ARGB_PRE);
		return true;
	}
}
