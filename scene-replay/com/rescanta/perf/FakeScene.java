package com.rescanta.perf;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/** A made-up recording: hills, houses and a few figures. For testing without the game. */
final class FakeScene
{
	private static final int TILES = 184, OFFSET = 40;

	private final Random random = new Random(4);
	private int[] out = new int[1 << 16];
	private int n;

	/** Negative is up, as in the game. */
	static int height(int x, int y)
	{
		final int hill = (int) (-60 * Math.sin(x * .35) * Math.cos(y * .3) - 20 * Math.sin(x * .9 + y * .7));
		return x >= 60 && x < 68 && y >= 48 && y < 58 ? -240 : hill;
	}

	private void vertex(int x, int y, int z, int hsl)
	{
		if (n + 5 > out.length)
		{
			out = java.util.Arrays.copyOf(out, out.length * 2);
		}
		out[n++] = x & 0xFFFF | y << 16;
		out[n++] = z & 0xFFFF;
		out[n++] = hsl;
		out[n++] = 0;
		out[n++] = 0;
	}

	private static int hsl(int h, int s, int l)
	{
		return h << 10 | s << 7 | l;
	}

	private void box(int x, int z, int bottom, int half, int tall, int h, int s, int l)
	{
		final int[][] sides = {{-1, -1, 1, -1}, {1, -1, 1, 1}, {1, 1, -1, 1}, {-1, 1, -1, -1}};
		for (int i = 0; i < 4; i++)
		{
			final int x0 = x + sides[i][0] * half, z0 = z + sides[i][1] * half, x1 = x + sides[i][2] * half, z1 = z + sides[i][3] * half;
			final int c = hsl(h, s, l - 8 + 6 * i);
			vertex(x0, bottom, z0, c);
			vertex(x1, bottom - tall, z1, c);
			vertex(x1, bottom, z1, c);
			vertex(x0, bottom, z0, c);
			vertex(x0, bottom - tall, z0, c);
			vertex(x1, bottom - tall, z1, c);
		}
		final int c = hsl(h, s, l + 12), top = bottom - tall;
		vertex(x - half, top, z - half, c);
		vertex(x + half, top, z + half, c);
		vertex(x + half, top, z - half, c);
		vertex(x - half, top, z - half, c);
		vertex(x - half, top, z + half, c);
		vertex(x + half, top, z + half, c);
	}

	private int[] take()
	{
		final int[] a = java.util.Arrays.copyOf(out, n);
		n = 0;
		return a;
	}

	private static void ints(DataOutputStream o, int[] a) throws IOException
	{
		o.writeInt(a.length);
		final ByteBuffer b = ByteBuffer.allocate(a.length * 4);
		b.asIntBuffer().put(a);
		o.write(b.array());
	}

