package com.rescanta.perf;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;
import net.runelite.client.plugins.Plugin;
import org.slf4j.LoggerFactory;

/** Dev client with the frame recorder and a Flight Recorder profile - see with-perf.gradle. */
public class PerfMain
{
	private static final String LARVA = "com.demoniclarvatracker.DemonicLarvaTrackerPlugin";

	// Held so the recording is not collected
	private static Recording recording;

	@SuppressWarnings("unchecked")
	public static void main(String[] args) throws Exception
	{
		for (String name : new String[]{"com.rescanta.doommetrics", "com.demoniclarvatracker"})
		{
			((Logger) LoggerFactory.getLogger(name)).setLevel(Level.DEBUG);
		}

		if (System.getProperty("perf.dir") == null)
		{
			String start = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
			System.setProperty("perf.dir", Paths.get(System.getProperty("user.home"), ".local/share/osrs-perf", start).toString());
		}
		Path dir = Files.createDirectories(Paths.get(System.getProperty("perf.dir")));
		startProfile(dir);

		List<Class<? extends Plugin>> plugins = new ArrayList<>();
		plugins.add(com.rescanta.doommetrics.DoomMetricsPlugin.class);
		try
		{
			plugins.add(Class.forName(LARVA).asSubclass(Plugin.class));
		}
		catch (ClassNotFoundException e)
		{
			// started without --larva
		}
		plugins.add(PerfRecorderPlugin.class);
		plugins.add(com.rescanta.fastmarkers.FastGroundMarkersPlugin.class);
		plugins.add(com.rescanta.chatredraws.FewerChatRedrawsPlugin.class);
		plugins.add(com.rescanta.gpumarkers.GpuMarkersPlugin.class);
		plugins.add(com.rescanta.rendererstop.SafeRendererStopPlugin.class);
		plugins.add(SceneRecorderPlugin.class);
		// Lists all of these by itself
		plugins.add(com.rescanta.devpanel.DevPanelPlugin.class);
		// Patched copy. RuneLite then skips the one from the plugin hub
		plugins.add(com.github.ldavid432.cleanchat.CleanChatChannelsPlugin.class);

		ExternalPluginManager.loadBuiltin(plugins.toArray(new Class[0]));
		RuneLite.main(args);
	}

	private static void startProfile(Path dir) throws Exception
	{
		// "default" plus faster stack samples: "profile" also records allocations with
		// stacks, which costs more than it tells us here
		recording = new Recording(Configuration.getConfiguration("default"));
		recording.setName("perf");
		recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10));
		recording.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(10));
		recording.setToDisk(true);
		recording.setMaxSize(1L << 30);
		recording.setDestination(dir.resolve("client.jfr"));
		recording.setDumpOnExit(true);
		recording.start();
	}
}
