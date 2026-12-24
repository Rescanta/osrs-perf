package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.ItemLayer;
import net.runelite.api.Player;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.grounditems.GroundItemsConfig;
import net.runelite.client.plugins.grounditems.GroundItemsPlugin;
import net.runelite.client.plugins.grounditems.config.DespawnTimerMode;
import net.runelite.client.plugins.grounditems.config.ItemHighlightMode;
import net.runelite.client.plugins.grounditems.config.OwnershipFilterMode;
import net.runelite.client.plugins.grounditems.config.PriceDisplayMode;
import net.runelite.client.util.QuantityFormatter;

/**
 * RuneLite's Ground Items: names and tiles, worked out once a tick. While its hotkey is held the names are left to its
 * overlay, which then has boxes to click next to them, and always with its round timers.
 */
final class ItemMarks extends Takeover
{
	/** As the plugin has them: above the item, between two names, and how far away. */
	private static final int UP = 20, LINE = 15, REACH = 2500, TILE_WIDTH = 2, TILE_FILL = 50 << 24;
	private static final int PRIVATE = Color.GREEN.getRGB(), PUBLIC = Color.YELLOW.getRGB();

	private final Client client;
	private final GroundItemsConfig config;
	private Object plugin;
	private Collection<?> items = List.of();
	private Method updateColor, shouldDisplay, gePrice, haPrice;
	private Field hotkey, hideAll, itemLayer, ownership, color, highlighted, hidden, name, id, quantity, spawned, lasts, seen, isPrivate;

	private final List<Row> rows = new ArrayList<>();
	private final Map<LocalPoint, Integer> lines = new HashMap<>();
	private boolean stale = true, held;
	private ItemHighlightMode highlightMode = ItemHighlightMode.BOTH;
	private DespawnTimerMode timerMode = DespawnTimerMode.OFF;
	private boolean highlightTiles, textOutline;

	/** One name, or only a tile. */
	private static final class Row
	{
		private WorldView on;
		private LocalPoint at;
		private int plane, up, line, color;
		private String text;
		/** In ms, 0 without a timer. */
		private long gone, forAll;
	}

	ItemMarks(Client client, GroundItemsConfig config)
	{
		super(GroundItemsPlugin.class.getName(), "net.runelite.client.plugins.grounditems.GroundItemsOverlay", "grounditems");
		this.client = client;
		this.config = config;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.groundItems();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Class<?> item = Class.forName("net.runelite.client.plugins.grounditems.GroundItem"), type = GroundItemsPlugin.class;
		updateColor = method(type, "updateItemColor", item);
		shouldDisplay = method(type, "shouldDisplayItem", OwnershipFilterMode.class, int.class, int.class);
		hotkey = field(type, "hotKeyPressed");
		hideAll = field(type, "hideAll");
		itemLayer = field(item, "itemLayer");
		ownership = field(item, "ownership");
		color = field(item, "color");
		highlighted = field(item, "highlighted");
		hidden = field(item, "hidden");
		name = field(item, "name");
		id = field(item, "id");
		quantity = field(item, "quantity");
		// Of all of them
		gePrice = method(item, "getGePrice");
		haPrice = method(item, "getHaPrice");
		spawned = field(item, "spawnTime");
		lasts = field(item, "despawnTime");
		seen = field(item, "visibleTime");
		isPrivate = field(item, "isPrivate");
		items = ((com.google.common.collect.Table<?, ?, ?>) get(field(type, "collectedGroundItems"), from)).values();
		plugin = from;
	}

	@Override
	void stop()
	{
		items = List.of();
		plugin = null;
		rows.clear();
	}

	/** With these the overlay draws only while its hotkey is held. */
	@Override
	Set<String> muted()
	{
		return round() ? Set.of("highlightTiles") : Set.of("highlightTiles", "itemHighlightMode");
	}

	private boolean round()
	{
		return timerMode == DespawnTimerMode.PIE;
	}

	@Override
	void settings()
	{
		highlightMode = config.itemHighlightMode();
		timerMode = config.groundItemTimers();
		highlightTiles = config.highlightTiles();
		textOutline = config.textOutline();
		stale = true;
	}

	@Override
	boolean changed(boolean tick)
	{
		stale |= tick;
		return false;
	}

