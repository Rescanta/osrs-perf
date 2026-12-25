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

import java.util.Arrays;
import net.runelite.api.Model;

/**
 * Where on its texture the corners of a face are. A model gives that as a triangle for a number of faces, so what depends on
 * the triangle alone is worked out once.
 */
final class TextureCorners
{
	/** For each triangle: a corner, the normal, then the axes with what their results are multiplied with. */
	private static final int EACH = 14;
	private final float[] of = new float[256 * EACH];
	private final int[] worked = new int[256];
	private int now;

	private byte[] textureFaces;
	private float[] vx, vy, vz;
	private int[] a, b, c, texA, texB, texC;
	private float cameraX, cameraY, cameraZ;
	/** The results. */
	final float[] u = new float[3], v = new float[3];

	/** Of the model the next calls are for; from where it is seen, as if it was not turned. */
	void model(Model model, byte[] textureFaces, int cameraX, int cameraY, int cameraZ)
	{
		if (++now == 0)
		{
			Arrays.fill(worked, 0);
			now = 1;
		}
		this.textureFaces = textureFaces;
		vx = model.getVerticesX();
		vy = model.getVerticesY();
		vz = model.getVerticesZ();
		a = model.getFaceIndices1();
		b = model.getFaceIndices2();
		c = model.getFaceIndices3();
		texA = model.getTexIndices1();
		texB = model.getTexIndices2();
		texC = model.getTexIndices3();
		this.cameraX = cameraX;
		this.cameraY = cameraY;
		this.cameraZ = cameraZ;
	}

	void face(int face)
	{
		final int t = textureFaces[face] & 255, k = t * EACH;
		if (worked[t] != now)
		{
			triangle(t, k);
			worked[t] = now;
		}
		corner(0, a[face], texA[t], k);
		corner(1, b[face], texB[t], k);
		corner(2, c[face], texC[t], k);
	}

	private void triangle(int t, int k)
	{
		final int i = texA[t], j = texB[t], l = texC[t];
		final float x = vx[i], y = vy[i], z = vz[i];
		final float tx = vx[j] - x, ty = vy[j] - y, tz = vz[j] - z, bx = vx[l] - x, by = vy[l] - y, bz = vz[l] - z;
		final float nx = ty * bz - tz * by, ny = tz * bx - tx * bz, nz = tx * by - ty * bx;
		final float ux = by * nz - bz * ny, uy = bz * nx - bx * nz, uz = bx * ny - by * nx;
		final float wx = ty * nz - tz * ny, wy = tz * nx - tx * nz, wz = tx * ny - ty * nx;
		final float[] of = this.of;
		of[k] = x;
		of[k + 1] = y;
		of[k + 2] = z;
		of[k + 3] = nx;
		of[k + 4] = ny;
		of[k + 5] = nz;
		of[k + 6] = ux;
		of[k + 7] = uy;
		of[k + 8] = uz;
		of[k + 9] = 1.0F / (ux * tx + uy * ty + uz * tz);
		of[k + 10] = wx;
		of[k + 11] = wy;
		of[k + 12] = wz;
		of[k + 13] = 1.0F / (wx * bx + wy * by + wz * bz);
	}

	/** Moves the corner along the line of sight onto the triangle, then measures along its sides. */
	private void corner(int to, int vertex, int on, int k)
	{
		final float[] of = this.of;
		float x = vx[vertex], y = vy[vertex], z = vz[vertex];
		final float nx = of[k + 3], ny = of[k + 4], nz = of[k + 5];
		final float rx = cameraX - x, ry = cameraY - y, rz = cameraZ - z;
		final float scale = ((vx[on] - x) * nx + (vy[on] - y) * ny + (vz[on] - z) * nz) / (rx * nx + ry * ny + rz * nz);
		x += rx * scale;
		y += ry * scale;
		z += rz * scale;
		x -= of[k];
		y -= of[k + 1];
		z -= of[k + 2];
		u[to] = (of[k + 6] * x + of[k + 7] * y + of[k + 8] * z) * of[k + 9];
		v[to] = (of[k + 10] * x + of[k + 11] * y + of[k + 12] * z) * of[k + 13];
	}
}
