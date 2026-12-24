/*
 * Follows ModelUploader of RuneLite's GPU plugin, down to the order of the calculations, so that the results are the same.
 *
 * Copyright (c) 2018, Adam <Adam@sigterm.info>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.rescanta.gpumarkers;

import java.nio.IntBuffer;
import java.util.Arrays;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.Projection;
import org.lwjgl.system.MemoryUtil;

/**
 * A character's triangles for the graphics card: the same numbers in the same order as from the GPU plugin's ModelUploader,
 * in a fraction of the time. That one asks the model for 14 arrays per triangle, clears two lists for every character, writes
 * everything twice and lets the processor guess for each triangle whether it faces the camera, which it cannot.
 */
final class FaceSorter
{
	/** Of the GPU plugin: more it does not draw. */
	private static final int MOST_VERTICES = 6500, MOST_FACES = 8192, MOST_DIAMETER = 6000;
	/** Bytes of a corner. */
	static final int CORNER = 24;
	private static final float BEHIND = -5000;
	/** Of a face without a place on its texture: 0,0 then 1,0 then 0,1, in 256ths. */
	private static final long SECOND = 256L << 16, THIRD = 256L << 32;

	private final int[] distances = new int[MOST_VERTICES];
	private final float[] flatX = new float[MOST_VERTICES], flatY = new float[MOST_VERTICES];
	/** Two for each corner, as they go to the graphics card: x and y, then z with room for the colour. */
	private final long[] places = new long[MOST_VERTICES * 2];
	private boolean behind;

	/** Those facing the camera, as the model has them and how far away; then from far to near. */
	private final int[] facing = new int[MOST_FACES], depth = new int[MOST_FACES], order = new int[MOST_FACES], far = new int[MOST_FACES];
	/** How many there are at a distance, then where they go. All 0 between two models. */
	private final int[] at = new int[MOST_DIAMETER + 1];

	/** By priority, and at last in the order to draw. */
	private final int[] grouped = new int[MOST_FACES], groupedFar = new int[MOST_FACES], sorted = new int[MOST_FACES];
	private final int[] count = new int[12], end = new int[12], sum = new int[12];

	private final float[] out = new float[4];
	private final TextureCorners corners = new TextureCorners();

	/** Larger ones the GPU plugin does not draw, or only in part. */
	boolean takes(Model model)
	{
		return model.getVerticesCount() <= MOST_VERTICES && model.getFaceCount() <= MOST_FACES;
	}

	/** Sorted from back to front, those that face away left out. */
	void sorted(Projection projection, Model model, int orientation, int x, int y, int z, int cameraX, int cameraY, int cameraZ,
		IntBuffer opaque, IntBuffer clear, boolean byPriority)
	{
		place(projection, model, orientation, x, y, z);
		final int n = sort(facing(model));
		final byte[] priorities = byPriority ? model.getFaceRenderPriorities() : null;
		write(model, priorities == null ? order : byPriority(priorities, n), n, orientation, cameraX - x, cameraY - y, cameraZ - z, opaque, clear);
	}

	/** As they come, all of them, with no regard to how transparent. */
	void plain(Model model, int orientation, int x, int y, int z, int cameraX, int cameraY, int cameraZ, IntBuffer to)
	{
		place(null, model, orientation, x, y, z);
		final int faces = model.getFaceCount();
		final int[] color3 = model.getFaceColors3();
		int n = 0;
		for (int f = 0; f < faces; f++)
		{
			if (color3[f] != -2)
			{
				order[n++] = f;
			}
		}
		write(model, order, n, orientation, cameraX - x, cameraY - y, cameraZ - z, to, null);
	}

	private void place(Projection projection, Model model, int orientation, int x, int y, int z)
	{
		final int n = model.getVerticesCount();
		final float[] vx = model.getVerticesX(), vy = model.getVerticesY(), vz = model.getVerticesZ(), p = out;
		final float sin = Perspective.SINEF[orientation], cos = Perspective.COSINEF[orientation];
		final int middle = projection == null ? 0 : (int) projection.project(x, y, z, p)[2];
		boolean behind = false;
		for (int i = 0; i < n; i++)
		{
			float ax = vx[i], ay = vy[i], az = vz[i];
			if (orientation != 0)
			{
				final float before = ax;
				ax = az * sin + before * cos;
				az = az * cos - before * sin;
			}
			ax += x;
			ay += y;
			az += z;
			places[i * 2] = Float.floatToIntBits(ax) & 0xFFFFFFFFL | (long) Float.floatToIntBits(ay) << 32;
			places[i * 2 + 1] = Float.floatToIntBits(az) & 0xFFFFFFFFL;
			if (projection == null)
			{
				continue;
			}
			final float[] q = projection.project(ax, ay, az, p);
			final float depth = q[2];
			distances[i] = (int) depth - middle;
			if (depth >= 50)
			{
				flatX[i] = q[0] / depth;
				flatY[i] = q[1] / depth;
			}
			else
			{
				flatX[i] = BEHIND;
			}
			behind |= flatX[i] == BEHIND;
		}
		this.behind = behind;
	}

