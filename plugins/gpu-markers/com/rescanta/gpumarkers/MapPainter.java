package com.rescanta.gpumarkers;

import net.runelite.api.coords.LocalPoint;

/** Where marks that move go on the minimap: into the game's own (Minimap) or the one drawn by the graphics card (GpuMap). */
public abstract class MapPainter extends MapMarks
{
	/** With its dark edge, as the game's. */
	public abstract void dot(LocalPoint at, int rgb);

	public abstract void text(LocalPoint at, String text, int rgb);

	/** A straight line with a small head at its end. */
	abstract void way(LocalPoint from, LocalPoint to, int argb);

	/** Whether this place is on the map, and not so close to its edge that an arrow above it would be cut off. It need not be loaded. */
	abstract boolean reaches(LocalPoint at);

	/** An arrow that points down to it. */
	abstract void arrow(LocalPoint at, int argb);

	/** An arrow at the edge of the map, in its direction. */
	abstract void towards(LocalPoint at, int argb);
}
