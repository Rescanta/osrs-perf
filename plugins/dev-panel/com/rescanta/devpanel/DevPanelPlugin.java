package com.rescanta.devpanel;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.MenuAction;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ExternalPluginsChanged;
import net.runelite.client.events.OverlayMenuClicked;
import net.runelite.client.events.PluginChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayMenuEntry;

/** One place in the sidebar for the plugins and recorders of this project. */
@Slf4j
@PluginDescriptor(
	name = "Dev Plugins",
	description = "A panel in the sidebar to turn the plugins and recorders of osrs-perf on and off and change their settings",
	tags = {"panel", "sidebar", "perf"}
)
public class DevPanelPlugin extends Plugin
{
	@Inject
	private ClientToolbar toolbar;

	@Inject
	private PluginManager plugins;

	@Inject
	private EventBus eventBus;

	private DevPanel panel;
	/** Null if RuneLite has changed too much for it. */
	private SettingsPages pages;
	private NavigationButton button;

	@Override
	protected void startUp()
	{
		panel = new DevPanel(plugins, this, this::settings);
		try
		{
			pages = new SettingsPages(panel);
		}
		catch (ReflectiveOperationException | RuntimeException | LinkageError e)
		{
			log.warn("Settings will open in RuneLite's own tab", e);
			pages = null;
		}
		button = NavigationButton.builder()
			.id("dev-plugins")
			.tooltip("Dev Plugins")
			.icon(icon())
			.priority(1)
			.panel(pages == null ? panel : pages.getMuxer())
			.build();
		toolbar.addNavigation(button);
	}

	@Override
	protected void shutDown()
	{
		toolbar.removeNavigation(button);
		if (pages != null)
		{
			pages.close();
		}
		pages = null;
		panel = null;
		button = null;
	}

	private void settings(Plugin plugin)
	{
		if (pages != null)
		{
			try
			{
				pages.open(plugin);
				return;
			}
			catch (ReflectiveOperationException | RuntimeException | LinkageError e)
			{
				log.warn("Settings of {} open in RuneLite's own tab", plugin.getName(), e);
			}
		}
		// What "Configure" in the menu of an overlay does
		eventBus.post(new OverlayMenuClicked(
			new OverlayMenuEntry(MenuAction.RUNELITE_OVERLAY_CONFIG, "Configure", plugin.getName()), new Overlay(plugin)
		{
			@Override
			public Dimension render(Graphics2D graphics)
			{
				return null;
			}
		}));
	}

	@Subscribe
	public void onPluginChanged(PluginChanged e)
	{
		later(DevPanel::refresh);
	}

	/** Also after scripts/reload.sh. */
	@Subscribe
	public void onExternalPluginsChanged(ExternalPluginsChanged e)
	{
		later(DevPanel::rebuild);
	}

	private void later(Consumer<DevPanel> what)
	{
		SwingUtilities.invokeLater(() ->
		{
			if (panel != null)
			{
				what.accept(panel);
			}
		});
	}

	/** Two switches, one on and one off. */
	private static BufferedImage icon()
	{
		final BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
		final Graphics2D g = icon.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(ColorScheme.BRAND_ORANGE);
		g.fillRoundRect(0, 1, 16, 6, 6, 6);
		g.setColor(new Color(0x8A8A8A));
		g.fillRoundRect(0, 9, 16, 6, 6, 6);
		g.setColor(Color.WHITE);
		g.fillOval(10, 1, 6, 6);
		g.fillOval(0, 9, 6, 6);
		g.dispose();
		return icon;
	}
}