	private int facing(Model model)
	{
		final int faces = Math.min(model.getFaceCount(), MOST_FACES), radius = model.getRadius();
		final int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3(), color3 = model.getFaceColors3();
		final int[] facing = this.facing, depth = this.depth;
		int n = 0;
		for (int f = 0; f < faces; f++)
		{
			if (color3[f] == -2)
			{
				continue;
			}
			final int i = a[f], j = b[f], k = c[f];
			final float ax = flatX[i], bx = flatX[j], cx = flatX[k], by = flatY[j];
			final int side = Float.floatToRawIntBits((ax - bx) * (flatY[k] - by) - (cx - bx) * (flatY[i] - by));
			facing[n] = f;
			depth[n] = radius + (distances[i] + distances[j] + distances[k]) / 3;
			// About half of them do, in no order a processor could guess, so without an if: 1 where side is above 0
			n += (side - 1 | side) >>> 31 ^ 1;
			if (behind && (ax == BEHIND || bx == BEHIND || cx == BEHIND) && (n == 0 || facing[n - 1] != f))
			{
				n++;
			}
		}
		return n;
	}

	/** From far to near; at the same distance as they come. */
	private int sort(int n)
	{
		final int[] at = this.at, depth = this.depth;
		int near = MOST_DIAMETER, last = 0;
		for (int i = 0; i < n; i++)
		{
			final int d = depth[i];
			at[d]++;
			near = Math.min(near, d);
			last = Math.max(last, d);
		}
		for (int d = last, sum = 0; d >= near; d--)
		{
			final int here = at[d];
			at[d] = sum;
			sum += here;
		}
		for (int i = 0; i < n; i++)
		{
			final int d = depth[i], k = at[d]++;
			order[k] = facing[i];
			far[k] = d;
		}
		if (n > 0)
		{
			Arrays.fill(at, near, last + 1, 0);
		}
		return n;
	}

	/** The game's own rules: 0 to 9 one after another, 10 and 11 as soon as they are farther away than some of those on average. */
	private int[] byPriority(byte[] priorities, int n)
	{
		Arrays.fill(count, 0);
		Arrays.fill(sum, 0);
		for (int i = 0; i < n; i++)
		{
			final int p = priorities[order[i]];
			count[p]++;
			sum[p] += far[i];
		}
		for (int p = 0, k = 0; p < 12; p++)
		{
			end[p] = k;
			k += count[p];
		}
		for (int i = 0; i < n; i++)
		{
			final int f = order[i], k = end[priorities[f]]++;
			grouped[k] = f;
			groupedFar[k] = far[i];
		}
		int from = 0, free = end[9], k = 0;
		for (int p = 0; p < 10; p++)
		{
			if (p == 0 || p == 3 || p == 5)
			{
				final int average = p == 0 ? average(1, 2) : p == 3 ? average(3, 4) : average(6, 8);
				while (free < n && groupedFar[free] > average)
				{
					sorted[k++] = grouped[free++];
				}
			}
			System.arraycopy(grouped, from, sorted, k, count[p]);
			from += count[p];
			k += count[p];
		}
		System.arraycopy(grouped, free, sorted, k, n - free);
		return sorted;
	}

	private int average(int p, int q)
	{
		final int both = count[p] + count[q];
		return both == 0 ? 0 : (sum[p] + sum[q]) / both;
	}

