package com.rescanta.gpumarkers;

import net.runelite.api.Constants;
import net.runelite.api.WorldView;

/** Heights of the tile corners, as Perspective.getCanvasTilePoly takes them. */
public class Ground
{
	private static final int BRIDGE = 2;

	private final int[][][] heights;
	private final byte[][][] settings;
	/** Where scene tile 0 is in the arrays. */
	private final int offset;

	public Ground(int[][][] heights, byte[][][] settings, int offset)
	{
		this.heights = heights;
		this.settings = settings;
		this.offset = offset;
	}

	public static Ground of(WorldView wv)
	{
		return new Ground(wv.getTileHeights(), wv.getTileSettings(), 0);
	}

	/** The level a tile is drawn on: one higher than its plane under a bridge. */
	int level(int plane, int x, int y)
	{
		return plane < Constants.MAX_Z - 1 && (settings[1][x + offset][y + offset] & BRIDGE) != 0 ? plane + 1 : plane;
	}

	/** Bridge level for a tile corner (which may lie on the far east/north edge x == wide or y == deep). */
	int levelClamped(int plane, int x, int y)
	{
		final int cx = Math.max(0, Math.min(x + offset, settings[1].length - 1));
		final int cy = Math.max(0, Math.min(y + offset, settings[1][0].length - 1));
		return plane < Constants.MAX_Z - 1 && (settings[1][cx][cy] & BRIDGE) != 0 ? plane + 1 : plane;
	}

	/** Whether the tile and its four corners are there. */
	boolean has(int x, int y)
	{
		return x + offset >= 0 && y + offset >= 0 && x + offset < settings[1].length && y + offset < settings[1][0].length;
	}

	/** Whether the tile corner (including the far east/north edge of the map or boat) is there. */
	boolean hasCorner(int x, int y)
	{
		return x + offset >= 0 && y + offset >= 0 && x + offset <= settings[1].length && y + offset <= settings[1][0].length;
	}

	/** Of the corner south-west of tile x, y. */
	int height(int level, int x, int y)
	{
		final int[][] h = heights[level];
		// The far edge of the map has no corner of its own
		return h[Math.max(0, Math.min(x + offset, h.length - 1))][Math.max(0, Math.min(y + offset, h[0].length - 1))];
	}

	/** Anywhere, in local units. */
	float height(int level, float x, float y)
	{
		final int sx = (int) Math.floor(x / 128), sy = (int) Math.floor(y / 128);
		final float fx = x / 128 - sx, fy = y / 128 - sy;
		final float south = height(level, sx, sy), north = fy == 0 ? south : height(level, sx, sy + 1);
		if (fx == 0)
		{
			return south + (north - south) * fy;
		}
		final float southEast = height(level, sx + 1, sy), northEast = fy == 0 ? southEast : height(level, sx + 1, sy + 1);
		final float west = south + (north - south) * fy, east = southEast + (northEast - southEast) * fy;
		return west + (east - west) * fx;
	}

	/** For MarkRenderer.water(): the middle of the lowest water of each tile. */
	float[] water(HdScene.Water water)
	{
		final int wide = wide();
		final float[] all = new float[wide * settings[1][0].length];
		for (int i = 0; i < all.length; i++)
		{
			all[i] = Float.MAX_VALUE;
			final int x = i % wide - offset, y = i / wide - offset;
			for (int level = 0; water != null && level < heights.length; level++)
			{
				if (water.on(level, x, y))
				{
					all[i] = height(level, x * 128f + 64, y * 128f + 64);
					break;
				}
			}
		}
		return all;
	}

	int wide()
	{
		return settings[1].length;
	}

	/** Where scene tile 0 is. */
	int first()
	{
		return offset;
	}
}
