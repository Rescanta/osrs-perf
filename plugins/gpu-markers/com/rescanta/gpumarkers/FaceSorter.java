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
		if (model.getDiameter() >= MOST_DIAMETER)
		{
			return;
		}
		placeProjected(projection, model, orientation, x, y, z);
		final byte[] priorities = byPriority ? model.getFaceRenderPriorities() : null;
		final int n = sort(facing(model), priorities != null);
		if (n == 0)
		{
			return;
		}
		write(model, priorities == null ? order : byPriority(priorities, n), n, orientation, cameraX - x, cameraY - y, cameraZ - z, opaque, clear);
	}

	/** As they come, all of them, with no regard to how transparent. */
	void plain(Model model, int orientation, int x, int y, int z, int cameraX, int cameraY, int cameraZ, IntBuffer to)
	{
		placePlain(model, orientation, x, y, z);
		writePlain(model, orientation, cameraX - x, cameraY - y, cameraZ - z, to);
	}

	private void placePlain(Model model, int orientation, int x, int y, int z)
	{
		final int n = model.getVerticesCount();
		final float[] vx = model.getVerticesX(), vy = model.getVerticesY(), vz = model.getVerticesZ();
		final long[] places = this.places;
		if (orientation == 0)
		{
			for (int i = 0, k = 0; i < n; i++, k += 2)
			{
				places[k] = Float.floatToRawIntBits(vx[i] + x) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(vy[i] + y) << 32;
				places[k + 1] = Float.floatToRawIntBits(vz[i] + z) & 0xFFFFFFFFL;
			}
		}
		else
		{
			final float sin = Perspective.SINEF[orientation], cos = Perspective.COSINEF[orientation];
			for (int i = 0, k = 0; i < n; i++, k += 2)
			{
				final float ox = vx[i], oz = vz[i];
				places[k] = Float.floatToRawIntBits(oz * sin + ox * cos + x) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(vy[i] + y) << 32;
				places[k + 1] = Float.floatToRawIntBits(oz * cos - ox * sin + z) & 0xFFFFFFFFL;
			}
		}
	}

	private void placeProjected(Projection projection, Model model, int orientation, int x, int y, int z)
	{
		final int n = model.getVerticesCount();
		final float[] vx = model.getVerticesX(), vy = model.getVerticesY(), vz = model.getVerticesZ(), p = out;
		final long[] places = this.places;
		final float[] flatX = this.flatX, flatY = this.flatY;
		final int[] distances = this.distances;
		final int middle = (int) projection.project(x, y, z, p)[2];
		boolean behind = false;
		if (orientation == 0)
		{
			for (int i = 0, k = 0; i < n; i++, k += 2)
			{
				final float ax = vx[i] + x, ay = vy[i] + y, az = vz[i] + z;
				places[k] = Float.floatToRawIntBits(ax) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(ay) << 32;
				places[k + 1] = Float.floatToRawIntBits(az) & 0xFFFFFFFFL;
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
					behind = true;
				}
			}
		}
		else
		{
			final float sin = Perspective.SINEF[orientation], cos = Perspective.COSINEF[orientation];
			for (int i = 0, k = 0; i < n; i++, k += 2)
			{
				final float ox = vx[i], oz = vz[i];
				final float ax = oz * sin + ox * cos + x, ay = vy[i] + y, az = oz * cos - ox * sin + z;
				places[k] = Float.floatToRawIntBits(ax) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(ay) << 32;
				places[k + 1] = Float.floatToRawIntBits(az) & 0xFFFFFFFFL;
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
					behind = true;
				}
			}
		}
		this.behind = behind;
	}

	private int facing(Model model)
	{
		final int faces = Math.min(model.getFaceCount(), MOST_FACES), radius = model.getRadius();
		final int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3(), color3 = model.getFaceColors3();
		final int[] facing = this.facing, depth = this.depth, distances = this.distances;
		final float[] flatX = this.flatX, flatY = this.flatY;
		int n = 0;
		if (!behind)
		{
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
			}
		}
		else
		{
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
				final int add = (side - 1 | side) >>> 31 ^ 1;
				n += add;
				if (add == 0 && (ax == BEHIND || bx == BEHIND || cx == BEHIND))
				{
					n++;
				}
			}
		}
		return n;
	}

	/** From far to near; at the same distance as they come. */
	private int sort(int n, boolean needFar)
	{
		if (n == 0)
		{
			return 0;
		}
		final int[] at = this.at, depth = this.depth, facing = this.facing, order = this.order;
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
		if (needFar)
		{
			final int[] far = this.far;
			for (int i = 0; i < n; i++)
			{
				final int d = depth[i], k = at[d]++;
				order[k] = facing[i];
				far[k] = d;
			}
		}
		else
		{
			for (int i = 0; i < n; i++)
			{
				order[at[depth[i]]++] = facing[i];
			}
		}
		Arrays.fill(at, near, last + 1, 0);
		return n;
	}

	/** The game's own rules: 0 to 9 one after another, 10 and 11 as soon as they are farther away than some of those on average. */
	private int[] byPriority(byte[] priorities, int n)
	{
		final int[] count = this.count, end = this.end, sum = this.sum, order = this.order, far = this.far, grouped = this.grouped;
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
		if (count[10] == 0 && count[11] == 0)
		{
			for (int i = 0; i < n; i++)
			{
				final int f = order[i];
				grouped[end[priorities[f]]++] = f;
			}
			return grouped;
		}
		final int[] groupedFar = this.groupedFar, sorted = this.sorted;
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

	private void writePlain(Model model, int orientation, int cameraX, int cameraY, int cameraZ, IntBuffer opaque)
	{
		final int faces = model.getFaceCount();
		final int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3();
		final int[] color1 = model.getFaceColors1(), color2 = model.getFaceColors2(), color3 = model.getFaceColors3();
		final byte[] bias = model.getFaceBias(), textureFaces = model.getTextureFaces();
		final short[] textures = model.getFaceTextures();
		final byte amount = model.getOverrideAmount();
		final int most = faces * 3 * CORNER / 4;
		if (opaque.remaining() < most)
		{
			throw new IllegalStateException("no room for " + faces + " faces");
		}
		final long firstOpaque = MemoryUtil.memAddress(opaque);
		long toOpaque = firstOpaque;
		final long[] places = this.places;
		if (amount <= 0 && textureFaces == null && textures == null && bias == null)
		{
			for (int f = 0; f < faces; f++)
			{
				int three = color3[f];
				if (three == -2)
				{
					continue;
				}
				final int one = color1[f];
				int two = color2[f];
				if (three == -1)
				{
					two = three = one;
				}
				putTri(toOpaque, places, a[f] << 1, b[f] << 1, c[f] << 1, one, two, three, 0L, SECOND, THIRD);
				toOpaque += 3 * CORNER;
			}
		}
		else
		{
			final byte hue = model.getOverrideHue(), saturation = model.getOverrideSaturation(), luminance = model.getOverrideLuminance();
			if (textureFaces != null)
			{
				prepareTextures(model, textureFaces, orientation, cameraX, cameraY, cameraZ);
			}
			for (int f = 0; f < faces; f++)
			{
				int three = color3[f];
				if (three == -2)
				{
					continue;
				}
				int one = color1[f], two = color2[f];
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
				final int more = bias == null ? 0 : (bias[f] & 255) << 16;
				long uv1 = texture & 0xFFFF, uv2 = uv1 | SECOND, uv3 = uv1 | THIRD;
				if (textureFaces != null && textureFaces[f] != -1)
				{
					corners.face(f);
					uv2 = uv1 | uv(1);
					uv3 = uv1 | uv(2);
					uv1 |= uv(0);
				}
				putTri(toOpaque, places, a[f] << 1, b[f] << 1, c[f] << 1, more | one, more | two, more | three, uv1, uv2, uv3);
				toOpaque += 3 * CORNER;
			}
		}
		opaque.position(opaque.position() + (int) (toOpaque - firstOpaque >> 2));
	}

	private void prepareTextures(Model model, byte[] textureFaces, int orientation, int cameraX, int cameraY, int cameraZ)
	{
		if (orientation != 0)
		{
			final int back = 2048 - orientation & 2047, sin = Perspective.SINE[back], cos = Perspective.COSINE[back], before = cameraX;
			cameraX = cameraZ * sin + before * cos >> 16;
			cameraZ = cameraZ * cos - before * sin >> 16;
		}
		corners.model(model, textureFaces, cameraX, cameraY, cameraZ);
	}

	/** clear is null if all go to the same place. */
	private void write(Model model, int[] order, int n, int orientation, int cameraX, int cameraY, int cameraZ, IntBuffer opaque, IntBuffer clear)
	{
		// Straight into the graphics card's buffers, which could overflow only if the GPU plugin has not made room
		final int most = n * 3 * CORNER / 4;
		if (opaque.remaining() < most || clear != null && clear.remaining() < most)
		{
			throw new IllegalStateException("no room for " + n + " faces");
		}
		final int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3();
		final int[] color1 = model.getFaceColors1(), color2 = model.getFaceColors2(), color3 = model.getFaceColors3();
		final byte[] transparencies = clear == null ? null : model.getFaceTransparencies(), bias = model.getFaceBias(), textureFaces = model.getTextureFaces();
		final short[] textures = model.getFaceTextures();
		final byte ofModel = clear == null ? 0 : model.getTransparency(), amount = model.getOverrideAmount();
		final long firstOpaque = MemoryUtil.memAddress(opaque), firstClear = clear == null ? 0 : MemoryUtil.memAddress(clear);

		if (amount <= 0 && ofModel == 0 && textureFaces == null)
		{
			if (textures == null && transparencies == null && bias == null)
			{
				writeSimple(order, n, a, b, c, color1, color2, color3, firstOpaque, firstClear, opaque, clear);
			}
			else if (transparencies == null)
			{
				writeNoTrans(order, n, a, b, c, color1, color2, color3, textures, bias, firstOpaque, firstClear, opaque, clear);
			}
			else
			{
				writeWithTrans(order, n, a, b, c, color1, color2, color3, textures, transparencies, bias, firstOpaque, firstClear, opaque, clear);
			}
			return;
		}
		writeGeneral(model, order, n, orientation, cameraX, cameraY, cameraZ, a, b, c, color1, color2, color3,
			textures, transparencies, bias, textureFaces, ofModel, amount, firstOpaque, firstClear, opaque, clear);
	}

	private void writeSimple(int[] order, int n, int[] a, int[] b, int[] c, int[] color1, int[] color2, int[] color3,
		long firstOpaque, long firstClear, IntBuffer opaque, IntBuffer clear)
	{
		final long[] places = this.places;
		long toOpaque = firstOpaque, toClear = firstClear;
		for (int i = 0; i < n; i++)
		{
			final int f = order[i];
			final int one = color1[f];
			int two = color2[f], three = color3[f];
			if (three == -1)
			{
				two = three = one;
			}
			final long to;
			if (clear == null || (one & 0xFF000000) == 0)
			{
				to = toOpaque;
				toOpaque += 3 * CORNER;
			}
			else
			{
				to = toClear;
				toClear += 3 * CORNER;
			}
			putTri(to, places, a[f] << 1, b[f] << 1, c[f] << 1, one, two, three, 0L, SECOND, THIRD);
		}
		opaque.position(opaque.position() + (int) (toOpaque - firstOpaque >> 2));
		if (clear != null)
		{
			clear.position(clear.position() + (int) (toClear - firstClear >> 2));
		}
	}

	private void writeNoTrans(int[] order, int n, int[] a, int[] b, int[] c, int[] color1, int[] color2, int[] color3,
		short[] textures, byte[] bias, long firstOpaque, long firstClear, IntBuffer opaque, IntBuffer clear)
	{
		final long[] places = this.places;
		long toOpaque = firstOpaque, toClear = firstClear;
		for (int i = 0; i < n; i++)
		{
			final int f = order[i];
			final int one = color1[f];
			int two = color2[f], three = color3[f];
			if (three == -1)
			{
				two = three = one;
			}
			final int more = bias == null ? 0 : (bias[f] & 255) << 16;
			final long uv1 = textures == null ? 0L : textures[f] + 1 & 0xFFFF;
			final long to;
			if (clear == null || (one & 0xFF000000) == 0)
			{
				to = toOpaque;
				toOpaque += 3 * CORNER;
			}
			else
			{
				to = toClear;
				toClear += 3 * CORNER;
			}
			putTri(to, places, a[f] << 1, b[f] << 1, c[f] << 1, more | one, more | two, more | three, uv1, uv1 | SECOND, uv1 | THIRD);
		}
		opaque.position(opaque.position() + (int) (toOpaque - firstOpaque >> 2));
		if (clear != null)
		{
			clear.position(clear.position() + (int) (toClear - firstClear >> 2));
		}
	}

	private void writeWithTrans(int[] order, int n, int[] a, int[] b, int[] c, int[] color1, int[] color2, int[] color3,
		short[] textures, byte[] transparencies, byte[] bias, long firstOpaque, long firstClear, IntBuffer opaque, IntBuffer clear)
	{
		final long[] places = this.places;
		long toOpaque = firstOpaque, toClear = firstClear;
		for (int i = 0; i < n; i++)
		{
			final int f = order[i];
			final int one = color1[f];
			int two = color2[f], three = color3[f];
			if (three == -1)
			{
				two = three = one;
			}
			final int more = (transparencies[f] & 255) << 24 | (bias == null ? 0 : (bias[f] & 255) << 16);
			final long uv1 = textures == null ? 0L : textures[f] + 1 & 0xFFFF;
			final long to;
			if (((more | one) & 0xFF000000) == 0)
			{
				to = toOpaque;
				toOpaque += 3 * CORNER;
			}
			else
			{
				to = toClear;
				toClear += 3 * CORNER;
			}
			putTri(to, places, a[f] << 1, b[f] << 1, c[f] << 1, more | one, more | two, more | three, uv1, uv1 | SECOND, uv1 | THIRD);
		}
		opaque.position(opaque.position() + (int) (toOpaque - firstOpaque >> 2));
		clear.position(clear.position() + (int) (toClear - firstClear >> 2));
	}

	private void writeGeneral(Model model, int[] order, int n, int orientation, int cameraX, int cameraY, int cameraZ,
		int[] a, int[] b, int[] c, int[] color1, int[] color2, int[] color3, short[] textures, byte[] transparencies, byte[] bias,
		byte[] textureFaces, byte ofModel, byte amount, long firstOpaque, long firstClear, IntBuffer opaque, IntBuffer clear)
	{
		final byte hue = model.getOverrideHue(), saturation = model.getOverrideSaturation(), luminance = model.getOverrideLuminance();
		if (textureFaces != null)
		{
			prepareTextures(model, textureFaces, orientation, cameraX, cameraY, cameraZ);
		}
		final long[] places = this.places;
		long toOpaque = firstOpaque, toClear = firstClear;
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
			putTri(to, places, a[f] << 1, b[f] << 1, c[f] << 1, more | one, more | two, more | three, uv1, uv2, uv3);
		}
		opaque.position(opaque.position() + (int) (toOpaque - firstOpaque >> 2));
		if (clear != null)
		{
			clear.position(clear.position() + (int) (toClear - firstClear >> 2));
		}
	}

	private static void putTri(long to, long[] places, int ka, int kb, int kc, int c1, int c2, int c3, long uv1, long uv2, long uv3)
	{
		MemoryUtil.memPutLong(to, places[ka]);
		MemoryUtil.memPutLong(to + 8, places[ka + 1] | (long) c1 << 32);
		MemoryUtil.memPutLong(to + 16, uv1);
		MemoryUtil.memPutLong(to + CORNER, places[kb]);
		MemoryUtil.memPutLong(to + CORNER + 8, places[kb + 1] | (long) c2 << 32);
		MemoryUtil.memPutLong(to + CORNER + 16, uv2);
		MemoryUtil.memPutLong(to + 2 * CORNER, places[kc]);
		MemoryUtil.memPutLong(to + 2 * CORNER + 8, places[kc + 1] | (long) c3 << 32);
		MemoryUtil.memPutLong(to + 2 * CORNER + 16, uv3);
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
