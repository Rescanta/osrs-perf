package com.rescanta.fastmarkers;

/**
 * Antialiased polygons straight into the client's pixels. Java2D does the same through a general path
 * renderer and a mask per 32x32 block, which costs far more than the few pixels of a tile are worth.
 */
public final class TilePainter
{
	/** Scan lines per pixel row; horizontal coverage is exact. Faint colours do not show the steps. */
	private static final int LINES = 8, FAINT_LINES = 4, FAINT = 100;
	private static final int FULL = 256;
	private static final double MITRE_LIMIT = 10;

	private int[] pixels;
	private int stride;
	private int minX, minY, maxX, maxY;
	private boolean premultiplied;

	private int[] cover = new int[0];
	private final double[] cross = new double[64];
	private final double[] edgeTop = new double[64];
	private final double[] edgeBottom = new double[64];
	private final double[] edgeX = new double[64];
	private final double[] slope = new double[64];
	private final int[] active = new int[64];
	private final double[] ringX = new double[64];
	private final double[] ringY = new double[64];
	private final int[] ringEnd = new int[2];

	/** The clip is x0, y0 inclusive to x1, y1 exclusive, inside the image. */
	public void begin(int[] pixels, int width, int height, int x0, int y0, int x1, int y1, boolean premultiplied)
	{
		this.pixels = pixels;
		this.stride = width;
		this.minX = Math.max(0, x0);
		this.minY = Math.max(0, y0);
		this.maxX = Math.min(width, x1);
		this.maxY = Math.min(height, y1);
		this.premultiplied = premultiplied;
		if (cover.length < width + 2)
		{
			cover = new int[width + 2];
		}
	}

	/** As Graphics2D.fill(Polygon). */
	public void fill(int[] xs, int[] ys, int n, int argb)
	{
		if (n < 3 || n > ringX.length)
		{
			return;
		}
		for (int i = 0; i < n; i++)
		{
			ringX[i] = xs[i];
			ringY[i] = ys[i];
		}
		ringEnd[0] = n;
		paint(1, argb);
	}

	/**
	 * As Graphics2D.draw(Polygon) with a BasicStroke of this width, for four corners that go round without
	 * crossing: the area between the polygon grown and shrunk by half the width. False if it is not that
	 * simple, and then nothing is drawn.
	 */
	public boolean outline(int[] xs, int[] ys, int n, double width, int argb)
	{
		if (n < 3 || n > ringX.length / 2 || width < 1)
		{
			return false;
		}

		double turn = 0;
		for (int i = 0; i < n; i++)
		{
			int j = (i + 1) % n, k = (i + 2) % n;
			double c = (double) (xs[j] - xs[i]) * (ys[k] - ys[j]) - (double) (ys[j] - ys[i]) * (xs[k] - xs[j]);
			if (c == 0 || turn != 0 && c > 0 != turn > 0)
			{
				return false;
			}
			turn = c;
		}

		double half = turn > 0 ? width / 2 : -width / 2;
		for (int i = 0; i < n; i++)
		{
			int h = (i + n - 1) % n, j = (i + 1) % n;
			double ax = xs[i] - xs[h], ay = ys[i] - ys[h], bx = xs[j] - xs[i], by = ys[j] - ys[i];
			double al = Math.sqrt(ax * ax + ay * ay), bl = Math.sqrt(bx * bx + by * by);
			ax /= al;
			ay /= al;
			bx /= bl;
			by /= bl;
			// Where the two sides, moved out by half the width, meet
			double k = 1 + ax * bx + ay * by;
			if (2 / k > MITRE_LIMIT * MITRE_LIMIT)
			{
				return false;
			}
			double mx = half * (ay + by) / k, my = -half * (ax + bx) / k;
			// Java2D moves the corners of a stroke to pixel centres
			ringX[i] = xs[i] + .5 + mx;
			ringY[i] = ys[i] + .5 + my;
			ringX[n + i] = xs[i] + .5 - mx;
			ringY[n + i] = ys[i] + .5 - my;
			// A side shorter than the corners need: the inner polygon would turn inside out
			double needed = Math.abs(half) * Math.sqrt(Math.max(0, 2 / k - 1));
			if (needed * 2 > Math.min(al, bl))
			{
				return false;
			}
		}
		ringEnd[0] = n;
		ringEnd[1] = 2 * n;
		paint(2, argb);
		return true;
	}

	/** Fills the rings, even-odd. */
	private void paint(int rings, int argb)
	{
		int alpha = argb >>> 24;
		if (alpha == 0)
		{
			return;
		}

		final int lines = alpha > FAINT ? LINES : FAINT_LINES;
		int edges = 0;
		double top = Double.MAX_VALUE, bottom = -Double.MAX_VALUE;
		for (int r = 0, start = 0; r < rings; start = ringEnd[r++])
		{
			for (int i = start, j = ringEnd[r] - 1; i < ringEnd[r]; j = i++)
			{
				double yi = ringY[i], yj = ringY[j];
				top = Math.min(top, yi);
				bottom = Math.max(bottom, yi);
				if (yi == yj)
				{
					continue;
				}
				int upper = yi < yj ? i : j;
				edgeTop[edges] = Math.min(yi, yj);
				edgeBottom[edges] = Math.max(yi, yj);
				slope[edges] = (ringX[j] - ringX[i]) / (yj - yi);
				edgeX[edges++] = ringX[upper] - ringY[upper] * slope[edges - 1];
			}
		}

		int last = (int) Math.min(maxY, Math.ceil(bottom));
		for (int y = (int) Math.max(minY, Math.floor(top)); y < last; y++)
		{
			row(y, edges, argb, alpha, lines);
		}
	}

