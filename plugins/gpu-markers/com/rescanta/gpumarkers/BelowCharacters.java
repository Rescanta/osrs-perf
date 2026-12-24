package com.rescanta.gpumarkers;

import java.util.Set;
import net.runelite.client.plugins.Plugin;

/**
 * Improved Tile Indicators erases the marks where a character stands, face by face. Ours lie below characters
 * anyway, so it need not. Its own destination tile stays with it.
 */
final class BelowCharacters extends Takeover
{
	BelowCharacters()
	{
		super("io.leikvolle.tileindicators.ImprovedTileIndicatorsPlugin",
			"io.leikvolle.tileindicators.ImprovedTileIndicatorsOverlay", "improvedtileindicators");
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.belowCharacters();
	}

	@Override
	void start(Plugin from)
	{
	}

	@Override
	Set<String> muted()
	{
		return Set.of("overlaysBelowPlayer", "overlaysBelowNPCs");
	}
}
