package com.rescanta.devpanel;

import com.google.inject.Injector;
import com.google.inject.Key;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.inject.Provider;
import net.runelite.client.RuneLite;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigDescriptor;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.MultiplexingPluginPanel;
import net.runelite.client.ui.PluginPanel;

/**
 * RuneLite's own settings pages, but in our panel. A page goes back to the plugin list it was made with, so they get a list of
 * their own, which is never shown and has our panel on top of it. The classes are not public, hence the reflection.
 */
final class SettingsPages
{
	private static final String CONFIG = "net.runelite.client.plugins.config.";

	private final Injector injector = RuneLite.getInjector();
	private final PluginManager plugins = injector.getInstance(PluginManager.class);
	private final ConfigManager configs = injector.getInstance(ConfigManager.class);
	private final Class<?> listType = Class.forName(CONFIG + "PluginListPanel"), pageType = Class.forName(CONFIG + "ConfigPanel");
	private final Constructor<?> subject;
	private final Method init;
	private final Object list;
	private final MultiplexingPluginPanel muxer;

	SettingsPages(PluginPanel panel) throws ReflectiveOperationException
	{
		final Class<?> subjectType = Class.forName(CONFIG + "PluginConfigurationDescriptor");
		subject = subjectType.getDeclaredConstructor(String.class, String.class, String[].class, Plugin.class, Config.class,
			ConfigDescriptor.class, List.class);
		subject.setAccessible(true);
		init = pageType.getDeclaredMethod("init", subjectType);
		init.setAccessible(true);
		final Method getMuxer = listType.getDeclaredMethod("getMuxer");
		getMuxer.setAccessible(true);

		list = make(listType);
		// It listens from the start, and fails at the first plugin turned on or off because it was never filled
		injector.getInstance(EventBus.class).unregister(list);
		muxer = (MultiplexingPluginPanel) getMuxer.invoke(list);
		muxer.pushState(panel);
	}

	MultiplexingPluginPanel getMuxer()
	{
		return muxer;
	}

	void close()
	{
		muxer.destroy();
	}

	void open(Plugin plugin) throws ReflectiveOperationException
	{
		final PluginDescriptor about = plugin.getClass().getAnnotation(PluginDescriptor.class);
		final Config config = plugins.getPluginConfigProxy(plugin);
		final List<String> conflicts = plugins.conflictsForPlugin(plugin).stream().map(Plugin::getName).collect(Collectors.toList());
		final Object page = make(pageType);
		init.invoke(page, subject.newInstance(about.name(), about.description(), about.tags(), plugin, config,
			configs.getConfigDescriptor(config), conflicts));
		muxer.pushState((PluginPanel) page);
	}

	/** As RuneLite makes it, except that it gets our list. */
	private Object make(Class<?> type) throws ReflectiveOperationException
	{
		for (Constructor<?> c : type.getDeclaredConstructors())
		{
			if (c.isAnnotationPresent(Inject.class))
			{
				final Type[] wanted = c.getGenericParameterTypes();
				final Object[] parts = new Object[wanted.length];
				for (int i = 0; i < parts.length; i++)
				{
					parts[i] = part(wanted[i]);
				}
				c.setAccessible(true);
				return c.newInstance(parts);
			}
		}
		throw new NoSuchMethodException("a constructor of " + type);
	}

	private Object part(Type type)
	{
		if (type == listType)
		{
			return list;
		}
		if (type instanceof ParameterizedType && ((ParameterizedType) type).getRawType() == Provider.class)
		{
			// Pages below a page, for notifications and fonts
			final Class<?> page = (Class<?>) ((ParameterizedType) type).getActualTypeArguments()[0];
			return (Provider<Object>) () ->
			{
				try
				{
					return make(page);
				}
				catch (ReflectiveOperationException e)
				{
					throw new IllegalStateException(e);
				}
			};
		}
		return injector.getInstance(Key.get(type));
	}
}
