package com.rescanta.gpumarkers;

import net.runelite.api.coords.LocalPoint;

/** Where marks that move go on the minimap: into the game's own (Minimap) or the one drawn by the graphics card (GpuMap). */
public abstract class MapPainter extends MapMarks
{
	/** With its dark edge, as the game's. */
	public abstract void dot(LocalPoint at, int rgb);

	public abstract void text(LocalPoint at, String text, int rgb);
}
