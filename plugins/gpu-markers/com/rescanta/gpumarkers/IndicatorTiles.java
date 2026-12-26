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
	private final GpuMarkersConfig gpuConfig;

	private final Look hovered = new Look(), destination = new Look(), current = new Look();
	private int cornerSize = 5;

	private static final class Look
	{
		private boolean on;
		private int line, fill;
		private float width;
		private Layer.Style style = Layer.Style.WHOLE;

		private void set(boolean on, Color line, Color fill, double width, GpuMarkersConfig.TileStyle style)
		{
			this.on = on;
			this.line = line == null ? 0 : line.getRGB();
			this.fill = fill == null ? 0 : fill.getRGB();
			this.width = (float) width;
			this.style = style == GpuMarkersConfig.TileStyle.DASHED ? Layer.Style.DASHES
				: style == GpuMarkersConfig.TileStyle.CORNERS ? Layer.Style.CORNERS : Layer.Style.WHOLE;
		}

		private void draw(Layer to, int plane, LocalPoint at, float scale, int cornerSize)
		{
			to.area(plane, at.getX(), at.getY(), 1, line, fill, width * scale, style, cornerSize);
		}
	}

	IndicatorTiles(Client client, TileIndicatorsConfig config, GpuMarkersConfig gpuConfig)
	{
		super("net.runelite.client.plugins.tileindicators.TileIndicatorsPlugin",
			"net.runelite.client.plugins.tileindicators.TileIndicatorsOverlay", "tileindicators");
		this.client = client;
		this.config = config;
		this.gpuConfig = gpuConfig;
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
		cornerSize = gpuConfig.tileIndicatorCornerSize();
		hovered.set(config.highlightHoveredTile(), config.highlightHoveredColor(), config.hoveredTileFillColor(), config.hoveredTileBorderWidth(), gpuConfig.hoveredTileStyle());
		destination.set(config.highlightDestinationTile(), config.highlightDestinationColor(), config.destinationTileFillColor(), config.destinationTileBorderWidth(), gpuConfig.destinationTileStyle());
		current.set(config.highlightCurrentTile(), config.highlightCurrentColor(), config.currentTileFillColor(), config.currentTileBorderWidth(), gpuConfig.currentTileStyle());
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
				hovered.draw(to, plane, tile.getLocalLocation(), scale, cornerSize);
			}
		}
		if (destination.on)
		{
			final LocalPoint at = client.getLocalDestinationLocation();
			if (at != null && at.getWorldView() == wv.getId())
			{
				destination.draw(to, plane, at, scale, cornerSize);
			}
		}
		if (current.on && player.getWorldView() == wv)
		{
			final LocalPoint at = LocalPoint.fromWorld(wv, player.getWorldLocation());
			if (at != null)
			{
				current.draw(to, plane, at, scale, cornerSize);
			}
		}
	}
}
