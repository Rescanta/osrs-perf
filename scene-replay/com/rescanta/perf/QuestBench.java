package com.rescanta.perf;

import com.google.common.collect.Multimap;
import com.rescanta.gpumarkers.Ground;
import com.rescanta.gpumarkers.Layer;
import com.rescanta.gpumarkers.MarkScene;
import com.rescanta.gpumarkers.Minimap;
import com.rescanta.gpumarkers.Outlines;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import net.runelite.api.CameraFocusableEntity;
import net.runelite.api.GameObject;
import net.runelite.api.ItemLayer;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Point;
import net.runelite.api.Tile;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.worldmap.WorldMap;
import net.runelite.api.worldmap.WorldMapData;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.outline.ModelOutlineRenderer;
import net.runelite.client.util.AsyncBufferedImage;
import org.mockito.Mockito;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Steps of the hub plugin Quest Helper, drawn by us and by its own overlays: pictures, and time on the client thread. Its own classes make
 * the steps, with made-up things around the player. Its outlines are missing in its pictures, they need the real client.
 * MAIN=com.rescanta.perf.QuestBench run.sh RECORDING OUT QUEST-HELPER.jar, the jar from ~/.runelite/plugins. -Dshot=N picks the recorded picture.
 */
public final class QuestBench
{
	private static final String ROOT = "com.questhelper.";

	private final ClassLoader loader;
	private final Props props;
	private final Map<String, Object> settings = new HashMap<>();
	private final Object plugin, quests, helper;
	private final SpriteManager sprites = Mockito.mock(SpriteManager.class);
	private final ItemManager itemManager = Mockito.mock(ItemManager.class);
	private final ModelOutlineRenderer outlines = Mockito.mock(ModelOutlineRenderer.class);
	private final List<Overlay> overlays = new ArrayList<>();
	private final BufferedImage talk = badge(new Color(60, 90, 230), 20), sword = badge(new Color(200, 40, 40), 26), spade = badge(new Color(140, 90, 40), 32);

	/** A picture with a hole, an edge and something in the middle, so that a wrong way round shows. */
	private static BufferedImage badge(Color color, int size)
	{
		final BufferedImage i = new BufferedImage(size, size - 4, BufferedImage.TYPE_INT_ARGB);
		final Graphics2D g = i.createGraphics();
		g.setColor(color);
		g.fillOval(0, 0, size - 1, size - 5);
		g.setColor(Color.WHITE);
		g.drawOval(0, 0, size - 1, size - 5);
		g.drawLine(size / 2, 4, size - 6, size / 2);
		g.dispose();
		return i;
	}

	private Class<?> type(String name) throws ClassNotFoundException
	{
		return Class.forName(ROOT + name, true, loader);
	}

	/** By the first constructor these fit. */
	private Object make(String name, Object... args) throws ReflectiveOperationException
	{
		for (Constructor<?> c : type(name).getDeclaredConstructors())
		{
			final Class<?>[] p = c.getParameterTypes();
			if (p.length == args.length && java.util.stream.IntStream.range(0, p.length).allMatch(i -> args[i] == null ? !p[i].isPrimitive() : wrapped(p[i]).isInstance(args[i])))
			{
				c.setAccessible(true);
				return c.newInstance(args);
			}
		}
		throw new NoSuchMethodException(name + Arrays.toString(args));
	}

	private static Class<?> wrapped(Class<?> c)
	{
		return java.lang.invoke.MethodType.methodType(c).wrap().returnType();
	}

	private Object one(String type, String name) throws ReflectiveOperationException
	{
		return Stream.of(type(type).getEnumConstants()).filter(e -> ((Enum<?>) e).name().equals(name)).findFirst().orElseThrow();
	}