	/** clear is null if all go to the same place. */
	private void write(Model model, int[] order, int n, int orientation, int cameraX, int cameraY, int cameraZ, IntBuffer opaque, IntBuffer clear)
	{
		final int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3();
		final int[] color1 = model.getFaceColors1(), color2 = model.getFaceColors2(), color3 = model.getFaceColors3();
		final byte[] transparencies = clear == null ? null : model.getFaceTransparencies(), bias = model.getFaceBias(), textureFaces = model.getTextureFaces();
		final short[] textures = model.getFaceTextures();
		final byte ofModel = clear == null ? 0 : model.getTransparency(), amount = model.getOverrideAmount();
		final byte hue = model.getOverrideHue(), saturation = model.getOverrideSaturation(), luminance = model.getOverrideLuminance();
		if (textureFaces != null)
		{
			if (orientation != 0)
			{
				final int back = 2048 - orientation & 2047, sin = Perspective.SINE[back], cos = Perspective.COSINE[back], before = cameraX;
				cameraX = cameraZ * sin + before * cos >> 16;
				cameraZ = cameraZ * cos - before * sin >> 16;
			}
			corners.model(model, textureFaces, cameraX, cameraY, cameraZ);
		}
		// Straight into the graphics card's buffers, which could overflow only if the GPU plugin has not made room
		final int most = n * 3 * CORNER / 4;
		if (opaque.remaining() < most || clear != null && clear.remaining() < most)
		{
			throw new IllegalStateException("no room for " + n + " faces");
		}
		final long firstOpaque = MemoryUtil.memAddress(opaque), firstClear = clear == null ? 0 : MemoryUtil.memAddress(clear);
		long toOpaque = firstOpaque, toClear = firstClear;
		final long[] places = this.places;
		for (int i = 0; i < n; i++)
		{
			final int f = order[i];
			int one = color1[f], two = color2[f], three = color3[f];
			if (three == -1)
			{
				two = three = one;
			}
			final int texture = textures == null ? 0 : textures[f] + 1;
			if (amount > 0 && texture == 0)
			{
				one = tinted(one, hue, saturation, luminance, amount);
				two = tinted(two, hue, saturation, luminance, amount);
				three = tinted(three, hue, saturation, luminance, amount);
			}
			int more = transparencies == null ? 0 : transparencies[f] & 255;
			if (ofModel != 0)
			{
				more = ofModel == -1 ? 255 : more < 253 ? more + ((253 - more) * (ofModel & 255) >> 8) : more;
			}
			more = more << 24 | (bias == null ? 0 : (bias[f] & 255) << 16);
			long uv1 = texture & 0xFFFF, uv2 = uv1 | SECOND, uv3 = uv1 | THIRD;
			if (textureFaces != null && textureFaces[f] != -1)
			{
				corners.face(f);
				uv2 = uv1 | uv(1);
				uv3 = uv1 | uv(2);
				uv1 |= uv(0);
			}
			// The GPU plugin looks at the first corner too
			final long to;
			if (clear == null || ((more | one) & 0xFF000000) == 0)
			{
				to = toOpaque;
				toOpaque += 3 * CORNER;
			}
			else
			{
				to = toClear;
				toClear += 3 * CORNER;
			}
			corner(to, places, a[f] * 2, more | one, uv1);
			corner(to + CORNER, places, b[f] * 2, more | two, uv2);
			corner(to + 2 * CORNER, places, c[f] * 2, more | three, uv3);
		}
		opaque.position(opaque.position() + (int) (toOpaque - firstOpaque >> 2));
		if (clear != null)
		{
			clear.position(clear.position() + (int) (toClear - firstClear >> 2));
		}
	}

	private static void corner(long to, long[] places, int k, int color, long uv)
	{
		MemoryUtil.memPutLong(to, places[k]);
		MemoryUtil.memPutLong(to + 8, places[k + 1] | (long) color << 32);
		MemoryUtil.memPutLong(to + 16, uv);
	}

	private long uv(int corner)
	{
		return ((int) (corners.u[corner] * 256f) & 0xFFFFL) << 16 | ((int) (corners.v[corner] * 256f) & 0xFFFFL) << 32;
	}

	private static int tinted(int hsl, byte toHue, byte toSaturation, byte toLuminance, byte amount)
	{
		int hue = hsl >> 10 & 63, saturation = hsl >> 7 & 7, luminance = hsl & 127;
		hue += toHue == -1 ? 0 : amount * (toHue - hue) >> 7;
		saturation += toSaturation == -1 ? 0 : amount * (toSaturation - saturation) >> 7;
		luminance += toLuminance == -1 ? 0 : amount * (toLuminance - luminance) >> 7;
		return (hue << 10 | saturation << 7 | luminance) & 65535;
	}
}
