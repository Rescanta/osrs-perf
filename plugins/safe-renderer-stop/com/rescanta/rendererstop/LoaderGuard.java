package com.rescanta.rendererstop;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.callback.ClientThread;

/**
 * Stands in for the client thread the GPU plugin was given. The game loads a map on a thread of its own, which writes
 * into memory of the graphics driver. When the plugin stops, that memory goes away, so this lets a running load finish
 * first. 117 HD does the same for itself (waitUntilIdle). A load that only begins after the stop can get no memory any
 * more, and the GPU plugin would let the game wait for it forever. That one is ended instead.
 */
@Slf4j
class LoaderGuard extends ClientThread
{
	private static final String LOADER = "Map Loader";
	private static final long MOST_NS = 10_000_000_000L;

	private final ClientThread thread;
	private final String renderer;
	/** Run on the client thread after the plugin has stopped, and before it starts. */
	private final Runnable forget;
	/** What the loader waits for the client thread to do */
	private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
	/** Client thread only */
	private boolean stopped;
	private boolean starting;

	LoaderGuard(ClientThread thread, String renderer, Runnable forget)
	{
		this.thread = thread;
		this.renderer = renderer;
		this.forget = forget;
	}

	@Override
	public void invoke(Runnable r)
	{
		if (Thread.currentThread().getName().equals(LOADER))
		{
			Request request = new Request(r);
			requests.add(request);
			thread.invoke(request);
		}
		else if (SwingUtilities.isEventDispatchThread() || fromShutDown())
		{
			// Of all the plugin does from here, only stopping takes this way (or shutDown on a failed start)
			thread.invoke(() ->
			{
				finishLoading();
				stopped = true;
				starting = false;
				r.run();
				forget.run();
			});
		}
		else
		{
			thread.invoke(r);
		}
	}

	@Override
	public void invoke(BooleanSupplier r)
	{
		if (SwingUtilities.isEventDispatchThread())
		{
			// Starting. A load that began before the last stop can still be running or have left its result
			thread.invoke(() ->
			{
				if (stopped)
				{
					finishLoading();
				}
				forget.run();
				starting = true;
				try
				{
					if (!r.getAsBoolean())
					{
						return false;
					}
					if (starting)
					{
						stopped = false;
					}
					return true;
				}
				finally
				{
					starting = false;
				}
			});
		}
		else
		{
			thread.invoke(r);
		}
	}

	@Override
	public void invokeLater(Runnable r)
	{
		thread.invokeLater(r);
	}

	@Override
	public void invokeLater(BooleanSupplier r)
	{
		thread.invokeLater(r);
	}

	@Override
	public void invokeAtTickEnd(Runnable r)
	{
		thread.invokeAtTickEnd(r);
	}

	/** Client thread. The loader needs this thread for some of its work, so that has to be done here while waiting. */
	private void finishLoading()
	{
		List<Thread> loaders = loaders();
		long start = System.nanoTime();
		boolean waited = false;
		while (loading(loaders))
		{
			waited = true;
			Request request = requests.peek();
			if (request != null)
			{
				request.run();
			}
			else if (System.nanoTime() - start > MOST_NS)
			{
				log.warn("The map is still loading after 10 s, stopping the GPU plugin anyway");
				return;
			}
			else
			{
				try
				{
					Thread.sleep(1);
				}
				catch (InterruptedException e)
				{
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
		if (waited)
		{
			log.info("Let the map finish loading before the GPU plugin stopped, {} ms", (System.nanoTime() - start) / 1_000_000);
		}
	}

	private static List<Thread> loaders()
	{
		List<Thread> found = new ArrayList<>();
		for (Thread t : Thread.getAllStackTraces().keySet())
		{
			if (t.getName().equals(LOADER))
			{
				found.add(t);
			}
		}
		return found;
	}

	private boolean loading(List<Thread> loaders)
	{
		for (Thread t : loaders)
		{
			for (StackTraceElement e : t.getStackTrace())
			{
				if (e.getClassName().equals(renderer))
				{
					return true;
				}
			}
		}
		return false;
	}

	private boolean fromShutDown()
	{
		for (StackTraceElement e : Thread.currentThread().getStackTrace())
		{
			if (e.getClassName().equals(renderer) && e.getMethodName().equals("shutDown"))
			{
				return true;
			}
		}
		return false;
	}

	/** Runs once, on the client thread: in its turn, or earlier while we wait. */
	private class Request implements Runnable
	{
		private final Thread loader = Thread.currentThread();
		private final Runnable work;

		Request(Runnable work)
		{
			this.work = work;
		}

		@Override
		public void run()
		{
			if (!requests.remove(this))
			{
				return;
			}
			if (stopped)
			{
				// The loader waits for an answer that will not come. This ends the load, which the game takes as done: its
				// own part of the map is ready by then, and the next renderer makes it load the map again
				log.info("Ended a map load for the GPU plugin, which has stopped");
				loader.interrupt();
				return;
			}
			work.run();
		}
	}
}