	private QuestBench(Path jar, TakeoverBench.Place place) throws Exception
	{
		props = new Props(place);
		loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, QuestBench.class.getClassLoader());
		final Object config = Proxy.newProxyInstance(loader, new Class<?>[]{type("QuestHelperConfig")}, (proxy, m, args) ->
			settings.containsKey(m.getName()) ? settings.get(m.getName()) : !m.isDefault() ? null
				: MethodHandles.privateLookupIn(m.getDeclaringClass(), MethodHandles.lookup()).unreflectSpecial(m, m.getDeclaringClass())
				.bindTo(proxy).invokeWithArguments(args == null ? new Object[0] : args));
		Mockito.when(sprites.getSprite(Mockito.anyInt(), Mockito.anyInt())).thenReturn(sword);
		final AsyncBufferedImage ofItem = new AsyncBufferedImage(null, 36, 32, BufferedImage.TYPE_INT_ARGB);
		ofItem.createGraphics().drawImage(spade, 2, 2, null);
		Mockito.when(itemManager.getImage(Mockito.anyInt())).thenReturn(ofItem);

		plugin = make("QuestHelperPlugin");
		quests = make("managers.QuestManager");
		helper = make("helpers.quests.cooksassistant.CooksAssistant");
		GpuInside.set(helper, "config", config);
		GpuInside.set(helper, "client", place.bench.client);
		GpuInside.set(plugin, "config", config);
		GpuInside.set(plugin, "questManager", quests);
		GpuInside.set(plugin, "runeliteObjectManager", make("runeliteobjects.extendedruneliteobjects.RuneliteObjectManager", place.bench.client, null, null, null, null, sprites));
		GpuInside.set(quests, "selectedQuest", helper);
		for (String o : new String[]{"World", "WorldArrow", "WorldLine"})
		{
			overlays.add((Overlay) make("overlays.QuestHelper" + o + "Overlay", plugin));
		}
		final Player me = place.bench.client.getLocalPlayer();
		place.bench.clientSays.put("getLocalPlayer", a -> self(me));
		place.bench.viewSays.put("contains", a -> !(a[0] instanceof WorldPoint) || ((WorldPoint) a[0]).getX() >= Props.BASE_X && ((WorldPoint) a[0]).getX() < Props.BASE_X + 104
			&& ((WorldPoint) a[0]).getY() >= Props.BASE_Y && ((WorldPoint) a[0]).getY() < Props.BASE_Y + 104 && ((WorldPoint) a[0]).getPlane() == props.plane);
		place.bench.viewSays.put("getMapRegions", a -> new int[]{Props.BASE_X >> 6 << 8 | Props.BASE_Y >> 6});
	}

	private Player self;

	private Player self(Player from)
	{
		if (self == null)
		{
			final WorldPoint on = world(0, 0);
			final LocalPoint at = from.getLocalLocation();
			self = Bench.stand(Player.class, Map.of("getLocalLocation", a -> at, "getWorldLocation", a -> on, "getWorldView", a -> props.place.view,
				"getMinimapLocation", a -> net.runelite.api.Perspective.localToMinimap(props.place.bench.client, at)));
		}
		return self;
	}

	/** So many tiles from the player. */
	private WorldPoint world(int dx, int dy)
	{
		return new WorldPoint(Props.BASE_X + props.x + dx, Props.BASE_Y + props.y + dy, props.plane);
	}

	/** One with everything the plugin's injector and its start would put in. */
	private Object step(String type, Object... args) throws ReflectiveOperationException
	{
		final Object[] all = Arrays.copyOf(args, args.length + 1);
		all[args.length] = Array.newInstance(type("requirements.Requirement"), 0);
		final Object s = make(type, all);
		GpuInside.set(s, "client", props.place.bench.client);
		if (type.endsWith("NpcStep"))
		{
			GpuInside.set(type("steps.QuestStep").cast(s), "client", props.place.bench.client);
			deeper(s, type("steps.QuestStep"), "client", props.place.bench.client);
		}
		GpuInside.set(s, "itemManager", itemManager);
		GpuInside.set(s, "spriteManager", sprites);
		GpuInside.set(s, "modelOutlineRenderer", outlines);
		GpuInside.set(s, "visibilityHelper", make("tools.VisibilityHelper"));
		GpuInside.set(s, "icon", talk);
		return s;
	}

	/** A field that one of the same name further down hides. */
	private static void deeper(Object o, Class<?> in, String field, Object value) throws ReflectiveOperationException
	{
		final java.lang.reflect.Field f = in.getDeclaredField(field);
		f.setAccessible(true);
		f.set(o, value);
	}

	private Tile item(int dx, int dy, int up)
	{
		final LocalPoint at = props.at(props.x + dx, props.y + dy);
		final ItemLayer layer = Bench.stand(ItemLayer.class, Map.of("getHeight", a -> up, "getX", a -> at.getX(), "getY", a -> at.getY(), "getZ", a -> props.height(at),
			"getWorldView", a -> props.place.view, "getBottom", a -> props.small, "getLocalLocation", a -> at, "getPlane", a -> props.plane));
		return Bench.stand(Tile.class, Map.of("getItemLayer", a -> layer, "getLocalLocation", a -> at, "getWorldLocation", a -> world(dx, dy), "getPlane", a -> props.plane));
	}

	/** What a step can show, and the settings that change it. */
	private static final String[] CASES = {"nothing", "npc-outline", "npc-hull", "npc-tile", "npc-mouse", "object-outline", "object-clickbox", "object-mouse", "items-outline", "items-tile", "items-icon",
		"place", "place-plain", "tile", "dig", "conditional", "background", "own", "cutscene", "blink"};

	@SuppressWarnings("unchecked")
	private void set(String which) throws Exception
	{
		props.clear();
		settings.clear();
		final Map<String, Object> background = GpuInside.get(quests, "backgroundHelpers");
		background.clear();
		GpuInside.set(plugin, "inCutscene", which.equals("cutscene"));
		props.place.bench.clientSays.put("getMouseCanvasPosition", a -> new Point(-1, -1));
		final String of = which.contains("-") ? which.substring(0, which.indexOf('-')) : which, how = which.substring(which.indexOf('-') + 1);
		GpuInside.set(helper, "currentStep", null);
		switch (of)
		{
			case "nothing":
			{
				break;
			}
			case "npc":
			case "cutscene":
			case "blink":
			{
				settings.put("highlightStyleNpcs", one("QuestHelperConfig$NpcHighlightStyle", how.equals("tile") ? "TILE" : how.equals("outline") ? "OUTLINE" : "CONVEX_HULL"));
				final Object s = step("steps.NpcStep", helper, 1, world(-3, 2), "Talk to them.");
				final List<Object> npcs = GpuInside.get(s, "npcs");
				npcs.addAll(List.of(props.npc(1, props.x - 3, props.y + 2, 1), props.npc(1, props.x + 3.4f, props.y + 1.2f, 2), props.npc(2, props.x + 1, props.y - 3, 1)));
				final Object icon = make("util.QuestStepIcon", ItemID.EGG, 2, 1.);
				GpuInside.set(icon, "icon", sword);
				((List<Object>) GpuInside.get(s, "customIcons")).add(icon);
				if (how.equals("mouse"))
				{
					mouse(((NPC) npcs.get(1)).getConvexHull());
				}
				GpuInside.set(s, "currentRender", of.equals("blink") ? 2 : 0);
				GpuInside.set(helper, "currentStep", s);
				break;
			}
			case "object":
			{
				settings.put("highlightStyleObjects", one("QuestHelperConfig$ObjectHighlightStyle", how.equals("outline") ? "OUTLINE" : "CLICK_BOX"));
				final Object s = object();
				if (how.equals("mouse"))
				{
					mouse(((GameObject) ((List<?>) GpuInside.get(s, "objects")).get(0)).getClickbox());
				}
				GpuInside.set(helper, "currentStep", s);
				break;
			}
			case "items":
			{
				settings.put("highlightStyleGroundItems", one("QuestHelperConfig$GroundItemHighlightStyle", how.equals("outline") ? "OUTLINE" : "TILE"));
				final Object s = step("steps.ItemStep", helper, world(2, 2), "Pick them up.");
				((Collection<Object>) GpuInside.get(s, "requirements")).add(make("requirements.item.ItemRequirement", "Egg", ItemID.EGG));
				final Multimap<Tile, Integer> tiles = GpuInside.get(s, "tileHighlights");
				tiles.put(item(2, 2, 0), ItemID.EGG);
				tiles.put(item(-2, 3, 80), ItemID.EGG);
				tiles.put(item(-3, -1, 0), ItemID.BUCKET_EMPTY);
				if (how.equals("icon"))
				{
					GpuInside.set(s, "iconToUseForNeededItems", 1);
				}
				GpuInside.set(helper, "currentStep", s);
				break;
			}
			case "place":
			{
				final Object s = step("steps.DetailedQuestStep", helper, world(3, 2), "Go there.");
				if (!how.equals("plain"))
				{
					GpuInside.set(s, "iconItemID", ItemID.EGG);
					((List<Object>) GpuInside.get(s, "highlightZones")).add(make("requirements.zone.Zone", world(-6, 1), world(-3, 4)));
					((List<Object>) GpuInside.get(s, "markedTiles")).add(make("tools.QuestTile", world(-1, -3)));
					GpuInside.set(s, "linePoints", new ArrayList<>(List.of(world(-5, -4), world(-2, -4), world(1, -2), new WorldPoint(0, 0, 0), world(2, -3), world(4, 1), world(4, 1), world(200, 0), world(0, 5), world(3, 6))));
				}
				GpuInside.set(helper, "currentStep", s);
				break;
			}
			case "tile":
			case "dig":
			{
				GpuInside.set(helper, "currentStep", step(of.equals("dig") ? "steps.DigStep" : "steps.TileStep", helper, world(3, 1), "Stand there."));
				break;
			}
			case "conditional":
			{
				final Object inner = object(), s = step("steps.ConditionalStep", helper, inner);
				GpuInside.set(s, "currentStep", inner);
				GpuInside.set(helper, "currentStep", s);
				break;
			}
			case "background":
			{
				final Object other = make("helpers.quests.cooksassistant.CooksAssistant");
				GpuInside.set(other, "config", GpuInside.get(helper, "config"));
				GpuInside.set(other, "currentStep", object());
				background.put("other", other);
				GpuInside.set(helper, "currentStep", step("steps.TileStep", helper, world(3, 1), "Stand there."));
				break;
			}
			case "own":
			{
				// It draws its cells itself, on top of what an ObjectStep draws
				final Object s = step("helpers.quests.undergroundpass.GridPathStep", helper, "Find the way.");
				((List<Object>) GpuInside.get(s, "objects")).addAll(GpuInside.get(object(), "objects"));
				settings.put("highlightStyleObjects", one("QuestHelperConfig$ObjectHighlightStyle", "CLICK_BOX"));
				GpuInside.set(helper, "currentStep", s);
				break;
			}
			default:
			{
				throw new IllegalStateException(which);
			}
		}
	}

	// ---- the minimap

	private static final int SIDE = 152;
	private static final String[] ON_MAP = {"near", "far", "elsewhere", "upstairs", "npc", "object", "nowhere", "blink"};

	private Object forMap(String which) throws ReflectiveOperationException
	{
		Object s;
		WorldPoint at = world(6, 9);
		switch (which)
		{
			case "far":
			{
				at = world(-30, 12);
				break;
			}
			case "elsewhere":
			{
				at = world(300, -500);
				break;
			}
			case "upstairs":
			{
				at = new WorldPoint(at.getX(), at.getY(), props.plane == 0 ? 1 : 0);
				break;
			}
			default:
		}
		if (which.equals("object"))
		{
			s = object();
			at = world(-2, 3);
			// As drawing it finds out
			GpuInside.set(s, "closestObject", ((List<?>) GpuInside.get(s, "objects")).get(0));
		}
		else
		{
			s = which.equals("npc") ? step("steps.NpcStep", helper, 1, at, "Talk to them.") : step("steps.DetailedQuestStep", helper, at, "Go there.");
		}
		if (which.equals("npc"))
		{
			GpuInside.<List<Object>>get(s, "npcs").add(props.npc(1, props.x - 8, props.y + 4, 1));
		}
		if (!which.equals("nowhere"))
		{
			GpuInside.set(s, "mapPoint", make("tools.QuestHelperWorldMapPoint", at, talk));
		}
		if (which.equals("near") || which.equals("far"))
		{
			GpuInside.set(s, "linePoints", new ArrayList<>(List.of(world(-14, -4), world(-5, -9), world(5, -9), new WorldPoint(0, 0, 0), world(-12, 7), world(-3, 11), at)));
		}
		GpuInside.set(s, "currentRender", which.equals("blink") ? 3 : 0);
		return s;
	}

	/** For each case and view the plugin's code left and GPU Markers' own painter, without a graphics card, right. */
	private void map(Object marks, Path out) throws Exception
	{
		final Map<String, Function<Object[], Object>> client = props.place.bench.clientSays;
		final int left = 700, top = 30;
		final BufferedImage mask = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_ARGB), canvas = new BufferedImage(props.place.camera.canvasWidth, props.place.camera.canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE);
		for (int i = 0; i < SIDE * SIDE; i++)
		{
			mask.setRGB(i % SIDE, i / SIDE, Math.hypot(i % SIDE - 75.5, i / SIDE - 75.5) < 76.5 ? 0 : 0xFF000001);
		}
		final Minimap map = new Minimap();
		map.shape(SIDE, SIDE, mask);
		final Widget widget = Bench.stand(Widget.class, Map.of("getCanvasLocation", a -> new Point(left, top), "getWidth", a -> SIDE, "getHeight", a -> SIDE,
			"getBounds", a -> new java.awt.Rectangle(left, top, SIDE, SIDE)));
		final LocalPoint me = self.getLocalLocation();
		final CameraFocusableEntity focus = Bench.stand(CameraFocusableEntity.class, Map.of("getCameraFocus", a -> me, "getWorldView", a -> props.place.view));
		final WorldMapData data = Bench.stand(WorldMapData.class, Map.of("surfaceContainsPosition", a -> true));
		final WorldMap world = Bench.stand(WorldMap.class, Map.of("getWorldMapData", a -> data));
		client.put("getWidget", a -> a[0] instanceof Integer && (int) a[0] == InterfaceID.Worldmap.MAP_CONTAINER ? null : widget);
		client.put("getCameraFocusEntity", a -> focus);
		client.put("getWorldMap", a -> world);
		final double[][] views = {{0, 2}, {3000, 3}, {9000, 4}, {13333, 5.5}};
		final int size = SIDE * 2;
		final BufferedImage all = new BufferedImage(views.length * (2 * size + 20), ON_MAP.length * (size + 10), BufferedImage.TYPE_INT_RGB);
		final Graphics2D ag = all.createGraphics(), g = canvas.createGraphics();
		final Overlay theirs = (Overlay) make("overlays.QuestHelperMinimapOverlay", plugin);
		final long[] time = new long[2];
		for (int c = 0; c < ON_MAP.length; c++)
		{
			props.clear();
			settings.clear();
			GpuInside.set(plugin, "inCutscene", false);
			GpuInside.set(helper, "currentStep", forMap(ON_MAP[c]));
			GpuInside.call(marks, "settings");
			GpuInside.call(marks, "changed", true);
			for (int v = 0; v < views.length; v++)
			{
				final int yaw = (int) views[v][0];
				final double zoom = views[v][1];
				client.put("getCameraYawTarget", a -> yaw);
				client.put("getMinimapZoom", a -> zoom);
				for (int side = 0; side < 2; side++)
				{
					final int[] pixels = ((java.awt.image.DataBufferInt) canvas.getRaster().getDataBuffer()).getData();
					for (int i = 0; i < 1000; i++)
					{
						if (i == 999)
						{
							// This one is for the picture
							for (int k = 0; k < SIDE * SIDE; k++)
							{
								pixels[(top + k / SIDE) * canvas.getWidth() + left + k % SIDE] = mask.getRGB(k % SIDE, k / SIDE) == 0 ? 0xFF4C5A3C : 0xFF202020;
							}
						}
						final long start = System.nanoTime();
						if (side == 0)
						{
							Props.draw(List.of(theirs), g);
						}
						else
						{
							map.begin(pixels, canvas.getWidth(), canvas.getHeight(), left, top, me.getX(), me.getY(), zoom, yaw, g);
							GpuInside.call(marks, "onMap", map);
						}
						time[side] += System.nanoTime() - start;
					}
					ag.drawImage(canvas.getSubimage(left, top, SIDE, SIDE), v * (2 * size + 20) + side * size, c * (size + 10), size, size, null);
				}
			}
			System.out.printf("map, %-10s ours %.1f us, theirs %.1f us%n", ON_MAP[c], time[1] / 1e3 / views.length / 1000, time[0] / 1e3 / views.length / 1000);
			Arrays.fill(time, 0);
		}
		ImageIO.write(all, "png", out.resolve("map.png").toFile());
	}

	private void mouse(java.awt.Shape over)
	{
		final java.awt.Rectangle r = over.getBounds();
		props.place.bench.clientSays.put("getMouseCanvasPosition", a -> new Point((int) r.getCenterX(), (int) r.getCenterY()));
	}

	private Object object() throws ReflectiveOperationException
	{
		final Object s = step("steps.ObjectStep", helper, 1, world(-2, 3), "Open it.");
		GpuInside.set(s, "iconItemID", ItemID.EGG);
		((List<Object>) GpuInside.<List<Object>>get(s, "objects")).addAll(List.of(props.object(1, props.x - 2, props.y + 3, 0), props.object(1, props.x + 4, props.y + 4, 0), props.object(1, props.x + 60, props.y, 0)));
		return s;
	}

	public static void main(String[] args) throws Exception
	{
		final Path out = Files.createDirectories(Paths.get(args[1]));
		final TakeoverBench.Place place = new TakeoverBench.Place(Paths.get(args[0]), Integer.getInteger("shot", 0));
		final Bench bench = place.bench;
		final Bench.Camera camera = place.camera;
		final QuestBench b = new QuestBench(Paths.get(args[2]), place);

		final Object marks = Bench.make("com.rescanta.gpumarkers.QuestMarks", bench.client, b.sprites);
		GpuInside.call(marks, "start", b.plugin);
		final Overlay rest = (Overlay) GpuInside.call(marks, "rest");
		final long[] time = new long[2];
		final MarkScene scene = new MarkScene(bench.client, GpuInside.<GpuPluginConfig>get(bench.gpu, "config"), FontManager::getRunescapeFont, new MarkScene.Source()
		{
			private Object timed(String what, Object... with)
			{
				try
				{
					final long start = System.nanoTime();
					final Object r = GpuInside.call(marks, what, with);
					time[0] += System.nanoTime() - start;
					return r;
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
				timed("still", to, 1f);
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

		final int[] frame = {0};
		// As our plugin does before each frame; the bench's ticks are 60 frames long
		final Runnable ask = () ->
		{
			try
			{
				final long start = System.nanoTime();
				final boolean anew = (boolean) GpuInside.call(marks, "changed", frame[0]++ % 60 == 0);
				time[0] += System.nanoTime() - start;
				if (anew)
				{
					scene.changed();
				}
			}
			catch (ReflectiveOperationException e)
			{
				throw new IllegalStateException(e);
			}
		};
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
		final Graphics2D onCanvas = new BufferedImage(camera.canvasWidth, camera.canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE).createGraphics();
		final int n = Integer.getInteger("frames", 2000);
		final List<String> only = Arrays.asList(System.getProperty("only", String.join(",", CASES)).split(","));
		for (String which : only)
		{
			b.set(which);
			GpuInside.call(marks, "settings");
			frame[0] = 0;
			bench.hook.add(scene);
			ask.run();
			bench.frame(camera, place.shot, hand);
			ImageIO.write(b.props.with(List.of(rest)), "png", out.resolve(which + "-ours.png").toFile());
			scene.free();
			bench.hook.remove(scene);
			scene.settingsChanged();
			bench.frame(camera, place.shot, nothing);
			ImageIO.write(b.props.with(b.overlays), "png", out.resolve(which + "-theirs.png").toFile());

			// Time, on the client thread
			bench.hook.add(scene);
			for (int i = 0; i < 2 * n; i++)
			{
				if (i == n)
				{
					time[0] = time[1] = 0;
				}
				ask.run();
				bench.frame(camera, null, hand);
				final long start = System.nanoTime();
				Props.draw(b.overlays, onCanvas);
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
			System.out.printf("%-16s ours %.1f us a frame, theirs %.1f us, gl error %d%n", which, time[0] / 1e3 / n, time[1] / 1e3 / n, error);
			if (error != 0)
			{
				System.exit(1);
			}
		}
		b.map(marks, out);
		System.exit(0);
	}
}