	private void row(int y, int edges, int argb, int alpha, int lines)
	{
		final int[] cover = this.cover, pixels = this.pixels;
		final double[] cross = this.cross;
		final int left = minX, right = maxX;

		// cover holds, per pixel, the change in coverage from the one before, in FULL * lines. Between
		// innerFrom and innerTo nothing changes.
		int from = right, to = left - 1, innerFrom = left, innerTo = right, spans = 0;
		int here = 0;
		boolean through = true;
		for (int e = 0; e < edges; e++)
		{
			if (edgeTop[e] < y + 1 && edgeBottom[e] > y)
			{
				through &= edgeTop[e] <= y && edgeBottom[e] >= y + 1;
				active[here++] = e;
			}
		}
		for (int s = 0; s < lines; s++)
		{
			final double line = y + (s + .5) / lines;
			int count = 0;
			for (int k = 0; k < here; k++)
			{
				final int e = active[k];
				if (through || edgeTop[e] <= line && line < edgeBottom[e])
				{
					final double x = edgeX[e] + line * slope[e];
					int i = count++;
					for (; i > 0 && cross[i - 1] > x; i--)
					{
						cross[i] = cross[i - 1];
					}
					cross[i] = x;
				}
			}

			for (int c = 0; c + 1 < count; c += 2)
			{
				double a = cross[c], b = cross[c + 1];
				a = a < left ? left : a;
				b = b > right ? right : b;
				if (b <= a)
				{
					continue;
				}
				int ia = (int) a, ib = (int) b;
				int na = (int) ((a - ia) * FULL + .5), nb = (int) ((b - ib) * FULL + .5);
				cover[ia] += FULL - na;
				cover[ia + 1] += na;
				cover[ib] -= FULL - nb;
				cover[ib + 1] -= nb;
				from = Math.min(from, ia);
				to = Math.max(to, ib);
				innerFrom = Math.max(innerFrom, ia + 2);
				innerTo = Math.min(innerTo, ib);
				spans++;
			}
		}

		if (to < from)
		{
			return;
		}

		final int at = y * stride, stop = Math.min(to + 1, right - 1);
		final int solid = source(argb, alpha), under = 255 - alpha;
		final int whole = FULL * lines;
		int sum = 0;
		for (int x = from; x <= stop; x++)
		{
			sum += cover[x];
			cover[x] = 0;
			if (sum == whole)
			{
				// One span on every line: the same up to where the first of them ends
				int end = spans == lines && x + 1 >= innerFrom && x < innerTo ? innerTo : x + 1;
				for (; x < end; x++)
				{
					int p = pixels[at + x];
					pixels[at + x] = p == 0 ? solid : blend(p, solid, under, argb, alpha);
				}
				x--;
			}
			else if (sum > 0)
			{
				int part = (alpha * sum + whole / 2) / whole;
				if (part > 0)
				{
					int p = pixels[at + x], src = source(argb, part);
					pixels[at + x] = p == 0 ? src : blend(p, src, 255 - part, argb, part);
				}
			}
		}
		// What lies right of the clip
		cover[right] = 0;
		cover[right + 1] = 0;
	}

	/** The colour at this opacity, as the image keeps it. */
	private int source(int argb, int alpha)
	{
		if (!premultiplied)
		{
			return alpha << 24 | argb & 0xFFFFFF;
		}
		return alpha << 24 | div(alpha * (argb >> 16 & 0xFF)) << 16 | div(alpha * (argb >> 8 & 0xFF)) << 8
			| div(alpha * (argb & 0xFF));
	}

	private int blend(int under, int src, int left, int argb, int alpha)
	{
		if (premultiplied)
		{
			return (src >>> 24) + div((under >>> 24) * left) << 24
				| (src >> 16 & 0xFF) + div((under >> 16 & 0xFF) * left) << 16
				| (src >> 8 & 0xFF) + div((under >> 8 & 0xFF) * left) << 8
				| (src & 0xFF) + div((under & 0xFF) * left);
		}

		int below = div((under >>> 24) * left), sum = alpha + below;
		return sum << 24
			| ((argb >> 16 & 0xFF) * alpha + (under >> 16 & 0xFF) * below) / sum << 16
			| ((argb >> 8 & 0xFF) * alpha + (under >> 8 & 0xFF) * below) / sum << 8
			| ((argb & 0xFF) * alpha + (under & 0xFF) * below) / sum;
	}

	/** v / 255, rounded, for 0 to 255 * 255. */
	private static int div(int v)
	{
		v += 128;
		return v + (v >> 8) >> 8;
	}
}
