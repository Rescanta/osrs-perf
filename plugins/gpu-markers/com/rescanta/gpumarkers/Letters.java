package com.rescanta.gpumarkers;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.client.ui.FontManager;

/**
 * Every text, drawn once into one picture for the graphics card. Two bytes a pixel: the text and its shadow.
 * In the size of the font; the shader enlarges it without blur.
 */
final class Letters
{
	static final int WIDTH = 512;
	private static final int MOST = 4096;

	/** What is black around a text, by how far to the right and down: as the plugins draw it. */
	enum Behind
	{
		SHADOW(1, 1),
		LONG_SHADOW(1, 1, 2, 2),
		OUTLINE(0, 1, 1, 2, 0, -1, 1, 0, 2, 1, -1, 0, 1, 1),
		THIN_OUTLINE(0, 1, 0, -1, 1, 0, -1, 0),
		/** On all sides, corners too. */
		AROUND(-1, -1, 0, -1, 1, -1, -1, 0, 1, 0, -1, 1, 0, 1, 1, 1),
		/** The same with bold letters. For whole texts: their width is not that of the font. */
		BOLD_AROUND(-1, -1, 0, -1, 1, -1, -1, 0, 1, 0, -1, 1, 0, 1, 1, 1);

		private final int[] offsets;

		Behind(int... offsets)
		{
			this.offsets = offsets;
		}
	}

	/** Where a text is in the picture, and where its box starts from the middle of its baseline. */
	static final class Place
	{
		private int x, y, width, height, left, top;
	}

	private final Font font;
	/** By Behind. */
	private final List<Map<String, Place>> places = List.of(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
	private final FontMetrics metrics, boldMetrics;
	private ByteBuffer pixels = ByteBuffer.allocateDirect(WIDTH * 128 * 2);
	private int height = 128;
	private int rowX, rowY, rowHeight;
	/** Rows not on the graphics card yet. */
	private int newFrom, newTo;

	Letters(Font font)
	{
		this.font = font;
		final Graphics2D g = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
		metrics = g.getFontMetrics(font);
		boldMetrics = g.getFontMetrics(FontManager.getRunescapeBoldFont());
		g.dispose();
	}

	Font font()
	{
		return font;
	}

	int height()
	{
		return height;
	}

	/** Of a text, from its beginning to the next one's. */
	int width(String text)
	{
		return metrics.stringWidth(text);
	}

	int lineHeight()
	{
		return metrics.getHeight();
	}

	Place place(String text, Behind behind)
	{
		final Map<String, Place> of = places.get(behind.ordinal());
		Place p = of.get(text);
		if (p == null)
		{
			of.put(text, p = draw(text, behind));
		}
		return p;
	}

	private Place draw(String text, Behind behind)
	{
		final FontMetrics metrics = behind == Behind.BOLD_AROUND ? boldMetrics : this.metrics;
		final int wide = metrics.stringWidth(text);
		final Place p = new Place();
		// Room for what is behind it (+2 max shadow/outline offset) and a 1 px empty gutter on all sides
		p.width = Math.min(wide + 6, WIDTH);
		p.height = metrics.getAscent() + metrics.getDescent() + 6;
		p.left = -wide / 2 - 2;
		p.top = -metrics.getAscent() - 2;

		if (rowX + p.width > WIDTH)
		{
			rowX = 0;
			rowY += rowHeight;
			rowHeight = 0;
		}
		if (rowY + p.height > MOST)
		{
			// Thousands of texts: start over. Marks that hold a place show the wrong text until they are worked out anew
			places.forEach(Map::clear);
			rowX = rowY = rowHeight = 0;
			overflowed = true;
		}
		while (rowY + p.height > height)
		{
			grow();
		}
		p.x = rowX;
		p.y = rowY;
		rowX += p.width;
		rowHeight = Math.max(rowHeight, p.height);

		final BufferedImage image = new BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB);
		final Graphics2D g = image.createGraphics();
		g.setFont(metrics.getFont());
		g.setColor(Color.WHITE);
		g.drawString(text, 2, metrics.getAscent() + 2);
		g.dispose();
		for (int y = 0; y < p.height; y++)
		{
			for (int x = 0; x < p.width; x++)
			{
				final int at = ((p.y + y) * WIDTH + p.x + x) * 2;
				pixels.put(at, (byte) (image.getRGB(x, y) >>> 24));
				int dark = 0;
				for (int i = 0; i < behind.offsets.length; i += 2)
				{
					final int fromX = x - behind.offsets[i], fromY = y - behind.offsets[i + 1];
					if (fromX >= 0 && fromY >= 0 && fromX < p.width && fromY < p.height)
					{
						dark = Math.max(dark, image.getRGB(fromX, fromY) >>> 24);
					}
				}
				pixels.put(at + 1, (byte) dark);
			}
		}
		newFrom = newTo == 0 ? p.y : Math.min(newFrom, p.y);
		newTo = Math.max(newTo, p.y + p.height);
		return p;
	}

	private boolean overflowed;

	/** Whether places given out before are no longer good. Only once each time. */
	boolean overflowed()
	{
		final boolean was = overflowed;
		overflowed = false;
		return was;
	}

	private void grow()
	{
		final ByteBuffer more = ByteBuffer.allocateDirect(pixels.capacity() * 2);
		more.put(pixels.duplicate());
		more.clear();
		pixels = more;
		height *= 2;
	}

	/** Rows still to be sent, first and last + 1; null if there are none. */
	int[] fresh()
	{
		if (newTo == 0)
		{
			return null;
		}
		final int[] rows = {newFrom, newTo};
		newFrom = newTo = 0;
		return rows;
	}

	ByteBuffer rows(int from, int to)
	{
		final ByteBuffer b = pixels.duplicate();
		b.limit(to * WIDTH * 2).position(from * WIDTH * 2);
		return b.slice();
	}

	/** Record for the minimap: place in tiles, box around it, place in the picture, colour. */
	void put(MapSheet.Records to, float x, float y, String text, int rgb)
	{
		final Place p = place(text, Behind.SHADOW);
		to.add(x);
		to.add(y);
		// As OverlayUtil.renderTextLocation draws it: to the right of its place
		to.add(-2f);
		to.add((float) p.top);
		to.add((float) p.width);
		to.add((float) p.height);
		to.add((float) p.x);
		to.add((float) p.y);
		to.add(rgb | 0xFF000000);
	}

	/** Record for the graphics card: place in the world, box around it, place in the picture, size, colour. */
	static final int SIZE = 44;

	/** Right and higher: moved on the screen, in pixels of the font. Size: 1 is that of the font. */
	static void put(ByteBuffer to, float x, float height, float y, Place p, int argb, int right, int higher, float size)
	{
		to.putFloat(x).putFloat(height).putFloat(y);
		to.putFloat(p.left + right).putFloat(p.top - higher).putFloat(p.width).putFloat(p.height);
		to.putFloat(p.x).putFloat(p.y).putFloat(size);
		to.putInt(argb);
	}
}
