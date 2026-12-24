package com.rescanta.gpumarkers;

import java.util.Arrays;

/** The smallest shape without dents around points as the camera sees them, counterclockwise. Reused, so no garbage. */
final class Hull
{
	private float[] x = new float[1024], y = new float[1024];
	private int[] index = new int[1024];
	private long[] order = new long[256];
	private int count;

	private int[] chain = new int[256];
	private final int[] far = new int[8];
	private final float[] eax = new float[8], eay = new float[8], edx = new float[8], edy = new float[8];

	void start(int most)
	{
		count = 0;
		if (x.length < most)
		{
			x = new float[most * 2];
			y = new float[most * 2];
			index = new int[most * 2];
		}
	}

	/** Which: what points() calls this point. */
	void add(float px, float py, int which)
	{
		x[count] = px;
		y[count] = py;
		index[count++] = which;
	}

	/** Above 0 if c is left of the way from a to b. */
	private float turn(int a, int b, int c)
	{
		return (x[b] - x[a]) * (y[c] - y[a]) - (y[b] - y[a]) * (x[c] - x[a]);
	}

	/** Fills points() and returns how many there are; 0 if there is no shape. */
	int close()
	{
		final int count = this.count;
		if (count < 3)
		{
			return 0;
		}
		final float[] x = this.x, y = this.y;
		// Most points lie well inside the eight outermost ones, and are out right away
		float minX = x[0], maxX = minX, minY = y[0], maxY = minY;
		float minSum = minX + minY, maxSum = minSum, minDiff = minX - minY, maxDiff = minDiff;
		int f0 = 0, f1 = 0, f2 = 0, f3 = 0, f4 = 0, f5 = 0, f6 = 0, f7 = 0;
		for (int i = 1; i < count; i++)
		{
			final float px = x[i], py = y[i], sum = px + py, diff = px - py;
			if (px < minX) { minX = px; f0 = i; }
			if (sum < minSum) { minSum = sum; f1 = i; }
			if (py < minY) { minY = py; f2 = i; }
			if (diff > maxDiff) { maxDiff = diff; f3 = i; }
			if (px > maxX) { maxX = px; f4 = i; }
			if (sum > maxSum) { maxSum = sum; f5 = i; }
			if (py > maxY) { maxY = py; f6 = i; }
			if (diff < minDiff) { minDiff = diff; f7 = i; }
		}
		final int[] far = this.far;
		far[0] = f0; far[1] = f1; far[2] = f2; far[3] = f3;
		far[4] = f4; far[5] = f5; far[6] = f6; far[7] = f7;

		// Precompute the non-degenerate octagon edges once outside the vertex loop
		final float[] eax = this.eax, eay = this.eay, edx = this.edx, edy = this.edy;
		int edges = 0;
		for (int k = 0; k < 8; k++)
		{
			final int a = far[k], b = far[k + 1 & 7];
			if (a != b)
			{
				eax[edges] = x[a];
				eay[edges] = y[a];
				edx[edges] = x[b] - x[a];
				edy[edges] = y[b] - y[a];
				edges++;
			}
		}

		int n = 0;
		long[] order = this.order;
		for (int i = 0; i < count; i++)
		{
			final float px = x[i], py = y[i];
			boolean inside = true;
			for (int e = 0; e < edges; e++)
			{
				if (edx[e] * (py - eay[e]) - edy[e] * (px - eax[e]) <= 0)
				{
					inside = false;
					break;
				}
			}
			if (!inside)
			{
				if (n == order.length)
				{
					order = this.order = Arrays.copyOf(order, n * 2);
				}
				// By x, as an int in the same order
				final int bits = Float.floatToRawIntBits(px + 0f);
				order[n++] = (long) (bits ^ bits >> 31 & 0x7FFFFFFF) << 32 | i;
			}
		}
		Arrays.sort(order, 0, n);
		for (int i = 1; i < n; i++)
		{
			// Above one another: the chain needs them by y. Rarely more than two
			final long o = order[i];
			int at = i;
			for (; at > 0 && x[(int) order[at - 1]] == x[(int) o] && y[(int) order[at - 1]] > y[(int) o]; at--)
			{
				order[at] = order[at - 1];
			}
			order[at] = o;
		}
		if (chain.length < 2 * n + 2)
		{
			chain = new int[4 * n];
		}
		// Andrew's monotone chain: below from left to right, then above and back
		int k = 0;
		for (int i = 0; i < n; i++)
		{
			k = append(k, 1, (int) order[i]);
		}
		final int below = k;
		for (int i = n - 2; i >= 0; i--)
		{
			k = append(k, below, (int) order[i]);
		}
		k--;
		for (int i = 0; i < k; i++)
		{
			chain[i] = index[chain[i]];
		}
		return k < 3 ? 0 : k;
	}

	private int append(int k, int keep, int i)
	{
		while (k > keep && turn(chain[k - 2], chain[k - 1], i) <= 0)
		{
			k--;
		}
		chain[k] = i;
		return k + 1;
	}

	int[] points()
	{
		return chain;
	}
}
