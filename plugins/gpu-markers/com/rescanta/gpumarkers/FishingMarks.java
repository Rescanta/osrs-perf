package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.NPC;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.client.game.FishingSpot;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.fishing.FishingConfig;
import net.runelite.client.plugins.fishing.FishingPlugin;

/** RuneLite's Fishing: tiles and names. Its pictures of fish and its timers stay with it. */
final class FishingMarks extends Takeover
{
	/** As the plugin has them. */
	private static final int AERIAL_REACH = 4, TILE_WIDTH = 2, TILE_FILL = 50 << 24;
	private static final Duration MINNOW_WARNING = Duration.ofSeconds(12);
	private static final int MINNOW_WARN_DARK = Color.ORANGE.darker().getRGB();

	private static final String MAP = "net.runelite.client.plugins.fishing.FishingSpotMinimapOverlay";

	private final Client client;
	private final FishingConfig config;
	private Object fishing, overlay, map;
	private Method getCurrent, getMinnows, getTime;
	private List<?> spots = List.of();
	private Field hidden, hiddenOnMap;
	private boolean showSpotTiles, showSpotNames, onlyCurrentSpot, showMinnowOverlay;
	private int minnowsDark, aerialDark, harpoonDark, overlayDark;

	FishingMarks(Client client, FishingConfig config)
	{
		super(FishingPlugin.class.getName(), "net.runelite.client.plugins.fishing.FishingSpotOverlay", "fishing");
		this.client = client;
		this.config = config;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.fishing();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Class<?> type = Class.forName(super.overlay);
		overlay = part(from, type);
		hidden = field(type, "hidden");
		final Class<?> onMap = Class.forName(MAP);
		map = part(from, onMap);
		hiddenOnMap = field(onMap, "hidden");
		getCurrent = method(FishingPlugin.class, "getCurrentSpot");
		getMinnows = method(FishingPlugin.class, "getMinnowSpots");
		getTime = method(Class.forName("net.runelite.client.plugins.fishing.MinnowSpot"), "getTime");
		// Live: the plugin adds to this one, and sorts it
		spots = (List<?>) get(field(FishingPlugin.class, "fishingSpots"), from);
		fishing = from;
	}

	@Override
	void stop()
	{
		spots = List.of();
		fishing = overlay = map = null;
	}

	@Override
	void settings()
	{
		showSpotTiles = config.showSpotTiles();
		showSpotNames = config.showSpotNames();
		onlyCurrentSpot = config.onlyCurrentSpot();
		showMinnowOverlay = config.showMinnowOverlay();
		minnowsDark = darkerRgb(config.getMinnowsOverlayColor());
		aerialDark = darkerRgb(config.getAerialOverlayColor());
		harpoonDark = darkerRgb(config.getHarpoonfishOverlayColor());
		overlayDark = darkerRgb(config.getOverlayColor());
	}

	private static int darkerRgb(Color c)
	{
		return c == null ? 0 : c.darker().getRGB();
	}

	@Override
	Set<String> muted()
	{
		return Set.of("showSpotTiles", "showSpotNames");
	}

	private int color(NPC npc, FishingSpot spot)
	{
		if (spot == FishingSpot.MINNOW && showMinnowOverlay)
		{
			final Object minnow = ((Map<?, ?>) call(getMinnows, fishing)).get(npc.getIndex());
			if (minnow != null && Duration.between((Instant) call(getTime, minnow), Instant.now()).compareTo(MINNOW_WARNING) > 0)
			{
				return MINNOW_WARN_DARK;
			}
		}
		return npc.getGraphic() == SpotanimID.MINNOW_FISHING_FLYINGFISH ? minnowsDark
			: spot == FishingSpot.COMMON_TENCH && npc.getWorldLocation().distanceTo2D(client.getLocalPlayer().getWorldLocation()) <= AERIAL_REACH
			? aerialDark
			: spot == FishingSpot.HARPOONFISH && npc.getId() == NpcID.TEMPOROSS_HARPOONFISH_FISHINGSPOT_SPECIAL ? harpoonDark
			: overlayDark;
	}

	@Override
	void moving(Layer to, float scale)
	{
		if (spots.isEmpty() || !showSpotTiles && !showSpotNames || (boolean) get(hidden, overlay) || client.getLocalPlayer() == null)
		{
			return;
		}
		final Object current = onlyCurrentSpot ? call(getCurrent, fishing) : null;
		FishingSpot before = null;
		WorldPoint place = null;
		for (int i = 0; i < spots.size(); i++)
		{
			final NPC npc = (NPC) spots.get(i);
			final FishingSpot spot = FishingSpot.findSpot(npc.getId());
			if (spot == null || current != null && current != spot || npc.getWorldView() != to.view())
			{
				continue;
			}
			// The same ones on a tile follow each other
			final WorldPoint at = npc.getWorldLocation();
			if (spot == before && at.equals(place))
			{
				continue;
			}
			before = spot;
			place = at;
			final int color = color(npc, spot);
			if (showSpotTiles && npc.getComposition() != null)
			{
				tile(to, npc, npc.getComposition().getSize(), false, true, color, TILE_FILL, TILE_WIDTH * scale, Layer.Style.WHOLE);
			}
			if (showSpotNames)
			{
				above(to, npc, spot.getName(), color, Letters.Behind.SHADOW);
			}
		}
	}

	@Override
	String mapOverlay()
	{
		return MAP;
	}

	@Override
	void onMap(MapPainter to)
	{
		if (spots.isEmpty() || (boolean) get(hiddenOnMap, map))
		{
			return;
		}
		final Object current = onlyCurrentSpot ? call(getCurrent, fishing) : null;
		for (int i = 0; i < spots.size(); i++)
		{
			final NPC npc = (NPC) spots.get(i);
			final FishingSpot spot = FishingSpot.findSpot(npc.getId());
			if (spot != null && (current == null || current == spot))
			{
				to.dot(npc.getLocalLocation(), npc.getGraphic() == SpotanimID.MINNOW_FISHING_FLYINGFISH ? minnowsDark
					: npc.getId() == NpcID.TEMPOROSS_HARPOONFISH_FISHINGSPOT_SPECIAL ? harpoonDark : overlayDark);
			}
		}
	}
}
