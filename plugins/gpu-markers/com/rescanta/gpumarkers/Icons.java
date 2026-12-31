package com.rescanta.gpumarkers;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.runelite.client.util.AsyncBufferedImage;

/** Pictures that other plugins put into the scene, side by side in one for the graphics card. */
final class Icons
{
	static final int SIDE = 512;

	/** Where a picture is. */
	static final class Place
	{
		int x, y, width, height;
	}

	private final Map<BufferedImage, Place> places = new IdentityHashMap<>();
	/** AsyncBufferedImages whose pixels arrived after they were placed. */
	private final Queue<BufferedImage> reloaded = new ConcurrentLinkedQueue<>();
	/** Colours multiplied by their opacity. Null until there is one. */
	private BufferedImage all;
	private int rowX, rowY, rowHeight;
	private boolean overflowed, fresh;

	/** Null for one that does not fit at all. */
	Place place(BufferedImage image)
	{
		Place p = places.get(image);
		if (p == null)
		{
			final int width = image.getWidth(), height = image.getHeight();
			// An empty pixel around each, or its neighbour shines through at the edge
			if (width + 1 > SIDE || height + 1 > SIDE)
			{
				return null;
			}
			if (all == null)
			{
				all = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_ARGB_PRE);
			}
			if (rowX + width + 1 > SIDE)
			{
				rowX = 0;
				rowY += rowHeight;
				rowHeight = 0;
			}
			final Graphics2D g = all.createGraphics();
			if (rowY + height + 1 > SIDE)
			{
				// Hundreds of pictures: start over, as Letters does
				g.setComposite(AlphaComposite.Clear);
				g.fillRect(0, 0, SIDE, SIDE);
				g.setComposite(AlphaComposite.SrcOver);
				places.clear();
				rowX = rowY = rowHeight = 0;
				overflowed = true;
			}
			g.drawImage(image, rowX, rowY, null);
			g.dispose();
			places.put(image, p = new Place());
			p.x = rowX;
			p.y = rowY;
			p.width = width;
			p.height = height;
			rowX += width + 1;
			rowHeight = Math.max(rowHeight, height + 1);
			fresh = true;
			if (image instanceof AsyncBufferedImage)
			{
				((AsyncBufferedImage) image).onLoaded(() -> reloaded.add(image));
			}
		}
		return p;
	}

	/** Whether places given out before are no longer good. Only once each time. */
	boolean overflowed()
	{
		final boolean was = overflowed;
		overflowed = false;
		return was;
	}

	/** Whether there is a new one since the last time. */
	boolean fresh()
	{
		BufferedImage image;
		Graphics2D g = null;
		while ((image = reloaded.poll()) != null)
		{
			final Place p = places.get(image);
			if (p != null && all != null)
			{
				if (g == null)
				{
					g = all.createGraphics();
					g.setComposite(AlphaComposite.Src);
				}
				g.drawImage(image, p.x, p.y, null);
				fresh = true;
			}
		}
		if (g != null)
		{
			g.dispose();
		}
		final boolean was = fresh;
		fresh = false;
		return was;
	}

	/** ARGB, row by row; null while there are none. */
	int[] pixels()
	{
		return all == null ? null : ((DataBufferInt) all.getRaster().getDataBuffer()).getData();
	}
}
