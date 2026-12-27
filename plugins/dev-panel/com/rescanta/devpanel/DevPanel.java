package com.rescanta.devpanel;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.ScrollPaneConstants;
import javax.swing.border.EmptyBorder;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.externalplugins.ExternalPluginManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginInstantiationException;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.config.ConfigPlugin;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.DynamicGridLayout;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.SwingUtil;

/** The list. A switch does what the one in RuneLite's plugin list does, and is saved like it. */
@Slf4j
class DevPanel extends PluginPanel
{
	private static final String RECORDERS = "com.rescanta.perf";
	/** Projects of their own, which stay apart from these. */
	private static final Set<String> APART = Set.of("com.rescanta.doommetrics", "com.demoniclarvatracker");
	private static final int EDGE = 10, INSET = 7;
	private static final Color NAME_OFF = new Color(0x8A8A8A);
	private static final ImageIcon ON, OFF, SETTINGS;

	static
	{
		final BufferedImage on = ImageUtil.loadImageResource(ConfigPlugin.class, "switcher_on.png");
		ON = new ImageIcon(on);
		OFF = new ImageIcon(ImageUtil.flipImage(ImageUtil.luminanceScale(ImageUtil.grayscaleImage(on), 0.61f), true, false));
		SETTINGS = new ImageIcon(ImageUtil.loadImageResource(ConfigPlugin.class, "config_edit_icon.png"));
	}

	private final PluginManager plugins;
	private final Plugin self;
	private final Consumer<Plugin> settings;
	private final JPanel list = new JPanel(new DynamicGridLayout(0, 1, 0, 5));
	private final List<Row> rows = new ArrayList<>();

	DevPanel(PluginManager plugins, Plugin self, Consumer<Plugin> settings)
	{
		super(false);
		this.plugins = plugins;
		this.self = self;
		this.settings = settings;

		list.setBorder(new EmptyBorder(EDGE, EDGE, EDGE, EDGE));
		final JPanel north = new JPanel(new BorderLayout())
		{
			@Override
			public Dimension getPreferredSize()
			{
				return new Dimension(PANEL_WIDTH, super.getPreferredSize().height);
			}
		};
		north.add(list, BorderLayout.NORTH);
		final JScrollPane scroll = new JScrollPane(north);
		scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		setLayout(new BorderLayout());
		add(scroll, BorderLayout.CENTER);
		rebuild();
	}

	/** By where they come from, neither RuneLite nor the hub, so a new one is in the list without being named here. */
	private boolean ours(Plugin plugin)
	{
		final Class<? extends Plugin> type = plugin.getClass();
		return plugin != self && !type.getName().startsWith("net.runelite.") && ExternalPluginManager.getInternalName(type) == null
			&& !APART.contains(type.getPackageName());
	}

	private static PluginDescriptor about(Plugin plugin)
	{
		return plugin.getClass().getAnnotation(PluginDescriptor.class);
	}

	void rebuild()
	{
		list.removeAll();
		rows.clear();
		final List<Plugin> ours = plugins.getPlugins().stream().filter(this::ours)
			.sorted(Comparator.comparing(Plugin::getName, String.CASE_INSENSITIVE_ORDER)).collect(Collectors.toList());
		section("Plugins", ours.stream().filter(p -> !recorder(p)).collect(Collectors.toList()));
		section("Recorders", ours.stream().filter(DevPanel::recorder).collect(Collectors.toList()));
		refresh();
		list.revalidate();
		list.repaint();
	}

	private static boolean recorder(Plugin plugin)
	{
		return plugin.getClass().getPackageName().equals(RECORDERS);
	}

	private void section(String name, List<Plugin> members)
	{
		if (members.isEmpty())
		{
			return;
		}
		final JLabel title = new JLabel(name);
		title.setFont(FontManager.getRunescapeBoldFont());
		title.setForeground(ColorScheme.BRAND_ORANGE);
		title.setBorder(new EmptyBorder(rows.isEmpty() ? 0 : EDGE, 0, 2, 0));
		list.add(title);
		for (Plugin plugin : members)
		{
			final Row row = new Row(plugin);
			rows.add(row);
			list.add(row);
		}
	}

	void refresh()
	{
		rows.forEach(Row::refresh);
	}

	private void turn(Plugin plugin, boolean on)
	{
		plugins.setPluginEnabled(plugin, on);
		try
		{
			if (on)
			{
				plugins.startPlugin(plugin);
			}
			else
			{
				plugins.stopPlugin(plugin);
			}
		}
		catch (PluginInstantiationException e)
		{
			log.warn("Turning {} {}", plugin.getName(), on ? "on" : "off", e);
		}
		// It shows what came of it, not what was clicked
		refresh();
	}

	private final class Row extends JPanel
	{
		private final Plugin plugin;
		private final JLabel name;
		private final JToggleButton toggle = new JToggleButton(OFF);

		private Row(Plugin plugin)
		{
			super(new BorderLayout(0, 4));
			this.plugin = plugin;
			setBackground(ColorScheme.DARKER_GRAY_COLOR);
			setBorder(new EmptyBorder(INSET, INSET, INSET, INSET));

			name = new JLabel(plugin.getName());
			name.setToolTipText(plugin.getName());
			final JPanel buttons = new JPanel(new GridLayout(1, 0));
			buttons.setOpaque(false);
			if (plugins.getPluginConfigProxy(plugin) != null)
			{
				final JButton gear = new JButton(SETTINGS);
				SwingUtil.removeButtonDecorations(gear);
				gear.setPreferredSize(new Dimension(25, 16));
				gear.setToolTipText("Settings");
				gear.addActionListener(e -> settings.accept(plugin));
				buttons.add(gear);
			}
			toggle.setSelectedIcon(ON);
			SwingUtil.removeButtonDecorations(toggle);
			toggle.setPreferredSize(new Dimension(25, 16));
			toggle.addActionListener(e -> turn(plugin, toggle.isSelected()));
			buttons.add(toggle);

			final JPanel top = new JPanel(new BorderLayout());
			top.setOpaque(false);
			top.add(name, BorderLayout.CENTER);
			top.add(buttons, BorderLayout.EAST);
			add(top, BorderLayout.NORTH);
			if (!about(plugin).description().isEmpty())
			{
				add(text(about(plugin).description()), BorderLayout.CENTER);
			}
		}

		private JTextArea text(String description)
		{
			final JTextArea text = new JTextArea(description);
			text.setFont(FontManager.getRunescapeSmallFont());
			text.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
			text.setOpaque(false);
			text.setBorder(null);
			text.setEditable(false);
			text.setFocusable(false);
			text.setLineWrap(true);
			text.setWrapStyleWord(true);
			// Without a width it does not know its height
			text.setSize(PANEL_WIDTH - 2 * EDGE - 2 * INSET, Short.MAX_VALUE);
			return text;
		}

		private void refresh()
		{
			final boolean on = plugins.isPluginActive(plugin);
			toggle.setSelected(on);
			name.setForeground(on ? Color.WHITE : NAME_OFF);
			final String others = plugins.conflictsForPlugin(plugin).stream().filter(plugins::isPluginActive).map(Plugin::getName)
				.collect(Collectors.joining(", "));
			toggle.setToolTipText(on ? "Turn off" : others.isEmpty() ? "Turn on" : "Turn on. Turns off " + others);
		}
	}
}
