package com.rescanta.gpumarkers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * What the graphics card draws, one record a piece: a fill (one tile) or half a line (one side of a tile side).
 * Record: a, b, before, after as three floats each, three floats of width, ARGB. See marks.vert.
 */
final class Pieces
{
	static final int SIZE = 64;
	/** In place of the neighbour's width: the line ends here. */
	static final float END = -1;

	private ByteBuffer buffer = allocate(256);
	private ByteBuffer view = buffer.duplicate().order(ByteOrder.nativeOrder());

	private static ByteBuffer allocate(int pieces)
	{
		return ByteBuffer.allocateDirect(pieces * SIZE).order(ByteOrder.nativeOrder());
	}

	void clear()
	{
		buffer.clear();
	}

	int count()
	{
		return buffer.position() / SIZE;
	}

	private void room()
	{
		if (buffer.remaining() < SIZE)
		{
			final ByteBuffer more = allocate(buffer.capacity() / SIZE * 2);
			buffer.flip();
			more.put(buffer);
			buffer = more;
			view = buffer.duplicate().order(ByteOrder.nativeOrder());
		}
	}

	private void point(float x, float y, float z)
	{
		buffer.putFloat(x).putFloat(y).putFloat(z);
	}

	/** Corners south-west, south-east, north-west, north-east as x, height, y. */
	void fill(float[] sw, float[] se, float[] nw, float[] ne, int argb)
	{
		room();
		point(sw[0], sw[1], sw[2]);
		point(se[0], se[1], se[2]);
		point(nw[0], nw[1], nw[2]);
		point(ne[0], ne[1], ne[2]);
		buffer.putFloat(0).putFloat(0).putFloat(0).putInt(argb);
	}

	/**
	 * The half on one side of the line from a to b. atA and atB: the other ends of the lines that come next around
	 * a and b on this side, and how wide their halves facing this one are; END if there is no other line.
	 */
	void half(float[] a, float[] b, float[] atA, float[] atB, boolean left, float width, float widthAtA, float widthAtB, int argb)
	{
		room();
		point(a[0], a[1], a[2]);
		point(b[0], b[1], b[2]);
		point(atA[0], atA[1], atA[2]);
		point(atB[0], atB[1], atB[2]);
		buffer.putFloat(left ? width : -width).putFloat(widthAtA).putFloat(widthAtB).putInt(argb);
	}

	ByteBuffer finished()
	{
		view.clear().limit(buffer.position());
		return view;
	}
}
