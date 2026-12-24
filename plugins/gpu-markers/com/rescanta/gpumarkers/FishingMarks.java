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

	private final Client client;
	private final FishingConfig config;
	private Object fishing, overlay;
	private Method getCurrent, getMinnows, getTime;
	private List<?> spots = List.of();
	private Field hidden;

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
		fishing = overlay = null;
	}

	@Override
	Set<String> muted()
	{
		return Set.of("showSpotTiles", "showSpotNames");
	}

	private Color color(NPC npc, FishingSpot spot)
	{
		if (spot == FishingSpot.MINNOW && config.showMinnowOverlay())
		{
			final Object minnow = ((Map<?, ?>) call(getMinnows, fishing)).get(npc.getIndex());
			if (minnow != null && Duration.between((Instant) call(getTime, minnow), Instant.now()).compareTo(MINNOW_WARNING) > 0)
			{
				return Color.ORANGE;
			}
		}
		return npc.getGraphic() == SpotanimID.MINNOW_FISHING_FLYINGFISH ? config.getMinnowsOverlayColor()
			: spot == FishingSpot.COMMON_TENCH && npc.getWorldLocation().distanceTo2D(client.getLocalPlayer().getWorldLocation()) <= AERIAL_REACH
			? config.getAerialOverlayColor()
			: spot == FishingSpot.HARPOONFISH && npc.getId() == NpcID.TEMPOROSS_HARPOONFISH_FISHINGSPOT_SPECIAL ? config.getHarpoonfishOverlayColor()
			: config.getOverlayColor();
	}

	@Override
	void moving(Layer to, float scale)
	{
		final boolean tiles = config.showSpotTiles(), names = config.showSpotNames();
		if (!tiles && !names || (boolean) get(hidden, overlay) || client.getLocalPlayer() == null)
		{
			return;
		}
		final Object current = config.onlyCurrentSpot() ? call(getCurrent, fishing) : null;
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
			final int color = color(npc, spot).darker().getRGB();
			if (tiles)
			{
				tile(to, npc, npc.getComposition().getSize(), false, true, color, TILE_FILL, TILE_WIDTH * scale, Layer.Style.WHOLE);
			}
			if (names)
			{
				above(to, npc, spot.getName(), color, Letters.Behind.SHADOW);
			}
		}
	}
}
