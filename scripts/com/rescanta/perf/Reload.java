package com.rescanta.perf;

import java.io.PrintWriter;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import net.runelite.client.RuneLite;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.events.ExternalPluginsChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginManager;

/**
 * Puts a new build of one of our plugins in place of the one in the running client. Loaded into it by
 * scripts/reload.sh with a folder as its argument: "args" has the plugin's class name, "classes" its build, and
 * "result" gets the answer. The plugin's package comes from a class loader of its own, on top of the one GPU Markers is
 * in: the Scene Recorder uses its hook. After GPU Markers itself has been replaced, the recorder has to be replaced too.
 */
public class Reload
{
	/** Our classes and files first, everything else from the client. */
	private static final class Loader extends URLClassLoader
	{
		private final String mine;

		private Loader(Path classes, String mine, ClassLoader parent) throws Exception
		{
			super(new URL[]{classes.toUri().toURL()}, parent);
			this.mine = mine;
		}

		@Override
		protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException
		{
			if (!name.startsWith(mine))
			{
				return super.loadClass(name, resolve);
			}
			synchronized (getClassLoadingLock(name))
			{
				final Class<?> c = findLoadedClass(name);
				return c == null ? findClass(name) : c;
			}
		}

		@Override
		public URL getResource(String name)
		{
			final URL here = findResource(name);
			return here == null ? super.getResource(name) : here;
		}
	}

	public static void agentmain(String folder, Instrumentation unused) throws Exception
	{
		final String name = Files.readString(Paths.get(folder, "args")).trim();
		try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Paths.get(folder, "result"))))
		{
			SwingUtilities.invokeAndWait(() ->
			{
				try
				{
					reload(name, Paths.get(folder, "classes"), out);
				}
				catch (Throwable t)
				{
					t.printStackTrace(out);
				}
			});
		}
	}

	private static void reload(String name, Path classes, PrintWriter out) throws Exception
	{
		final PluginManager manager = RuneLite.getInjector().getInstance(PluginManager.class);
		final String mine = name.substring(0, name.lastIndexOf('.') + 1);
		ClassLoader parent = RuneLite.class.getClassLoader();
		for (Plugin p : manager.getPlugins())
		{
			if (p.getClass().getSimpleName().equals("GpuMarkersPlugin") && !p.getClass().getName().startsWith(mine))
			{
				parent = p.getClass().getClassLoader();
			}
		}
		// Before the old one goes: a build that does not even load changes nothing
		final Loader loader = new Loader(classes, mine, parent);
		final Class<?> type = loader.loadClass(name);
		boolean on = false;
		for (Plugin p : new ArrayList<>(manager.getPlugins()))
		{
			if (p.getClass().getName().equals(name))
			{
				on |= manager.isPluginActive(p);
				manager.stopPlugin(p);
				manager.remove(p);
			}
		}
		final List<Plugin> loaded = manager.loadPlugins(List.of(type), null);
		manager.loadDefaultPluginConfiguration(loaded);
		for (Plugin p : loaded)
		{
			if (on)
			{
				manager.startPlugin(p);
			}
			out.println(p.getName() + " replaced, " + (manager.isPluginActive(p) ? "on" : "off"));
		}
		RuneLite.getInjector().getInstance(EventBus.class).post(new ExternalPluginsChanged());
	}
}
