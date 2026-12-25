package com.rescanta.fastmarkers;

import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.PluginChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.groundmarkers.GroundMarkerConfig;
import net.runelite.client.plugins.groundmarkers.GroundMarkerOverlay;
import net.runelite.client.plugins.groundmarkers.GroundMarkerPlugin;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayManager;

/**
 * Swaps the overlay of RuneLite's Ground Markers for a faster one while both plugins are on. Marking,
 * settings, sharing and the minimap stay with Ground Markers.
 */
@Slf4j
@PluginDescriptor(
	name = "Fast Ground Markers",
	description = "Draws the tiles of Ground Markers with less work. Ground Markers must be on",
	tags = {"tiles", "performance", "fps"},
	conflicts = "GPU Markers"
)
public class FastGroundMarkersPlugin extends Plugin
{
	@Inject
	private Client client;

	@Inject
	private ConfigManager configManager;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private PluginManager pluginManager;

	private Overlay original;
	private Overlay fast;

	@Override
	protected void startUp()
	{
		pluginManager.getPlugins().stream()
			.filter(p -> p instanceof GroundMarkerPlugin && pluginManager.isPluginActive(p))
			.forEach(this::swapIn);
	}

	@Override
	protected void shutDown()
	{
		swapOut(true);
	}

	@Subscribe
	public void onPluginChanged(PluginChanged event)
	{
		if (event.getPlugin() instanceof GroundMarkerPlugin)
		{
			if (event.isLoaded())
			{
				swapIn(event.getPlugin());
			}
			else
			{
				swapOut(false);
			}
		}
	}

	private synchronized void swapIn(Plugin groundMarkers)
	{
		if (fast != null)
		{
			return;
		}

		FastGroundMarkerOverlay overlay;
		try
		{
			overlay = new FastGroundMarkerOverlay(client, configManager.getConfig(GroundMarkerConfig.class),
				(GroundMarkerPlugin) groundMarkers, () -> SwingUtilities.invokeLater(() -> swapOut(true)));
		}
		catch (ReflectiveOperationException e)
		{
			log.warn("Ground Markers changed, leaving it alone", e);
			return;
		}
		overlayManager.removeIf(o ->
		{
			if (o instanceof GroundMarkerOverlay)
			{
				original = o;
				return true;
			}
			return false;
		});
		if (original == null)
		{
			log.warn("Ground Markers has no overlay to replace");
			return;
		}
		fast = overlay;
		overlayManager.add(fast);
		log.info("Drawing the tiles of Ground Markers");
	}

	private synchronized void swapOut(boolean restore)
	{
		if (fast == null)
		{
			return;
		}

		overlayManager.remove(fast);
		if (restore)
		{
			// It would come back on top of the lines too, being added last
			original.setPriority(FastGroundMarkerOverlay.UNDER_OTHER_MARKS);
			overlayManager.add(original);
		}
		log.info("Stopped drawing the tiles of Ground Markers, original overlay {}", restore ? "back" : "off too");
		fast = null;
		original = null;
	}
}
