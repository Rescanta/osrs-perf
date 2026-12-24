package com.rescanta.gpumarkers;

import java.awt.Color;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Tile;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.tileindicators.TileIndicatorsConfig;

/** RuneLite's Tile Indicators: the tile under the mouse, the one walked to and the one the player is on. */
final class IndicatorTiles extends Takeover
{
	private final Client client;
	private final TileIndicatorsConfig config;

	private final Look hovered = new Look(), destination = new Look(), current = new Look();

	private static final class Look
	{
		private boolean on;
		private int line, fill;
		private float width;

		private void set(boolean on, Color line, Color fill, double width)
		{
			this.on = on;
			this.line = line == null ? 0 : line.getRGB();
			this.fill = fill == null ? 0 : fill.getRGB();
			this.width = (float) width;
		}

		private void draw(Layer to, int plane, LocalPoint at, float scale)
		{
			to.area(plane, at.getX(), at.getY(), 1, line, fill, width * scale, Layer.Style.WHOLE);
		}
	}

	IndicatorTiles(Client client, TileIndicatorsConfig config)
	{
		super("net.runelite.client.plugins.tileindicators.TileIndicatorsPlugin",
			"net.runelite.client.plugins.tileindicators.TileIndicatorsOverlay", "tileindicators");
		this.client = client;
		this.config = config;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.tileIndicators();
	}

	@Override
	void start(Plugin from)
	{
	}

	@Override
	void settings()
	{
		hovered.set(config.highlightHoveredTile(), config.highlightHoveredColor(), config.hoveredTileFillColor(), config.hoveredTileBorderWidth());
		destination.set(config.highlightDestinationTile(), config.highlightDestinationColor(), config.destinationTileFillColor(), config.destinationTileBorderWidth());
		current.set(config.highlightCurrentTile(), config.highlightCurrentColor(), config.currentTileFillColor(), config.currentTileBorderWidth());
	}

	@Override
	void moving(Layer to, float scale)
	{
		final Player player = client.getLocalPlayer();
		if (player == null || client.getVarbitValue(VarbitID.CUTSCENE_STATUS) == 1)
		{
			return;
		}
		final WorldView wv = to.view();
		final int plane = wv.getPlane();
		if (hovered.on && player.getWorldView() == wv)
		{
			final Tile tile = wv.getSelectedSceneTile();
			if (tile != null)
			{
				hovered.draw(to, plane, tile.getLocalLocation(), scale);
			}
		}
		if (destination.on)
		{
			final LocalPoint at = client.getLocalDestinationLocation();
			if (at != null && at.getWorldView() == wv.getId())
			{
				destination.draw(to, plane, at, scale);
			}
		}
		if (current.on && player.getWorldView() == wv)
		{
			final LocalPoint at = LocalPoint.fromWorld(wv, player.getWorldLocation());
			if (at != null)
			{
				current.draw(to, plane, at, scale);
			}
		}
	}
}