	private void work()
	{
		rows.clear();
		lines.clear();
		final Player player = client.getLocalPlayer();
		if (player == null || config.itemHighlightMode() == ItemHighlightMode.NONE && !config.highlightTiles())
		{
			return;
		}
		final OwnershipFilterMode whose = config.ownershipFilterMode();
		final int account = client.getVarbitValue(VarbitID.IRONMAN);
		final boolean onlyHighlighted = config.showHighlightedOnly(), timers = config.groundItemTimers() != DespawnTimerMode.OFF;
		for (Object item : items)
		{
			final ItemLayer layer = (ItemLayer) get(itemLayer, item);
			final WorldView view = layer.getWorldView();
			// Null on another floor
			final LocalPoint at = view == null ? null : LocalPoint.fromWorld(view, layer.getWorldLocation());
			if (at == null || view.isTopLevel() && player.getWorldView() == view && player.getLocalLocation().distanceTo(at) > REACH
				|| !(boolean) call(shouldDisplay, plugin, whose, get(ownership, item), account))
			{
				continue;
			}
			call(updateColor, plugin, item);
			if (!(boolean) get(highlighted, item) && !held && ((boolean) get(hidden, item) || onlyHighlighted))
			{
				continue;
			}
			final Row row = new Row();
			row.on = view;
			row.at = at;
			row.plane = view.getPlane();
			row.up = layer.getHeight() + UP;
			row.line = lines.merge(at, 1, Integer::sum) - 1;
			row.color = ((Color) get(color, item)).getRGB();
			row.text = text(item);
			final Instant since = timers ? (Instant) get(spawned, item) : null;
			if (since != null)
			{
				row.gone = since.plus((Duration) get(lasts, item)).toEpochMilli();
				row.forAll = (boolean) get(isPrivate, item) ? Long.MAX_VALUE : since.plus((Duration) get(seen, item)).toEpochMilli();
			}
			rows.add(row);
		}
	}

	/** The plugin's: name, how many and what they are worth. */
	private String text(Object item)
	{
		final StringBuilder text = new StringBuilder((String) get(name, item));
		final int many = (int) get(quantity, item);
		if (many > 1)
		{
			text.append(" (").append(QuantityFormatter.quantityToStackSize(many)).append(')');
		}
		final PriceDisplayMode mode = config.priceDisplayMode();
		if (mode != PriceDisplayMode.OFF && (int) get(id, item) != ItemID.COINS)
		{
			final long market = ((Number) call(gePrice, item)).longValue(), alchemy = ((Number) call(haPrice, item)).longValue();
			final boolean both = mode == PriceDisplayMode.BOTH;
			price(text, both ? "GE: " : "", both || mode == PriceDisplayMode.GE ? market : 0);
			price(text, both ? "HA: " : "", both || mode == PriceDisplayMode.HA ? alchemy : 0);
		}
		return text.toString();
	}

	private static void price(StringBuilder to, String what, long price)
	{
		if (price > 0)
		{
			to.append(" (").append(what).append(QuantityFormatter.quantityToStackSize(price)).append(" gp)");
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		final boolean now = (boolean) get(hotkey, plugin);
		if (stale || now != held)
		{
			held = now;
			stale = false;
			work();
		}
		if (rows.isEmpty())
		{
			return;
		}
		final boolean tiles = highlightTiles,
			names = !held && !round() && highlightMode != ItemHighlightMode.MENU && highlightMode != ItemHighlightMode.NONE && !(boolean) get(hideAll, plugin);
		final Letters.Behind behind = textOutline ? Letters.Behind.THIN_OUTLINE : Letters.Behind.SHADOW;
		final DespawnTimerMode timer = timerMode;
		final long time = System.currentTimeMillis();
		for (int i = 0; i < rows.size(); i++)
		{
			final Row r = rows.get(i);
			if (r.on != to.view())
			{
				continue;
			}
			if (tiles)
			{
				to.area(r.plane, r.at.getX(), r.at.getY(), 1, r.color, TILE_FILL, TILE_WIDTH * scale, Layer.Style.WHOLE);
			}
			if (names)
			{
				to.label(r.plane, r.at.getX(), r.at.getY(), r.up, r.text, r.color, behind, 0, r.line * LINE);
				if (r.gone > time)
				{
					final long left = r.gone - time;
					final String rest = timer == DespawnTimerMode.TICKS ? " - " + left / 600 : " - " + left / 1000 + "." + left / 100 % 10;
					// Next to the name, which stays where it is
					to.digits(r.plane, r.at.getX(), r.at.getY(), r.up, rest, time < r.forAll ? PRIVATE : PUBLIC, behind, to.end(r.text), r.line * LINE);
				}
			}
		}
	}
}
