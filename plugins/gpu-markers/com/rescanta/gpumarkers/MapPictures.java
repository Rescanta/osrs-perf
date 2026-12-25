package com.rescanta.gpumarkers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.IndexedSprite;
import net.runelite.api.SpritePixels;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.worldmap.MapElementConfig;

/** The pictures on the minimap, enlarged once for the graphics card. Each gets a number and keeps it. */
final class MapPictures implements MapSheet.Pictures
{
	/** Room for each, in pixels of the game; none of its own is larger. */
	static final int ROOM = 16, SIDE = ROOM * MapArt.LARGER;
	/** Room for a boat, whose pictures are larger. */
	static final int BOAT_ROOM = 48, BOAT_SIDE = BOAT_ROOM * MapArt.LARGER;
	private static final int NONE = -1;
	/** What the game uses for boats of the kinds seen so far, by the number of their kind. */
	private static final Map<Integer, Integer> BOATS = Map.of(1, SpriteID.MINIMAP_BOAT_RAFT, 2, SpriteID.MINIMAP_BOAT_SKIFF, 3, SpriteID.MINIMAP_BOAT_SLOOP,
		10, SpriteID.MINIMAP_BOAT_SKIFF);

	private final Client client;
	private final Map<String, Integer> numbers = new HashMap<>();
	/** In rows from the top, colours multiplied by opacity. */
	final List<int[]> all = new ArrayList<>(), boats = new ArrayList<>();

	/** A picture of a boat that points up: its number, and where it lies around the middle of the boat, y upwards, as the game's pixels. */
	static final class Boat
	{
		int number, left, low, wide, high;
	}

	private final Map<Integer, Boat> boatOf = new HashMap<>();

	MapPictures(Client client)
	{
		this.client = client;
	}

	@Override
	public int symbol(int id)
	{
		final String key = "symbol " + id;
		final Integer known = numbers.get(key);
		if (known != null)
		{
			return known;
		}
		final IndexedSprite[] allSymbols = client.getMapScene();
		final IndexedSprite s = allSymbols == null || id < 0 || id >= allSymbols.length ? null : allSymbols[id];
		if (s == null)
		{
			return NONE;
		}
		final int wide = s.getOriginalWidth(), high = s.getOriginalHeight();
		final int[] argb = new int[wide * high];
		for (int y = 0; y < s.getHeight(); y++)
		{
			for (int x = 0; x < s.getWidth(); x++)
			{
				final int p = s.getPixels()[y * s.getWidth() + x] & 0xFF, toX = x + s.getOffsetX(), toY = y + s.getOffsetY();
				if (p != 0 && toX >= 0 && toY >= 0 && toX < wide && toY < high)
				{
					argb[toY * wide + toX] = 0xFF000000 | s.getPalette()[p];
				}
			}
		}
		final int number = add(argb, wide, high);
		numbers.put(key, number);
		return number;
	}

	@Override
	public int icon(int id)
	{
		final String key = "icon " + id;
		final Integer known = numbers.get(key);
		if (known != null)
		{
			return known;
		}
		final MapElementConfig element;
		try
		{
			element = client.getMapElementConfig(id);
		}
		catch (RuntimeException e)
		{
			return NONE;
		}
		final SpritePixels s = element == null ? null : element.getMapIcon(false);
		if (s == null)
		{
			return NONE;
		}
		final int number = add(colours(s), s.getWidth(), s.getHeight());
		numbers.put(key, number);
		return number;
	}

	/** Null if we do not know the game's picture of this kind, or it is not loaded yet. */
	Boat boat(int kind)
	{
		final Integer id = BOATS.get(kind);
		Boat b = id == null ? null : boatOf.get(id);
		if (id == null || b != null)
		{
			return b;
		}
		final SpritePixels[] sprites = client.getSprites(client.getIndexSprites(), id, 0);
		final SpritePixels s = sprites == null || sprites.length == 0 ? null : sprites[0];
		if (s == null)
		{
			return null;
		}
		b = new Boat();
		b.wide = s.getWidth();
		b.high = s.getHeight();
		b.left = s.getOffsetX() - s.getMaxWidth() / 2;
		b.low = s.getMaxHeight() / 2 - s.getOffsetY() - b.high;
		b.number = add(boats, BOAT_ROOM, colours(s), b.wide, b.high);
		if (b.number == NONE)
		{
			return null;
		}
		boatOf.put(id, b);
		return b;
	}

	private static int[] colours(SpritePixels s)
	{
		final int[] argb = new int[s.getWidth() * s.getHeight()];
		for (int i = 0; i < argb.length; i++)
		{
			final int p = s.getPixels()[i];
			argb[i] = p == 0 ? 0 : 0xFF000000 | p;
		}
		return argb;
	}

	private int add(int[] argb, int wide, int high)
	{
		return add(all, ROOM, argb, wide, high);
	}

	private static int add(List<int[]> to, int room, int[] argb, int wide, int high)
	{
		if (wide > room || high > room || wide * high == 0)
		{
			return NONE;
		}
		final int side = room * MapArt.LARGER;
		final int[] larger = MapArt.larger(argb, wide, high), picture = new int[side * side];
		for (int y = 0; y < high * MapArt.LARGER; y++)
		{
			System.arraycopy(larger, y * wide * MapArt.LARGER, picture, y * side, wide * MapArt.LARGER);
		}
		to.add(picture);
		return to.size() - 1;
	}
}
