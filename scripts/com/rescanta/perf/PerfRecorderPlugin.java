package com.rescanta.perf;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.DrawManager;
import org.slf4j.LoggerFactory;

/**
 * Writes one record per frame. frames.bin, big endian, 20 bytes: long frame start (epoch us),
 * int time to the next frame (us), int client thread CPU time in it (us), int bytes it allocated.
 * events.csv: epoch us, kind, value. scripts.csv: for frames that ran game scripts for 3 ms or more, epoch us
 * of the frame start, their total time (us), then the longest as id:us:runs, without the scripts they call.
 * Everything is written off the client thread.
 */
@Slf4j
@PluginDescriptor(name = "Perf Recorder", description = "Records frame times for scripts/report.py")
public class PerfRecorderPlugin extends Plugin
{
	private static final int RECORD = 20;
	private static final int CHUNK = 256 * RECORD;
	private static final int SCRIPTS_FROM = 3_000_000;
	private static final int SCRIPTS_LISTED = 12;

	private final com.sun.management.ThreadMXBean threads =
		(com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private DrawManager drawManager;

	private final Runnable frameListener = this::onFrame;

	private ExecutorService writer;
	private OutputStream frames;
	private PrintWriter events;
	private ByteBuffer chunk;

	private boolean started;
	private long epochBase;
	private long nanoBase;
	private long threadId;
	private long lastNano;
	private long lastCpu;
	private long lastAlloc;
	private int lastRegion;
	private String lastFocus;

	/** Game scripts of this frame. Client thread only. */
	private final Map<Integer, long[]> scripts = new HashMap<>();
	private final int[] running = new int[64];
	private int depth;
	private long scriptMark;
	private PrintWriter scriptLog;

	@Override
	protected void startUp() throws IOException
	{
		String prop = System.getProperty("perf.dir");
		Path dir = prop != null ? Paths.get(prop) : Paths.get(System.getProperty("user.home"), ".local/share/osrs-perf",
			LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")));
		Files.createDirectories(dir);
		// A restart from the plugin list appends
		frames = new BufferedOutputStream(Files.newOutputStream(dir.resolve("frames.bin"),
			java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND));
		events = new PrintWriter(Files.newBufferedWriter(dir.resolve("events.csv"), StandardCharsets.UTF_8,
			java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND));
		scriptLog = new PrintWriter(Files.newBufferedWriter(dir.resolve("scripts.csv"), StandardCharsets.UTF_8,
			java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND));
		writer = Executors.newSingleThreadExecutor(r ->
		{
			Thread t = new Thread(r, "Perf writer");
			t.setDaemon(true);
			return t;
		});
		chunk = ByteBuffer.allocate(CHUNK);
		started = false;
		lastRegion = -1;
		lastFocus = null;
		lastNano = 0;
		// Later changes come as events, this one may be over already
		event("state", client.getGameState());
		drawManager.registerEveryFrameListener(frameListener);
		log.info("Recording performance to {}, debug logs: doommetrics {}, larva tracker {}", dir,
			LoggerFactory.getLogger("com.rescanta.doommetrics.CombatWatcher").isDebugEnabled(),
			LoggerFactory.getLogger("com.demoniclarvatracker.DemonicLarvaTrackerPlugin").isDebugEnabled());
	}

	@Override
	protected void shutDown()
	{
		drawManager.unregisterEveryFrameListener(frameListener);
		clientThread.invoke(this::close);
	}

	private void close()
	{
		if (writer == null)
		{
			return;
		}
		flush();
		OutputStream f = frames;
		PrintWriter e = events;
		PrintWriter sl = scriptLog;
		writer.execute(() ->
		{
			sl.close();
			try
			{
				f.close();
			}
			catch (IOException ex)
			{
				log.warn("closing frames", ex);
			}
			e.close();
		});
		writer.shutdown();
		try
		{
			writer.awaitTermination(2, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex)
		{
			Thread.currentThread().interrupt();
		}
		writer = null;
	}

	private static long epochMicros()
	{
		return ChronoUnit.MICROS.between(Instant.EPOCH, Instant.now());
	}

	private long micros(long nano)
	{
		return epochBase + (nano - nanoBase) / 1000;
	}

	/** After a frame is drawn. BeforeRender is no use here: it also fires when nothing is drawn. */
	private void onFrame()
	{
		if (writer == null)
		{
			return;
		}

		long nano = System.nanoTime();
		long cpu = threads.getCurrentThreadCpuTime();
		if (!started)
		{
			started = true;
			threadId = Thread.currentThread().getId();
			anchor();
		}
		long alloc = threads.getThreadAllocatedBytes(threadId);
		if (lastNano != 0)
		{
			writeScripts(micros(lastNano));
			chunk.putLong(micros(lastNano))
				.putInt((int) Math.min(Integer.MAX_VALUE, (nano - lastNano) / 1000))
				.putInt((int) Math.min(Integer.MAX_VALUE, (cpu - lastCpu) / 1000))
				.putInt((int) Math.min(Integer.MAX_VALUE, alloc - lastAlloc));
			if (!chunk.hasRemaining())
			{
				flush();
				// Follow the wall clock, which the profile and the load samples use
				anchor();
			}
		}
		scripts.clear();
		depth = 0;
		lastNano = nano;
		lastCpu = cpu;
		lastAlloc = alloc;
	}

	private void writeScripts(long frame)
	{
		long total = 0;
		for (long[] s : scripts.values())
		{
			total += s[0];
		}
		if (total < SCRIPTS_FROM)
		{
			return;
		}
		String line = frame + "," + total / 1000 + "," + scripts.entrySet().stream()
			.sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
			.limit(SCRIPTS_LISTED)
			.map(s -> s.getKey() + ":" + s.getValue()[0] / 1000 + ":" + s.getValue()[1])
			.collect(Collectors.joining(" "));
		PrintWriter sl = scriptLog;
		writer.execute(() ->
		{
			sl.println(line);
			sl.flush();
		});
	}

	/** Gives the time since the last start or end of a script to the one that was running. */
	private void scriptTime()
	{
		long now = System.nanoTime();
		if (depth > 0 && depth <= running.length)
		{
			scripts.computeIfAbsent(running[depth - 1], id -> new long[2])[0] += now - scriptMark;
		}
		scriptMark = now;
	}

	@Subscribe(priority = Float.MAX_VALUE)
	public void onScriptPreFired(ScriptPreFired e)
	{
		scriptTime();
		if (depth < running.length)
		{
			running[depth] = e.getScriptId();
			scripts.computeIfAbsent(e.getScriptId(), id -> new long[2])[1]++;
		}
		depth++;
	}

	@Subscribe(priority = -Float.MAX_VALUE)
	public void onScriptPostFired(ScriptPostFired e)
	{
		scriptTime();
		depth = Math.max(0, depth - 1);
	}

	private void anchor()
	{
		nanoBase = System.nanoTime();
		epochBase = epochMicros();
	}

	private void flush()
	{
		ByteBuffer full = chunk;
		chunk = ByteBuffer.allocate(CHUNK);
		OutputStream f = frames;
		writer.execute(() ->
		{
			try
			{
				f.write(full.array(), 0, full.position());
				f.flush();
			}
			catch (IOException ex)
			{
				log.warn("writing frames", ex);
			}
		});
	}

	private void event(String kind, Object value)
	{
		if (writer != null)
		{
			String line = epochMicros() + "," + kind + "," + value;
			PrintWriter e = events;
			writer.execute(() ->
			{
				e.println(line);
				e.flush();
			});
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged e)
	{
		event("state", e.getGameState());
	}

	@Subscribe
	public void onGameTick(GameTick e)
	{
		event("tick", client.getTickCount());

		Player me = client.getLocalPlayer();
		if (me != null)
		{
			LocalPoint loc = me.getLocalLocation();
			if (loc != null && !me.getWorldView().isTopLevel())
			{
				WorldView top = client.getTopLevelWorldView();
				WorldEntity boat = top == null || top.worldEntities() == null ? null : top.worldEntities().byIndex(me.getWorldView().getId());
				loc = boat == null ? null : boat.transformToMainWorld(loc);
			}
			WorldPoint wp = loc == null ? null : WorldPoint.fromLocalInstance(client, loc);
			if (wp != null)
			{
				int region = wp.getRegionID();
				if (region != lastRegion)
				{
					lastRegion = region;
					event("region", region);
				}
			}
		}

		String focus = client.getCanvas().isFocusOwner() ? "yes" : "no";
		if (!focus.equals(lastFocus))
		{
			lastFocus = focus;
			event("focus", focus);
		}
	}
}