	private static DataOutputStream open(Path p) throws IOException
	{
		return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(p)));
	}

	static void write(Path dir) throws IOException
	{
		new FakeScene().all(dir);
	}

	private void all(Path dir) throws IOException
	{
		final Path map = Files.createDirectories(dir.resolve("map-000")), shot = Files.createDirectories(dir.resolve("shot-001"));
		final int[][] light = new int[TILES + 1][TILES + 1];
		for (int[] l : light)
		{
			for (int i = 0; i < l.length; i++)
			{
				l[i] = 40 + random.nextInt(8);
			}
		}
		try (DataOutputStream o = open(map.resolve("zones.bin")))
		{
			o.writeInt(23 * 23);
			for (int x = 0; x < 23; x++)
			{
				for (int z = 0; z < 23; z++)
				{
					for (int i = 0; i < 64; i++)
					{
						final int tx = i % 8, tz = i / 8, sx = x * 8 + tx - OFFSET, sz = z * 8 + tz - OFFSET;
						final int[][] corners = {{1, 1}, {0, 1}, {1, 0}, {0, 0}, {1, 0}, {0, 1}};
						for (int[] c : corners)
						{
							vertex((tx + c[0]) * 128, height(sx + c[0], sz + c[1]), (tz + c[1]) * 128, hsl(18, 2, light[sx + c[0] + OFFSET][sz + c[1] + OFFSET]));
						}
					}
					for (int i = 0; i < 3; i++)
					{
						final int tx = 1 + random.nextInt(6), tz = 1 + random.nextInt(6), sx = x * 8 + tx - OFFSET, sz = z * 8 + tz - OFFSET;
						if (Math.abs(sx - 52) < 5 && Math.abs(sz - 53) < 5)
						{
							continue;
						}
						box(tx * 128 + 64, tz * 128 + 64, height(sx, sz) + 20, 30, 420, 6, 3, 30);
						box(tx * 128 + 64, tz * 128 + 64, height(sx, sz) - 380, 60, 220, 22, 4, 30);
					}
					final int[] data = take();
					ints(o, new int[]{x, z, data.length, data.length, data.length, data.length, 0, 0, 0, 0});
					ints(o, data);
				}
			}
		}
		try (DataOutputStream o = open(map.resolve("ground.bin")))
		{
			o.writeInt(4);
			o.writeInt(TILES + 1);
			o.writeInt(TILES + 1);
			for (int p = 0; p < 4; p++)
			{
				for (int x = 0; x <= TILES; x++)
				{
					final int[] row = new int[TILES + 1];
					for (int y = 0; y <= TILES; y++)
					{
						row[y] = height(x - OFFSET, y - OFFSET) - 240 * p;
					}
					ints(o, row);
				}
			}
			o.writeInt(4);
			o.writeInt(TILES);
			o.writeInt(TILES);
			o.write(new byte[4 * TILES * TILES]);
			o.writeBoolean(false);
		}
		Files.writeString(map.resolve("meta.txt"), "base 3200 3200\ninstance false\nplane 0\nregions []\n");
		final StringBuilder marks = new StringBuilder();
		for (int i = 0; i < 7; i++)
		{
			marks.append(48 + i).append(" 57 0 ").append(0xFFBCECB8).append(" null\n").append(48 + i).append(" 51 0 ").append(0xFFBCECB8).append(" null\n");
		}
		marks.append("51 53 0 ").append(0xFFFF2020).append(" null\n51 54 0 ").append(0xFFFFFFFF).append(" Stand here\n52 52 0 ").append(0xFF00FFFF).append(" 1\n");
		Files.writeString(map.resolve("marks.txt"), marks);

		try (DataOutputStream o = open(dir.resolve("camera.bin")))
		{
			for (int i = 0; i < 2000; i++)
			{
				final double yaw = .5 + i * .002, pitch = .62 + .15 * Math.sin(i * .004), distance = 1500;
				final ByteBuffer b = ByteBuffer.allocate(96);
				b.putLong(i * 6000L).putInt(0)
					.putFloat((float) (52 * 128 + 64 + Math.sin(yaw) * Math.cos(pitch) * distance))
					.putFloat((float) (-Math.sin(pitch) * distance))
					.putFloat((float) (53 * 128 + 64 - Math.cos(yaw) * Math.cos(pitch) * distance))
					.putFloat((float) pitch).putFloat((float) yaw).putInt(700)
					.putInt(1420).putInt(860).putInt(0).putInt(0).putInt(1420).putInt(860).putInt(1888).putInt(1143)
					.putInt(0).putInt(0).putInt(3).putInt(0).putInt(52 * 128 + 64).putInt(53 * 128 + 64);
				o.write(b.array());
			}
		}

		// Figures: floats in the first three of six ints
		for (int[] at : new int[][]{{52, 53}, {54, 55}, {49, 54}, {51, 52}})
		{
			box(at[0] * 128 + 64, at[1] * 128 + 64, height(at[0], at[1]) + 8, 26, 130, 40, 4, 40);
			box(at[0] * 128 + 64, at[1] * 128 + 64, height(at[0], at[1]) - 122, 18, 42, 6, 4, 70);
		}
		final int[] zone = take(), temp = new int[zone.length / 5 * 6];
		for (int i = 0, k = 0; i < zone.length; i += 5)
		{
			temp[k++] = Float.floatToRawIntBits((short) zone[i]);
			temp[k++] = Float.floatToRawIntBits(zone[i] >> 16);
			temp[k++] = Float.floatToRawIntBits((short) zone[i + 1]);
			temp[k++] = zone[i + 2];
			temp[k++] = 0;
			temp[k++] = 0;
		}
		try (DataOutputStream o = open(shot.resolve("frame.bin")))
		{
			o.writeInt(0);
			o.writeInt(1);
			o.writeInt(0);
			o.writeInt(22);
			final float[] range = new float[22];
			range[0] = temp.length;
			range[1] = range[6] = range[11] = range[16] = 1;
			for (float f : range)
			{
				o.writeFloat(f);
			}
			ints(o, temp);
		}
		Files.writeString(shot.resolve("meta.txt"), "frame 0\nscene 0\npicture 1888 1143 16\nuniform brightness 0.8\nuniform fogDepth 1\nuniform fogColor 0.5 0.6 0.7 1.0\n"
			+ "uniform tick 0\nuniform expandedMapLoadingChunks 5\nuniform textureLightMode 1.0\nuniform smoothBanding 0.0\n");
	}
}
