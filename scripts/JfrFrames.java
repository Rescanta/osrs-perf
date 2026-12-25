import java.nio.file.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.*;
import jdk.jfr.consumer.*;

/** java JfrFrames.java windows.csv file.jfr... - used by report.py. windows: start us, end us, slow|ok, sorted. */
public class JfrFrames
{
	static long[] from, to;
	static boolean[] slow;

	static int window(Instant t)
	{
		long us = ChronoUnit.MICROS.between(Instant.EPOCH, t);
		int i = Arrays.binarySearch(from, us);
		i = i >= 0 ? i : -i - 2;
		return i >= 0 && us < to[i] ? i : -1;
	}

	static final Pattern CORE = Pattern.compile("net\\.runelite\\.client\\.plugins\\.([a-z0-9_]+)\\..*");
	static final Pattern LIB = Pattern.compile("(net\\.runelite\\.rlawt|java|javax|jdk|sun|com\\.sun|org\\.lwjgl|com\\.google|org\\.slf4j|ch\\.qos|okhttp3|okio|kotlin)\\..*");

	/**
	 * Whoever is nearest the leaf and is not the JDK or a library. RuneLite's own helpers (OverlayUtil
	 * and the like) count for the plugin that called them.
	 */
	static String owner(List<RecordedFrame> stack)
	{
		boolean core = false;
		for (RecordedFrame f : stack)
		{
			String c = f.getMethod().getType().getName();
			Matcher m = CORE.matcher(c);
			if (m.matches())
			{
				return m.group(1).equals("gpu") ? "GPU plugin" : "plugin: " + m.group(1);
			}
			if (LIB.matcher(c).matches())
			{
				continue;
			}
			if (c.startsWith("net.runelite.client."))
			{
				core = true;
				continue;
			}
			// Lambdas of Jagex's "client" class are named client$$Lambda$1.2
			if (c.startsWith("net.runelite.") || c.startsWith("jagex") || c.startsWith("client$$") || !c.contains("."))
			{
				return core ? "RuneLite core" : "game code (Jagex)";
			}
			String[] p = c.split("\\.");
			return "plugin: " + String.join(".", Arrays.copyOf(p, Math.min(3, p.length - 1)));
		}
		return core ? "RuneLite core" : "JDK / libraries";
	}

	static void add(Map<String, int[]> m, String k, boolean s)
	{
		m.computeIfAbsent(k, x -> new int[2])[s ? 1 : 0]++;
	}

	static void print(String title, Map<String, int[]> m, int limit)
	{
		int[] sum = new int[2];
		m.values().forEach(v -> { sum[0] += v[0]; sum[1] += v[1]; });
		System.out.printf("%n%s (samples: %d normal, %d slow)%n  %6s %6s%n", title, sum[0], sum[1], "normal", "slow");
		m.entrySet().stream()
			.sorted((a, b) -> Integer.compare(b.getValue()[0] + b.getValue()[1], a.getValue()[0] + a.getValue()[1]))
			.limit(limit)
			.forEach(e -> System.out.printf("  %5.1f%% %5.1f%%  %s%n", 100.0 * e.getValue()[0] / Math.max(1, sum[0]),
				100.0 * e.getValue()[1] / Math.max(1, sum[1]), e.getKey()));
	}

	public static void main(String[] a) throws Exception
	{
		List<String> lines = Files.readAllLines(Paths.get(a[0]));
		int n = lines.size();
		from = new long[n];
		to = new long[n];
		slow = new boolean[n];
		for (int i = 0; i < n; i++)
		{
			String[] p = lines.get(i).split(",");
			from[i] = Long.parseLong(p[0]);
			to[i] = Long.parseLong(p[1]);
			slow[i] = p[2].equals("slow");
		}

		Map<String, int[]> threads = new HashMap<>(), owners = new HashMap<>(), leaves = new HashMap<>(), natives = new HashMap<>();
		List<Double> pauses = new ArrayList<>();
		int pausesInSlow = 0;
		for (int i = 1; i < a.length; i++)
		{
			try (RecordingFile f = new RecordingFile(Paths.get(a[i])))
			{
				while (f.hasMoreEvents())
				{
					RecordedEvent e = f.readEvent();
					String type = e.getEventType().getName();
					if (type.equals("jdk.GarbageCollection"))
					{
						int w = window(e.getStartTime());
						if (w >= 0)
						{
							pauses.add(e.getDuration("sumOfPauses").toNanos() / 1e6);
							pausesInSlow += slow[w] ? 1 : 0;
						}
						continue;
					}
					boolean nat = type.equals("jdk.NativeMethodSample");
					if (!nat && !type.equals("jdk.ExecutionSample"))
					{
						continue;
					}
					int w = window(e.getStartTime());
					RecordedThread t = e.getThread("sampledThread");
					RecordedStackTrace st = e.getStackTrace();
					if (w < 0 || t == null || st == null || st.getFrames().isEmpty())
					{
						continue;
					}
					String name = t.getJavaName() == null ? "?" : t.getJavaName().replaceAll("\\d+", "N");
					RecordedMethod top = st.getFrames().get(0).getMethod();
					String leaf = top.getType().getName() + "." + top.getName();
					if (nat)
					{
						if (name.equals("Client"))
						{
							add(natives, leaf + "  <- " + owner(st.getFrames()), slow[w]);
						}
						continue;
					}
					add(threads, name, slow[w]);
					if (name.equals("Client"))
					{
						add(owners, owner(st.getFrames()), slow[w]);
						add(leaves, leaf, slow[w]);
					}
				}
			}
		}
		print("Java work by thread", threads, 10);
		print("Client thread, by who was running", owners, 20);
		print("Client thread, hottest methods", leaves, 20);
		print("Client thread inside native calls (OpenGL, buffer swap, sleeping)", natives, 12);
		Collections.sort(pauses);
		System.out.printf("%nGarbage collections: %d, median pause %.1f ms, worst %.1f ms, %d in slow frames%n", pauses.size(),
			pauses.isEmpty() ? 0 : pauses.get(pauses.size() / 2), pauses.isEmpty() ? 0 : pauses.get(pauses.size() - 1), pausesInSlow);
	}
}
