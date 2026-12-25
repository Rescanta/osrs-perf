package com.rescanta.gpumarkers;

import java.util.Arrays;

/**
 * Makes the small pictures of the minimap four times as large, with slanted edges instead of stairs. The rules are those of
 * Hyllian's xBR (level 2, MIT licence), with opacity taken into account. Icons get a true circle for their ring.
 */
final class MapArt
{
	static final int LARGER = 4;

	/** Icons are all alike: round, a black ring at these distances from the middle (squared), the picture within. */
	private static final int ICON = 15, INSIDE = 41, RING = 53, RING_PIXELS = 40;
	/** For each pixel of an icon the three nearest inside the ring. */
	private static final int[][] NEAREST = new int[ICON * ICON][3];
	/** Differences in colour below these do not count. */
	private static final int SAME = 650, NEARLY = 180;

	/** How far the colour beyond a corner reaches into the 4 x 4 pixels of one, out of 256: rows downwards, for the lower right corner. */
	private static final int[] FLAT = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 64, 192, 64, 192, 256, 256};
	private static final int[] STEEP = {0, 0, 0, 64, 0, 0, 0, 192, 0, 0, 64, 256, 0, 0, 192, 256};
	private static final int[] DIAGONAL = {0, 0, 0, 0, 0, 0, 0, 64, 0, 0, 64, 192, 0, 64, 192, 256};
	private static final int[] POINT = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 128};

	static
	{
		for (int i = 0; i < NEAREST.length; i++)
		{
			final int[] away = new int[NEAREST.length];
			for (int j = 0; j < away.length; j++)
			{
				final int dx = j % ICON - i % ICON, dy = j / ICON - i / ICON;
				away[j] = place(j) == 1 ? dx * dx + dy * dy : Integer.MAX_VALUE;
			}
			for (int k = 0; k < 3; k++)
			{
				int best = 0;
				for (int j = 0; j < away.length; j++)
				{
					best = away[j] < away[best] ? j : best;
				}
				NEAREST[i][k] = best;
				away[best] = Integer.MAX_VALUE;
			}
		}
	}

	private MapArt()
	{
	}

	/** Of a pixel of an icon: 0 outside, 1 inside, 2 on the ring. */
	private static int place(int pixel)
	{
		final int x = pixel % ICON - ICON / 2, y = pixel / ICON - ICON / 2, away = x * x + y * y;
		return away <= INSIDE ? 1 : away <= RING ? 2 : 0;
	}

	/** Colours of the result are multiplied by opacity. */
	static int[] larger(int[] argb, int width, int height)
	{
		return width == ICON && height == ICON && icon(argb) ? ring(argb) : larger(argb, width, height, false);
	}

	private static boolean icon(int[] argb)
	{
		int dark = 0;
		for (int i = 0; i < argb.length; i++)
		{
			final int alpha = argb[i] >>> 24, place = place(i);
			if (place == 0 && alpha > 16 || place == 2 && alpha < 200)
			{
				return false;
			}
			if (place == 2 && (argb[i] >> 16 & 0xFF) + (argb[i] >> 8 & 0xFF) + (argb[i] & 0xFF) < 180)
			{
				dark++;
			}
		}
		return dark >= RING_PIXELS - 6;
	}

	private static int[] ring(int[] argb)
	{
		// What is inside goes on under the ring, in the colour of two of the nearest three
		final int[] inside = new int[argb.length];
		for (int i = 0; i < inside.length; i++)
		{
			final int a = argb[NEAREST[i][0]] | 0xFF000000, b = argb[NEAREST[i][1]] | 0xFF000000, c = argb[NEAREST[i][2]] | 0xFF000000;
			final int ab = apart(yuv(a), yuv(b)), bc = apart(yuv(b), yuv(c)), ac = apart(yuv(a), yuv(c));
			inside[i] = place(i) != 1 && bc <= ab && bc <= ac ? b : a;
		}
		final int[] to = larger(inside, ICON, ICON, true);
		final int side = ICON * LARGER;
		for (int i = 0; i < to.length; i++)
		{
			final float x = i % side + 0.5f - side / 2f, y = i / side + 0.5f - side / 2f, away = (float) Math.sqrt(x * x + y * y);
			final float alpha = part((29.85f - away) / 1.1f + 0.5f), black = part(away - 26.25f + 0.5f);
			// The rim just inside is lighter at the upper left and darker at the lower right
			final float light = part(1 - Math.abs(away - 25) / 1.6f) * (-x - y) / (away + 1e-4f) * 0.1f;
			int argbNow = Math.round(alpha * 255) << 24;
			for (int shift = 0; shift <= 16; shift += 8)
			{
				float c = to[i] >> shift & 0xFF;
				c = light > 0 ? c + (255 - c) * light : c * (1 + light * 1.4f);
				c = c * (1 - black) + (shift == 0 ? 8 : 6) * black;
				argbNow |= Math.min(Math.round(c * alpha), argbNow >>> 24) << shift;
			}
			to[i] = argbNow;
		}
		return to;
	}

	private static float part(float f)
	{
		return Math.max(0, Math.min(1, f));
	}

	/** Beyond the edges nothing, or the pixels at the edges again. */
	private static int[] larger(int[] argb, int width, int height, boolean again)
	{
		// With two pixels more on each side
		final int stride = width + 4;
		final int[] from = new int[stride * (height + 4)], yuv = new int[from.length], to = new int[width * LARGER * height * LARGER];
		for (int i = 0; i < from.length; i++)
		{
			final int x = i % stride - 2, y = i / stride - 2, nearX = Math.max(0, Math.min(width - 1, x)), nearY = Math.max(0, Math.min(height - 1, y));
			final int p = again || x == nearX && y == nearY ? argb[nearY * width + nearX] : 0;
			from[i] = p >>> 24 == 0 ? 0 : p;
			yuv[i] = yuv(from[i]);
		}
		final int[] part = new int[LARGER * LARGER], beyond = new int[LARGER * LARGER];
		for (int y = 0; y < height; y++)
		{
			for (int x = 0; x < width; x++)
			{
				final int at = (y + 2) * stride + x + 2;
				Arrays.fill(part, 0);
				// Right and down, turned three times
				for (int turn = 0, right = 1, down = stride; turn < 4; turn++)
				{
					corner(from, yuv, at, right, down, turn, part, beyond);
					final int left = -right;
					right = down;
					down = left;
				}
				for (int i = 0; i < part.length; i++)
				{
					to[(y * LARGER + i / LARGER) * width * LARGER + x * LARGER + i % LARGER] = mixed(from[at], beyond[i], part[i]);
				}
			}
		}
		return to;
	}

	/** The corner between the pixels to the right and below, in the letters of xBR: E is the pixel, F right of it, H below, I beyond. */
	private static void corner(int[] from, int[] yuv, int at, int right, int down, int turn, int[] part, int[] beyond)
	{
		final int e = yuv[at], f = yuv[at + right], h = yuv[at + down], ef = apart(e, f), eh = apart(e, h);
		if (ef < NEARLY || eh < NEARLY)
		{
			return;
		}
		final int b = yuv[at - down], c = yuv[at - down + right], d = yuv[at - right], g = yuv[at + down - right], i = yuv[at + down + right];
		final int f4 = yuv[at + 2 * right], i4 = yuv[at + down + 2 * right], h5 = yuv[at + 2 * down], i5 = yuv[at + 2 * down + right];
		if (apart(e, c) + apart(e, g) + apart(i, h5) + apart(i, f4) + 4 * apart(h, f)
			>= apart(h, d) + apart(h, i5) + apart(f, i4) + apart(f, b) + 4 * apart(e, i))
		{
			return;
		}
		final boolean edge = !same(f, b) && !same(f, c) || !same(h, d) && !same(h, g)
			|| same(e, i) && (!same(f, f4) && !same(f, i4) || !same(h, h5) && !same(h, i5)) || same(e, g) || same(e, c);
		final int fg = apart(f, g), hc = apart(h, c);
		final boolean flat = 2 * fg <= hc && !same(e, g) && !same(d, g), steep = 2 * hc <= fg && !same(e, c) && !same(b, c);
		final int[] shape = !edge ? POINT : flat && !steep ? FLAT : steep && !flat ? STEEP : DIAGONAL;
		final int colour = from[ef <= eh ? at + right : at + down];
		for (int k = 0; k < shape.length; k++)
		{
			final int x = k % LARGER, y = k / LARGER, last = LARGER - 1;
			final int to = turn == 0 ? k : turn == 1 ? x * LARGER + last - y : turn == 2 ? (last - y) * LARGER + last - x : (last - x) * LARGER + y;
			if (shape[k] > part[to])
			{
				part[to] = shape[k];
				beyond[to] = colour;
			}
		}
	}

	private static int yuv(int argb)
	{
		if (argb >>> 24 == 0)
		{
			return 0;
		}
		final int r = argb >> 16 & 0xFF, g = argb >> 8 & 0xFF, b = argb & 0xFF, y = r * 77 + g * 150 + b * 29 >> 8;
		return argb & 0xFF000000 | y << 16 | (b - y >> 1) + 128 << 8 | (r - y >> 1) + 128;
	}

	private static int apart(int a, int b)
	{
		if (a == b)
		{
			return 0;
		}
		final int opacity = Math.abs((a >>> 24) - (b >>> 24)) * 64;
		return a >>> 24 == 0 || b >>> 24 == 0 ? opacity : opacity + Math.abs((a >> 16 & 0xFF) - (b >> 16 & 0xFF)) * 48
			+ Math.abs((a >> 8 & 0xFF) - (b >> 8 & 0xFF)) * 14 + Math.abs((a & 0xFF) - (b & 0xFF)) * 12;
	}

	private static boolean same(int a, int b)
	{
		return apart(a, b) < SAME;
	}

	/** Part of 256 of the second. Something that cannot be seen has no colour to mix in. */
	private static int mixed(int a, int b, int part)
	{
		final int ofA = (256 - part) * (a >>> 24), ofB = part * (b >>> 24), all = ofA + ofB, alpha = all + 128 >> 8;
		if (alpha == 0)
		{
			return 0;
		}
		int to = alpha << 24;
		for (int shift = 0; shift <= 16; shift += 8)
		{
			final int c = ((a >> shift & 0xFF) * ofA + (b >> shift & 0xFF) * ofB + (all >> 1)) / all;
			to |= (c * alpha + 127) / 255 << shift;
		}
		return to;
	}
}
