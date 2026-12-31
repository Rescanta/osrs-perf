package com.rescanta.rendererstop;

import java.lang.reflect.Field;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;

/**
 * RuneLite's GPU plugin frees its memory when it stops, even while the game still loads a map into it. That damages the
 * memory of the whole process: it crashes, and the window hangs for two minutes. It happens when a login changes to a
 * profile with another renderer. See {@link LoaderGuard}.
 */
@Slf4j
@PluginDescriptor(
	name = "Safe Renderer Stop",
	description = "Lets the map finish loading before the GPU plugin stops. Changing to a profile with 117 HD could crash the client",
	tags = {"gpu", "117", "hd", "crash", "profile"}
)
public class SafeRendererStopPlugin extends Plugin
{
	private static final String GPU_PLUGIN = "net.runelite.client.plugins.gpu.GpuPlugin";

	@Inject
	private PluginManager pluginManager;

	private Plugin gpu;
	private ClientThread original;

	@Override
	protected void startUp() throws Exception
	{
		for (Plugin plugin : pluginManager.getPlugins())
		{
			if (plugin.getClass().getName().equals(GPU_PLUGIN))
			{
				guard(plugin);
				return;
			}
		}
		log.warn("No GPU plugin found");
	}

	@Override
	protected void shutDown() throws Exception
	{
		if (gpu != null)
		{
			field("clientThread").set(gpu, original);
			gpu = null;
		}
	}

	void guard(Plugin plugin) throws ReflectiveOperationException
	{
		Field thread = field("clientThread"), zones = field("nextZones"), roofs = field("nextRoofChanges");
		original = (ClientThread) thread.get(plugin);
		thread.set(plugin, new LoaderGuard(original, GPU_PLUGIN, () ->
		{
			try
			{
				zones.set(plugin, null);
				roofs.set(plugin, null);
			}
			catch (IllegalAccessException e)
			{
				log.warn("Cannot drop the map the GPU plugin had loaded", e);
			}
		}));
		gpu = plugin;
	}

	private static Field field(String name) throws ReflectiveOperationException
	{
		Field f = Class.forName(GPU_PLUGIN).getDeclaredField(name);
		f.setAccessible(true);
		return f;
	}
}
