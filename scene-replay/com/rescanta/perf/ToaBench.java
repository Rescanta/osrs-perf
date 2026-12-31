package com.rescanta.perf;

import com.rescanta.gpumarkers.Ground;
import com.rescanta.gpumarkers.Layer;
import com.rescanta.gpumarkers.MarkScene;
import com.rescanta.gpumarkers.Outlines;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import net.runelite.api.CollisionData;
import net.runelite.api.CollisionDataFlag;
import net.runelite.api.GameObject;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.outline.ModelOutlineRenderer;
import net.runelite.client.util.GameEventManager;
import org.mockito.Mockito;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Rooms of the hub plugin Tombs of Amascut, drawn by us and by its own overlays: pictures, and time on the client thread. Its own classes
 * decide what is shown, with a made-up room around the player. Its outlines are missing in its pictures, they need the real client.
 * MAIN=com.rescanta.perf.ToaBench run.sh RECORDING OUT TOMBS-OF-AMASCUT.jar, the jar from ~/.runelite/plugins. -Dshot=N picks the recorded picture.
 */
public final class ToaBench
{
	private static final String ROOT = "com.duckblade.osrs.toa.";

	private final ClassLoader loader;
	private final TakeoverBench.Place place;
	private final Map<String, Object> settings = new HashMap<>();
	private final Object config, raid, manager, plugin;
	private final Set<Object> components = new LinkedHashSet<>();
	private final Map<String, Object> made = new HashMap<>();
	private final int x, y;
	private final Props props;

	private Class<?> type(String name) throws ClassNotFoundException
	{
		return Class.forName(ROOT + name, true, loader);
	}

	private Object make(String name, Object... args) throws ReflectiveOperationException
	{
		for (Constructor<?> c : type(name).getDeclaredConstructors())
		{
			if (c.getParameterCount() == args.length)
			{
				c.setAccessible(true);
				final Object o = c.newInstance(args);
				made.put(name.substring(name.lastIndexOf('.') + 1), o);
				return o;
			}
		}
		throw new NoSuchMethodException(name);
	}

	private Object component(String name, Object... args) throws ReflectiveOperationException
	{
		final Object o = make("features." + name, args);
		components.add(o);
		return o;
	}

	private Object one(String type, String name) throws ReflectiveOperationException
	{
		return Stream.of(type(type).getEnumConstants()).filter(e -> ((Enum<?>) e).name().equals(name)).findFirst().orElseThrow();
	}

	private ToaBench(Path jar, TakeoverBench.Place place) throws Exception
	{
		this.place = place;
		props = new Props(place);
		x = props.x;
		y = props.y;
		loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, ToaBench.class.getClassLoader());
		config = Proxy.newProxyInstance(loader, new Class<?>[]{type("TombsOfAmascutConfig")}, (proxy, m, args) ->
			settings.containsKey(m.getName()) ? settings.get(m.getName()) : !m.isDefault() ? null
				: MethodHandles.privateLookupIn(m.getDeclaringClass(), MethodHandles.lookup()).unreflectSpecial(m, m.getDeclaringClass())
				.bindTo(proxy).invokeWithArguments(args == null ? new Object[0] : args));

