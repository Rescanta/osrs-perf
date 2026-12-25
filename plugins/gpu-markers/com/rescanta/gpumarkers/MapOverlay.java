package com.rescanta.gpumarkers;

import java.awt.Dimension;
import java.awt.Graphics2D;
import java.util.function.Consumer;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/** In the place of the minimap overlays of the other plugins: above the minimap, below menus. */
final class MapOverlay extends Overlay
{
	private final Consumer<Graphics2D> marks;

	MapOverlay(Consumer<Graphics2D> marks)
	{
		this.marks = marks;
		setPosition(OverlayPosition.DYNAMIC);
		setPriority(PRIORITY_LOW);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		marks.accept(graphics);
		return null;
	}
}
