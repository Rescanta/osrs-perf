package com.rescanta.perf;

import java.io.PrintWriter;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import net.runelite.client.RuneLite;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;

/**
 * Turns plugins on and off in the running client, as a click in the plugin list does. Loaded into it by
 * scripts/plugins.sh with a folder as its argument, where the file "args" has one argument a line and "result" gets
 * the answer. name=on, name=off, or a name alone to report. Or --stop and names to stop those, --only and names to
 * stop all others, both without saving, and --restore to undo them.
 */
public class PluginSwitch
{
	/** By class, not by the name in the list. Their logs are wanted in every session (AGENTS.md). */
	private static final Set<String> ALWAYS_ON = Set.of("com.rescanta.doommetrics.DoomMetricsPlugin",
		"com.demoniclarvatracker.DemonicLarvaTrackerPlugin", "com.rescanta.perf.PerfRecorderPlugin");

	public static void agentmain(String args, Instrumentation unused) throws Exception
	{
		String[] a = Files.readAllLines(Paths.get(args, "args")).toArray(new String[0]);
		try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Paths.get(args, "result"))))
		{
			SwingUtilities.invokeAndWait(() ->
			{
				if (a[0].startsWith("--"))
				{
					try
					{
						temporary(a, out);
					}
					catch (Throwable e)
					{
						out.println("failed, " + e);
					}
					return;
				}
				for (int i = 0; i < a.length; i++)
				{
					String[] p = a[i].split("=");
					try
					{
						out.println(set(p[0], p.length > 1 ? p[1] : null));
					}
					catch (Throwable e)
					{
						out.println(p[0] + ": failed, " + e);
					}
				}
			});
		}
	}

	/** The saved setting stays as it is, so it also tells which plugins to start again. */
	private static void temporary(String[] a, PrintWriter out)
	{
		boolean restore = a[0].equals("--restore");
		boolean only = a[0].equals("--only");
		if (!restore && !only && !a[0].equals("--stop"))
		{
			throw new IllegalArgumentException("unknown " + a[0]);
		}
		Set<String> names = Arrays.stream(a).skip(1).map(String::toLowerCase).collect(Collectors.toSet());
		PluginManager manager = RuneLite.getInjector().getInstance(PluginManager.class);
		List<String> changed = new ArrayList<>();
		List<String> kept = new ArrayList<>();
		for (Plugin plugin : new ArrayList<>(manager.getPlugins()))
		{
			PluginDescriptor descriptor = plugin.getClass().getAnnotation(PluginDescriptor.class);
			String name = descriptor.name();
			boolean active = manager.isPluginActive(plugin);
			try
			{
				if (restore)
				{
					if (!active && manager.isPluginEnabled(plugin) && manager.startPlugin(plugin))
					{
						changed.add(name);
					}
				}
				else if (active && (descriptor.hidden() || ALWAYS_ON.contains(plugin.getClass().getName())
					|| names.contains(name.toLowerCase()) == only))
				{
					kept.add(name);
				}
				else if (active && manager.stopPlugin(plugin))
				{
					changed.add(name);
				}
			}
			catch (Throwable e)
			{
				out.println(name + ": failed, " + e);
			}
		}
		if (only)
		{
			out.println("Kept " + kept.size() + ": " + String.join(", ", kept));
		}
		out.println((restore ? "Started " : "Stopped ") + changed.size() + ": " + String.join(", ", changed));
	}

	private static String set(String name, String to) throws Exception
	{
		PluginManager manager = RuneLite.getInjector().getInstance(PluginManager.class);
		for (Plugin plugin : manager.getPlugins())
		{
			if (!plugin.getClass().getAnnotation(PluginDescriptor.class).name().equalsIgnoreCase(name))
			{
				continue;
			}

			boolean before = manager.isPluginActive(plugin);
			if ("on".equals(to))
			{
				manager.setPluginEnabled(plugin, true);
				manager.startPlugin(plugin);
			}
			else if ("off".equals(to) && ALWAYS_ON.contains(plugin.getClass().getName()))
			{
				return name + ": must stay on";
			}
			else if ("off".equals(to))
			{
				manager.setPluginEnabled(plugin, false);
				manager.stopPlugin(plugin);
			}
			else if (to != null)
			{
				return name + ": expected on or off, got " + to;
			}
			return name + ": " + word(before) + " -> " + word(manager.isPluginActive(plugin));
		}
		return name + ": no such plugin";
	}

	private static String word(boolean on)
	{
		return on ? "on" : "off";
	}
}
