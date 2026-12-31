package com.rescanta.gpumarkers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Pictures and arrows above everything but labels, however far away the same size on the screen. Records as Letters makes them, for labels.vert. */
final class Signs
{
	/** An arrow has no place in the picture of pictures: so far to the left of it is where its pixels are around its point. See signs.frag. */
	private static final int ARROW = 4096;
	/** The box around it: its point is 10 pixels below the place, as Quest Helper draws it. */
	private static final int LEFT = -12, TOP = -19, WIDTH = 24, HEIGHT = 30;

	private ByteBuffer records = allocate(8), view = view();

	private static ByteBuffer allocate(int signs)
	{
		return ByteBuffer.allocateDirect(signs * Letters.SIZE).order(ByteOrder.nativeOrder());
	}

	private ByteBuffer view()
	{
		return records.duplicate().order(ByteOrder.nativeOrder());
	}

	void clear()
	{
		records.clear();
	}

	int count()
	{
		return records.position() / Letters.SIZE;
	}

	ByteBuffer finished()
	{
		view.clear().limit(records.position());
		return view;
	}

	private void put(float x, float height, float y, float left, float top, float wide, float high, float atX, float atY, int argb)
	{
		if (records.remaining() < Letters.SIZE)
		{
			final ByteBuffer more = allocate(records.capacity() / Letters.SIZE * 2);
			records.flip();
			more.put(records);
			records = more;
			view = view();
		}
		records.putFloat(x).putFloat(height).putFloat(y).putFloat(left).putFloat(top).putFloat(wide).putFloat(high)
			.putFloat(atX).putFloat(atY).putFloat(1).putInt(argb);
	}

	/** Left and top: of the picture, from its place in the world, in pixels of the interface. */
	void picture(float x, float height, float y, Icons.Place p, float left, float top)
	{
		if (p != null)
		{
			put(x, height, y, left, top, p.width, p.height, p.x, p.y, -1);
		}
	}

	/** Pointing down. Higher: moved up on the screen, in pixels of the interface. */
	void arrow(float x, float height, float y, float higher, int argb)
	{
		put(x, height, y, LEFT, TOP - higher, WIDTH, HEIGHT, LEFT - ARROW, TOP, argb);
	}
}
