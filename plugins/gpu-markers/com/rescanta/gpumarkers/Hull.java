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
		if (count < 3)
		{
			return 0;
		}
		// Most points lie well inside the eight outermost ones, and are out right away
		Arrays.fill(far, 0);
		for (int i = 1; i < count; i++)
		{
			final float px = x[i], py = y[i];
			far[0] = px < x[far[0]] ? i : far[0];
			far[1] = px + py < x[far[1]] + y[far[1]] ? i : far[1];
			far[2] = py < y[far[2]] ? i : far[2];
			far[3] = px - py > x[far[3]] - y[far[3]] ? i : far[3];
			far[4] = px > x[far[4]] ? i : far[4];
			far[5] = px + py > x[far[5]] + y[far[5]] ? i : far[5];
			far[6] = py > y[far[6]] ? i : far[6];
			far[7] = px - py < x[far[7]] - y[far[7]] ? i : far[7];
		}
		int n = 0;
		for (int i = 0; i < count; i++)
		{
			boolean inside = true;
			for (int k = 0; k < 8 && inside; k++)
			{
				final int a = far[k], b = far[k + 1 & 7];
				inside = a == b || turn(a, b, i) > 0;
			}
			if (!inside)
			{
				if (n == order.length)
				{
					order = Arrays.copyOf(order, n * 2);
				}
				// By x, as an int in the same order
				final int bits = Float.floatToRawIntBits(x[i] + 0f);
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