		final Object client = place.bench.client;
		final EventBus bus = new EventBus();
		final OverlayManager overlays = Mockito.mock(OverlayManager.class);
		final ModelOutlineRenderer outlines = Mockito.mock(ModelOutlineRenderer.class);
		raid = make("util.RaidStateTracker", client, bus);
		final Object solver = component("het.solver.HetSolver", bus, Bench.now());
		component("het.solver.HetSolverOverlay", overlays, client, solver);
		final Object timer = component("het.beamtimer.BeamTimerTracker", bus, client);
		component("het.beamtimer.BeamTimerOverlay", overlays, client, timer);
		component("het.pickaxe.DepositPickaxeOverlay", bus, overlays, client, raid);
		final Object[] solvers = {component("scabaras.overlay.AdditionPuzzleSolver", bus, client), make("features.scabaras.overlay.LightPuzzleSolver", bus, client),
			component("scabaras.overlay.MatchingPuzzleSolver", bus), component("scabaras.overlay.ObeliskPuzzleSolver", bus), component("scabaras.overlay.SequencePuzzleSolver", bus, client)};
		component("scabaras.overlay.ScabarasOverlayManager", bus, overlays,
			make("features.scabaras.overlay.ScabarasOverlay", client, config, solvers[0], solvers[1], solvers[2], solvers[3], solvers[4]));
		component("scabaras.SkipObeliskOverlay", bus, overlays, outlines);
		final Object indicator = component("apmeken.ApmekenBaboonIndicator", bus);
		component("apmeken.ApmekenBaboonIndicatorOverlay", overlays, outlines, client, config, indicator);
		final Object levels = make("features.PathLevelTracker", new Object[type("features.PathLevelTracker").getDeclaredConstructors()[0].getParameterCount()]);
		final Object health = component("boss.akkha.AkkhaShadowHealth", bus, client, levels, raid);
		component("boss.akkha.AkkhaShadowHealthOverlay", config, overlays, health);
		component("boss.baba.BabaSarcophagusWarning", client, overlays, bus, config);
		component("boss.kephri.swarmer.SwarmerOverlay", client, bus, overlays, config, null, null);
		manager = make("module.ComponentManager", bus, Mockito.mock(GameEventManager.class), config, raid, components);
		plugin = make("TombsOfAmascutPlugin");
		GpuInside.set(plugin, "componentManager", manager);
		GpuInside.call(manager, "onPluginStart");
	}

	/** The player comes into this room, or into the lobby for null. */
	private void enter(String room) throws ReflectiveOperationException
	{
		GpuInside.set(raid, "currentState", make("util.RaidState", room == null, room != null, room == null ? null : one("util.RaidRoom", room), 1));
		GpuInside.call(manager, "revalidateComponentStates");
	}

	private void spawn(Object component, GameObject o) throws ReflectiveOperationException
	{
		final GameObjectSpawned e = new GameObjectSpawned();
		e.setGameObject(o);
		for (java.lang.reflect.Method m : component.getClass().getDeclaredMethods())
		{
			if (m.getName().equals("onGameObjectSpawned") && m.getParameterCount() == 1)
			{
				m.setAccessible(true);
				m.invoke(component, e);
			}
		}
	}

	/** Every room that has marks, some with other settings. */
	private static final String[] ROOMS = {"lobby", "het", "het-compact", "het-done", "scabaras", "scabaras-pairs", "apmeken", "apmeken-outline", "apmeken-true", "akkha", "baba",
		"kephri", "kephri-large"};

	private void set(String room) throws Exception
	{
		props.clear();
		settings.clear();
		// Whatever is on by default or not
		settings.putAll(Map.of("hetPickaxeLobbyOverlay", true, "hetPickaxePuzzleOverlay", true, "hetSolverEnable", true, "hetBeamTimerEnable", true,
			"apmekenVolatileBaboonTiles", true, "akkhaShadowHpOverlay", true, "babaSarcophagusHighlights", true, "swarmerOverlay", true));
		settings.put("scabarasHelperMode", one("features.scabaras.ScabarasHelperMode", "OVERLAY"));
		settings.put("scabarasHighlightSkipObeliskEntry", one("features.scabaras.SkipObeliskOverlay$EnableMode", "ALWAYS"));
		settings.put("hetSolverPremoveMode", one("features.het.solver.HetSolverOverlay$PremoveMode", room.equals("het-compact") ? "COMPACT" : "ARROW"));
		settings.put("apmekenBaboonOutline", one("util.HighlightMode", room.endsWith("outline") ? "OUTLINE" : room.endsWith("true") ? "TRUE_TILE" : "TILE"));
		final Item pick = new Item(ItemID.DRAGON_PICKAXE, 1);
		final ItemContainer bag = Bench.stand(ItemContainer.class, Map.of("getItems", a -> new Item[]{pick}, "contains", a -> (int) a[0] == ItemID.DRAGON_PICKAXE));
		place.bench.clientSays.put("getItemContainer", a -> bag);

		enter("TOMB");
		final String of = room.contains("-") ? room.substring(0, room.indexOf('-')) : room;
		enter(of.equals("lobby") ? null : of.toUpperCase());
		final Object pickaxe = made.get("DepositPickaxeOverlay");
		switch (room)
		{
			case "lobby":
			{
				spawn(pickaxe, props.object((int) GpuInside.<Integer>get(pickaxe.getClass(), "OBJECT_EMPTY_CAVITY"), x - 3, y + 2, 0));
				spawn(pickaxe, props.object((int) GpuInside.<Integer>get(pickaxe.getClass(), "OBJECT_RAID_ENTRY"), x + 2, y + 3, 0));
				break;
			}
			case "het-done":
			{
				GpuInside.set(pickaxe, "roomComplete", true);
				spawn(pickaxe, props.object((int) GpuInside.<Integer>get(pickaxe.getClass(), "OBJECT_STATUE"), x - 3, y + 2, 0));
				spawn(pickaxe, props.object((int) GpuInside.<Integer>get(pickaxe.getClass(), "OBJECT_AKKHA_ENTRY"), x + 2, y + 3, 0));
				break;
			}
			case "het":
			case "het-compact":
			{
				final Object solver = made.get("HetSolver");
				final int bx = x - 8, by = y - 11;
				spawn(solver, props.object(GpuInside.<Integer>get(solver.getClass(), "STATUE_SHIELDED"), bx + 12, by + 9, 0));
				final Class<?> state = type("features.het.solver.HetTileState");
				final Map<Integer, Integer> ids = GpuInside.get(state, "OBJECT_ID_TO_STATE");
				final Map<Integer, Integer> byState = new HashMap<>();
				ids.forEach((id, s) -> byState.putIfAbsent(s, id));
				// Only the seventh way is left. On it: a wall to break, a mirror to take away, one turned wrongly
				for (int[] wall : new int[][]{{5, 15}, {5, 8}, {4, 8}, {3, 8}, {2, 12}, {3, 12}})
				{
					spawn(solver, props.object(byState.get(6), bx + wall[0], by + wall[1], 0));
				}
				spawn(solver, props.object(byState.get(4), bx + 8, by + 13, 0));
				spawn(solver, props.object(byState.get(1), bx + 10, by + 13, 0));
				spawn(solver, props.object(byState.get(1), bx + 5, by + 10, 2 << 6));
				final int[][] flags = new int[104][104];
				flags[bx + 12][by + 14] = CollisionDataFlag.BLOCK_MOVEMENT_FULL;
				final CollisionData map = Bench.stand(CollisionData.class, Map.of("getFlags", a -> flags));
				place.bench.viewSays.put("getCollisionMaps", a -> new CollisionData[]{map, map, map, map});
				final Object timer = made.get("BeamTimerTracker");
				GpuInside.set(timer, "casterStatue", props.object(1, x + 1, y - 2, 0));
				GpuInside.set(timer, "nextFireTick", 6);
				if (GpuInside.get(solver, "solution") == null)
				{
					throw new IllegalStateException("the plugin found no solution");
				}
				break;
			}
			case "scabaras":
			{
				GpuInside.set(made.get("AdditionPuzzleSolver"), "flips", Stream.of(0, 1, 7, 13).map(i -> LocalPoint.fromScene(x - 7 + i % 5, y + 5 - i / 5)).collect(Collectors.toSet()));
				GpuInside.set(made.get("LightPuzzleSolver"), "flips", Set.of(LocalPoint.fromScene(x + 4, y + 5), LocalPoint.fromScene(x + 6, y + 3)));
				final Collection<Object> obelisks = GpuInside.get(made.get("ObeliskPuzzleSolver"), "obeliskOrder"), steps = GpuInside.get(made.get("SequencePuzzleSolver"), "points");
				for (int i = 0; i < 6; i++)
				{
					obelisks.add(LocalPoint.fromScene(x - 5 + 2 * (i % 3), y - 2 + 2 * (i / 3)));
				}
				for (int i = 0; i < 5; i++)
				{
					steps.add(LocalPoint.fromScene(x + 3 + i % 3, y - 3 + i / 2 + i % 2));
				}
				GpuInside.set(made.get("ObeliskPuzzleSolver"), "activeObelisks", 2);
				GpuInside.set(made.get("SequencePuzzleSolver"), "completedTiles", 1);
				final Object skip = made.get("SkipObeliskOverlay");
				GpuInside.set(skip, "state", one("features.scabaras.SkipObeliskOverlay$State", "HIGHLIGHT_LOWER"));
				GpuInside.set(skip, "flameLower", props.object(1, x, y + 3, 0));
				break;
			}
			case "scabaras-pairs":
			{
				settings.put("scabarasMatchingDisplayModeNumber", true);
				settings.put("scabarasMatchingDisplayModeTile", true);
				settings.put("scabarasMatchingDisplayModeName", true);
				final Object solver = made.get("MatchingPuzzleSolver");
				final Map<LocalPoint, Object> tiles = GpuInside.get(solver, "discoveredTiles");
				final Map<Integer, String> names = GpuInside.get(solver.getClass(), "TILE_NAMES");
				final Map<Integer, Color> colors = GpuInside.get(solver.getClass(), "TILE_COLORS");
				final Map<Integer, Integer> numbers = GpuInside.get(solver.getClass(), "TILE_NUMBER");
				int i = 0;
				for (int id : names.keySet())
				{
					final LocalPoint at = LocalPoint.fromScene(x - 4 + 3 * (i % 3), y - 3 + 3 * (i / 3));
					final Object tile = make("features.scabaras.overlay.MatchingTile", at, names.get(id), colors.get(id), numbers.get(id));
					GpuInside.set(tile, "matched", i++ % 4 == 1);
					tiles.put(at, tile);
				}
				break;
			}
			case "apmeken":
			case "apmeken-outline":
			case "apmeken-true":
			{
				final Object indicator = made.get("ApmekenBaboonIndicator");
				final Collection<Object> all = GpuInside.get(indicator, "baboons"), those = GpuInside.get(indicator, "volatileBaboons");
				int i = 0;
				for (int id : new int[]{NpcID.TOA_PATH_APMEKEN_BABOON_MELEE_1, NpcID.TOA_PATH_APMEKEN_BABOON_MAGIC_2, NpcID.TOA_PATH_APMEKEN_BABOON_RANGED_1,
					NpcID.TOA_PATH_APMEKEN_BABOON_SHAMAN, NpcID.TOA_PATH_APMEKEN_BABOON_CURSED, NpcID.TOA_PATH_APMEKEN_BABOON_THRALL})
				{
					all.add(props.npc(id, x - 5 + 2 * i + .3f, y + 2 + i++ % 2, 1));
				}
				final NPC zombie = props.npc(NpcID.TOA_PATH_APMEKEN_BABOON_ZOMBIE, x - 2, y - 2, 1);
				all.add(zombie);
				those.add(zombie);
				break;
			}
			case "akkha":
			{
				final Map<Object, Integer> shadows = GpuInside.get(made.get("AkkhaShadowHealth"), "akkhasShadows");
				int i = 0;
				for (int health : new int[]{140, 87, -1, 5})
				{
					shadows.put(props.npc(NpcID.AKKHA_SHADOW, x + (i % 2 == 0 ? -5 : 4), y + (i++ < 2 ? 3 : -3), 2), health);
				}
				break;
			}
			case "baba":
			{
				final Map<Object, Object> states = GpuInside.get(made.get("BabaSarcophagusWarning"), "states");
				for (int i = 0; i < 6; i++)
				{
					states.put(i, make("features.boss.baba.BabaSarcophagusWarning$SarcophagusState", props.at(x - 5 + 2 * i, y + 3), i * 6, 30));
				}
				break;
			}
			default:
			{
				if (room.endsWith("large"))
				{
					settings.put("swarmerFontSize", 24);
					settings.put("swarmerFontColor", Color.YELLOW);
				}
				final Object overlay = made.get("SwarmerOverlay");
				final Map<Integer, Object> alive = GpuInside.get(overlay, "aliveSwarms");
				GpuInside.set(overlay, "kephriDownCount", 1);
				for (int i = 0; i < 12; i++)
				{
					alive.put(i, make("features.boss.kephri.swarmer.SwarmNpc", props.npc(1, i < 3 ? x - 3 : x - 5 + i, i < 3 ? y + 1 : y - 3 + i % 4, 1), i + 9));
				}
			}
		}
	}

	private List<Overlay> overlays()
	{
		final List<Overlay> on = new ArrayList<>();
		GpuInside.<Map<?, Boolean>>get(manager, "states").forEach((c, is) ->
		{
			if (is && c instanceof Overlay)
			{
				on.add((Overlay) c);
			}
			else if (is && c == made.get("ScabarasOverlayManager"))
			{
				on.add((Overlay) made.get("ScabarasOverlay"));
			}
		});
		return on;
	}

	public static void main(String[] args) throws Exception
	{
		final Path out = Files.createDirectories(Paths.get(args[1]));
		final TakeoverBench.Place place = new TakeoverBench.Place(Paths.get(args[0]), Integer.getInteger("shot", 0));
		final Bench bench = place.bench;
		final Bench.Camera camera = place.camera;
		final ToaBench b = new ToaBench(Paths.get(args[2]), place);

		final Object marks = Bench.make("com.rescanta.gpumarkers.ToaMarks", bench.client);
		GpuInside.call(marks, "start", b.plugin);
		final long[] time = new long[2];
		final MarkScene scene = new MarkScene(bench.client, GpuInside.<GpuPluginConfig>get(bench.gpu, "config"), FontManager::getRunescapeFont, new MarkScene.Source()
		{
			private void timed(String what, Object... with)
			{
				try
				{
					final long start = System.nanoTime();
					GpuInside.call(marks, what, with);
					time[0] += System.nanoTime() - start;
				}
				catch (ReflectiveOperationException e)
				{
					throw new IllegalStateException(e);
				}
			}

			@Override
			public Ground ground()
			{
				return place.ground;
			}

			@Override
			public void still(Layer to)
			{
			}

			@Override
			public void moving(Layer to)
			{
				timed("moving", to, 1f);
			}

			@Override
			public void outlines(Outlines to)
			{
				timed("outlines", to, 1f);
			}

			@Override
			public int distance()
			{
				return 104;
			}

			@Override
			public float labelSize()
			{
				return 1;
			}

			@Override
			public void failed()
			{
				System.out.println("failed");
				System.exit(1);
			}
		});

		final Bench.Step nothing = stage ->
		{
		}, hand = stage ->
		{
			if (stage.equals("a-scenery"))
			{
				b.props.handOver(scene);
			}
		};
		bench.frame(camera, place.shot, nothing);
		final BufferedImage canvas = new BufferedImage(camera.canvasWidth, camera.canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE);
		final Graphics2D onCanvas = canvas.createGraphics();
		final int n = Integer.getInteger("frames", 2000);
		for (String room : ROOMS)
		{
			b.set(room);
			GpuInside.call(marks, "settings");
			bench.hook.add(scene);
			bench.frame(camera, place.shot, hand);
			ImageIO.write(bench.picture(), "png", out.resolve(room + "-ours.png").toFile());
			scene.free();
			bench.hook.remove(scene);
			scene.settingsChanged();
			bench.frame(camera, place.shot, nothing);
			final BufferedImage theirs = b.props.with(b.overlays());
			ImageIO.write(theirs, "png", out.resolve(room + "-theirs.png").toFile());

			// Time, on the client thread
			bench.hook.add(scene);
			for (int i = 0; i < 2 * n; i++)
			{
				if (i == n)
				{
					time[0] = time[1] = 0;
				}
				bench.frame(camera, null, hand);
				final long start = System.nanoTime();
				Props.draw(b.overlays(), onCanvas);
				time[1] += System.nanoTime() - start;
				if (i % 4 == 3)
				{
					glFinish();
				}
			}
			scene.free();
			bench.hook.remove(scene);
			scene.settingsChanged();
			final int error = glGetError();
			System.out.printf("%-16s %d overlays: ours %.1f us a frame, theirs %.1f us, gl error %d%n", room, b.overlays().size(), time[0] / 1e3 / n, time[1] / 1e3 / n, error);
			if (error != 0)
			{
				System.exit(1);
			}
		}
		System.exit(0);
	}
}
