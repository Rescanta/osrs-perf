package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Scene;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.plugins.Plugin;

/**
 * The route of the hub plugin Shortest Path (Skretzo), in the scene and on the minimap, with its numbers and hints. A route
 * that is still searched for is drawn anew for every frame, a found one stays. The world map stays with the plugin, and so
 * does everything in the scene while the route is shown as pictures ("Sprite markers").
 */
final class PathTiles extends Takeover
{
	private static final float TILE = 128, HALF = TILE / 2;
	/** Widths of the plugin's lines, in pixels, and what lies between two of its labels. */
	private static final float LINE = 4, PULSE = 2.2f, RING = 1.5f;
	private static final int GAP = 3;
	/** Of the marker that runs along the route: ms a tile, and after how many it starts again. */
	private static final long TRACER_STEP = 200;
	private static final int TRACER_TILES = 60;
	private static final long PULSE_TIME = 1400;
	private static final int[] NOWHERE = {};

	private enum Look
	{
		TILES, LINES, ARROW_LINE, TURN_MARKERS, TRACER, SPRITE_MARKERS
	}

	/** Its settings, by the names of the plugin's enum. */
	private enum Key
	{
		DRAW_TILES, DRAW_MINIMAP, PATH_STYLE, COLOUR_PATH_CALCULATING, COLOUR_TEXT, SHOW_TILE_COUNTER, TILE_COUNTER_STEP, SHOW_TRANSPORT_INFO,
		SHOW_BANK_PICKUP_INFO, SHOW_UNREACHABLE_TEXT, UNREACHABLE_TEXT, SHOW_TELEPORT_PULSE, COLOUR_TELEPORT_PULSE, RECALCULATE_DISTANCE;

		private Object of;
	}

	/** A text above a tile, so many pixels of the font higher than the first one there. */
	private static final class Hint
	{
		private final int tile, higher;
		private final String text;

		private Hint(int tile, int higher, String text)
		{
			this.tile = tile;
			this.higher = higher;
			this.text = text;
		}

		@Override
		public boolean equals(Object o)
		{
			return o instanceof Hint && ((Hint) o).tile == tile && ((Hint) o).higher == higher && ((Hint) o).text.equals(text);
		}

		@Override
		public int hashCode()
		{
			return Objects.hash(tile, higher, text);
		}
	}

	private final Client client;

	private Object settings, scheduler, state, planner, annotator;
	private Method getSetting, getSearch, getPath, isDone, getTargets, points, position, sailing, unpack, inHouse, fromInstance;
	private Method getPathColor, getSailingColor, pivotX, pivotY, unreachable, aboard, planFor, missing, houseExit, progress, transportType, isTeleport;
	private Field planPath, planHints, planBank, hintIndex, hintTile, hintLabels, hintTransports, bankIndex, bankTile, bankPickups;

	/** What was looked at last. */
	private Object search, found;
	private List<?> path = List.of();
	private boolean done;
	private Object[] known = {};

	private Look look = Look.TILES;
	private boolean inScene, onMap;
	private int walked, sailed, calculating, text, pulse;
	private int sailX, sailY;
	/** 0 for no numbers. */
	private int numbered;
	private boolean remaining;
	private List<Hint> hints = List.of();
	/** Above the player, the lowest first. */
	private List<String> messages = List.of();
	/** Where to teleport from next, if that is to be shown. */
	private Integer teleport;

	/** The route on the map that is loaded: for each step the tiles it is on, as x << 16 | y. In instances one can be there more than once. */
	private int[][] steps = {}, targets = {};
	private boolean[] atSea = {}, housed = {};
	/** Tiles with a number. The way can lead over one twice, then the first counts. */
	private final Set<Integer> taken = new HashSet<>();
	private List<?> stepsOf;
	private Object targetsOf;
	private Scene stepsScene;
	private int stepsPlane;

	PathTiles(Client client)
	{
		super("shortestpath.ShortestPathPlugin", "shortestpath.overlay.PathTileOverlay", "shortestpath");
		this.client = client;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.shortestPath();
	}

	/** Pictures are not ours to draw. */
	@Override
	boolean draws(String name)
	{
		return look != Look.SPRITE_MARKERS && super.draws(name);
	}

	@Override
	String mapOverlay()
	{
		return "shortestpath.overlay.PathMinimapOverlay";
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final ClassLoader loader = from.getClass().getClassLoader();
		final Object overlay = get(field(from.getClass(), "pathOverlay"), from);
		settings = get(field(overlay.getClass(), "settings"), overlay);
		scheduler = get(field(overlay.getClass(), "scheduler"), overlay);
		state = get(field(overlay.getClass(), "renderState"), overlay);
		planner = get(field(overlay.getClass(), "planner"), overlay);
		annotator = get(field(overlay.getClass(), "annotator"), overlay);

		final Class<?> key = type(loader, "settings.ConfigKey"), active = type(loader, "pathfinder.ActiveSearch"), step = type(loader, "pathfinder.PathStep"),
			util = type(loader, "WorldPointUtil"), plan = type(loader, "presentation.RoutePlan"), hint = type(loader, "presentation.RoutePlan$Hint"),
			bank = type(loader, "presentation.RoutePlan$BankStop"), transport = type(loader, "transport.Transport");
		getSetting = method(settings.getClass(), "get", key);
		for (Key k : Key.values())
		{
			k.of = one(key, k.name());
		}
		getSearch = method(scheduler.getClass(), "getActiveSearch");
		getPath = method(active, "getPath");
		isDone = method(active, "isDone");
		getTargets = method(active, "getTargets");
		points = method(type(loader, "pathfinder.Targets"), "points");
		position = method(step, "getPackedPosition");
		sailing = method(step, "isSailing");
		unpack = method(util, "unpackWorldPoint", int.class);
		fromInstance = method(util, "fromLocalInstance", Client.class, LocalPoint.class);
		inHouse = method(type(loader, "poh.PohService"), "isInsidePoh", int.class, int.class);
		getPathColor = method(state.getClass(), "getPathColor");
		getSailingColor = method(state.getClass(), "getSailingPathColor");
		pivotX = method(state.getClass(), "getSailingPivotX");
		pivotY = method(state.getClass(), "getSailingPivotY");
		unreachable = method(state.getClass(), "isPathUnreachable");
		aboard = method(state.getClass(), "isOnSailingBoat");
		planFor = method(planner.getClass(), "planFor", active);
		missing = method(annotator.getClass(), "getMissingTargetItemsText", active);
		houseExit = method(annotator.getClass(), "getPohExitInfo", int.class, List.class, int.class);
		progress = method(plan, "progress", List.class, int.class, int.class);
		transportType = method(transport, "getType");
		isTeleport = method(transportType.getReturnType(), "isTeleport");
		planPath = field(plan, "path");
		planHints = field(plan, "hints");
		planBank = field(plan, "bankStop");
		hintIndex = field(hint, "index");
		hintTile = field(hint, "labelTile");
		hintLabels = field(hint, "labels");
		hintTransports = field(hint, "transports");
		bankIndex = field(bank, "index");
		bankTile = field(bank, "tile");
		bankPickups = field(bank, "pickups");
	}

	private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException
	{
		return Class.forName("shortestpath." + name, false, loader);
	}

	private static Object one(Class<?> of, String name) throws NoSuchFieldException
	{
		for (Object o : of.getEnumConstants())
		{
			if (((Enum<?>) o).name().equals(name))
			{
				return o;
			}
		}
		throw new NoSuchFieldException(of.getName() + "." + name);
	}

	@Override
	void stop()
	{
		settings = scheduler = state = planner = annotator = search = found = targetsOf = null;
		path = List.of();
		stepsOf = null;
		stepsScene = null;
		known = new Object[0];
		hints = List.of();
		messages = List.of();
		teleport = null;
		inScene = onMap = done = false;
		look = Look.TILES;
	}

	private Object set(Key key)
	{
		return call(getSetting, settings, key.of);
	}

	private boolean on(Key key)
	{
		return Boolean.TRUE.equals(set(key));
	}

	private int amount(Key key)
	{
		final Object n = set(key);
		return n instanceof Number ? ((Number) n).intValue() : 0;
	}

	private int color(Key key)
	{
		final Object c = set(key);
		return c instanceof Color ? ((Color) c).getRGB() : -1;
	}

	/** Colours, texts and what to draw. The plugin takes settings from other plugins too, without telling, so they are read again once a tick. */
	@Override
	void settings()
	{
		look = Look.TILES;
		final Object style = set(Key.PATH_STYLE);
		for (Look l : Look.values())
		{
			if (style instanceof Enum<?> && l.name().equals(((Enum<?>) style).name()))
			{
				look = l;
			}
		}
		calculating = color(Key.COLOUR_PATH_CALCULATING);
		text = color(Key.COLOUR_TEXT);
		pulse = color(Key.COLOUR_TELEPORT_PULSE);
		final Object numbers = set(Key.SHOW_TILE_COUNTER);
		final String which = numbers instanceof Enum<?> ? ((Enum<?>) numbers).name() : "DISABLED";
		remaining = which.equals("REMAINING");
		numbered = which.equals("DISABLED") ? 0 : Math.max(1, amount(Key.TILE_COUNTER_STEP));
		search();
	}

	private void search()
	{
		search = call(getSearch, scheduler);
		found = search == null ? null : call(getPath, search);
		path = found == null ? List.of() : (List<?>) found;
		done = search != null && (boolean) call(isDone, search);
		final boolean any = found != null && client.getTopLevelWorldView() != null;
		inScene = any && look != Look.SPRITE_MARKERS && on(Key.DRAW_TILES);
		onMap = any && on(Key.DRAW_MINIMAP);
		walked = ((Color) call(getPathColor, state)).getRGB();
		sailed = ((Color) call(getSailingColor, state)).getRGB();
		sailX = (int) call(pivotX, state);
		sailY = (int) call(pivotY, state);
		hints = List.of();
		messages = List.of();
		teleport = null;
		if (inScene)
		{
			texts();
		}
	}

	/** Its texts, as its overlay chooses and places them. */
	private void texts()
	{
		final List<String> above = new ArrayList<>();
		final boolean info = on(Key.SHOW_TRANSPORT_INFO), lost = (boolean) call(unreachable, state);
		if (info && done && lost && (boolean) call(aboard, state))
		{
			above.add("Disembark the boat to resume pathfinding");
		}
		else if (done && !lost)
		{
			final Object plan = call(planFor, planner, search);
			if (!((List<?>) get(planPath, plan)).isEmpty())
			{
				hints(plan, info, above);
			}
		}
		if (lost && on(Key.SHOW_UNREACHABLE_TEXT))
		{
			above.add(String.valueOf(set(Key.UNREACHABLE_TEXT)));
		}
		final Object items = call(missing, annotator, search);
		if (items != null)
		{
			above.add((String) items);
		}
		messages = above;
	}

	private void hints(Object plan, boolean info, List<String> above)
	{
		final List<?> way = (List<?>) get(planPath, plan), all = (List<?>) get(planHints, plan);
		final Player player = client.getLocalPlayer();
		final int me = player == null ? -1 : (int) call(fromInstance, null, client, player.getLocalLocation());
		final boolean home = player != null && house(me), pulsing = on(Key.SHOW_TELEPORT_PULSE);
		final int at = player != null && (home || pulsing) ? Math.max(0, (int) call(progress, null, way, me, amount(Key.RECALCULATE_DISTANCE))) : 0;
		for (int i = 0; pulsing && teleport == null && i < all.size(); i++)
		{
			final int index = (int) get(hintIndex, all.get(i));
			if (index >= at && here(at(way, index)))
			{
				for (Object t : (Collection<?>) get(hintTransports, all.get(i)))
				{
					final Object type = call(transportType, t);
					if (type != null && (boolean) call(isTeleport, type))
					{
						teleport = (Integer) get(hintTile, all.get(i));
					}
				}
			}
		}
		if (!info || player == null)
		{
			return;
		}
		// Inside a house its tiles are not where the route has them, so the way out is named above the player
		for (int i = at; home && i < way.size(); i++)
		{
			final Object exit = house(at(way, i)) ? call(houseExit, annotator, at(way, i), way, i - 1) : null;
			if (exit != null)
			{
				above.add("Exit: " + exit);
				break;
			}
		}

		final List<Hint> found = new ArrayList<>();
		final Map<Integer, Integer> there = new HashMap<>();
		final Object bank = get(planBank, plan);
		final List<?> pickups = bank == null ? List.of() : (List<?>) get(bankPickups, bank);
		final int stop = bank == null ? 0 : (int) get(bankTile, bank), stopIndex = bank == null ? 0 : (int) get(bankIndex, bank);
		if (!pickups.isEmpty() && here(stop))
		{
			final StringBuilder list = new StringBuilder("Pick up: ");
			for (int i = 0; i < pickups.size(); i++)
			{
				list.append(i == 0 ? "" : ", ").append(pickups.get(i));
			}
			found.add(new Hint(stop, there.merge(stop, 1, Integer::sum) - 1, list.toString()));
		}
		final boolean both = on(Key.SHOW_BANK_PICKUP_INFO);
		for (Object h : all)
		{
			final int index = (int) get(hintIndex, h), origin = at(way, index), tile = (int) get(hintTile, h);
			// A visit to the bank is two steps on one tile
			final boolean replaced = !pickups.isEmpty() && !both && origin == stop && (index == stopIndex || index == stopIndex + 1);
			if (here(origin) && !(home && house(origin)) && !replaced)
			{
				for (Object label : (List<?>) get(hintLabels, h))
				{
					found.add(new Hint(tile, there.merge(tile, 1, Integer::sum) - 1, (String) label));
				}
			}
		}
		hints = found;
	}

	private int at(List<?> way, int index)
	{
		return (int) call(position, way.get(index));
	}

	private WorldPoint point(int packed)
	{
		return (WorldPoint) call(unpack, null, packed);
	}

	private boolean house(int packed)
	{
		final WorldPoint p = point(packed);
		return (boolean) call(inHouse, null, p.getX(), p.getY());
	}

	/** Whether it is on the floor that is shown. In a house the floors have other numbers than in the route. */
	private boolean here(int packed)
	{
		return point(packed).getPlane() == client.getTopLevelWorldView().getPlane() || house(packed);
	}

	/** Only the search is asked for in every frame, everything else when that is another one or after a game tick. */
	@Override
	boolean changed(boolean tick)
	{
		if (client.getTopLevelWorldView() == null)
		{
			return false;
		}
		if (tick)
		{
			settings();
		}
		else
		{
			final Object now = call(getSearch, scheduler);
			if (now == search && (now == null || call(getPath, now) == found && (boolean) call(isDone, now) == done))
			{
				return false;
			}
			search();
		}
		// Nothing of a route that is still searched for stays
		final Object[] now = !done || !inScene && !onMap ? new Object[0]
			: new Object[]{path, targets(), inScene, onMap, look, walked, sailed, sailX, sailY, calculating, text, numbered, remaining, hints};
		final boolean other = !Arrays.equals(now, known);
		known = now;
		return other;
	}

	private Object targets()
	{
		return search == null ? Set.of() : call(points, call(getTargets, search));
	}

	/** Works out where the route is on the loaded map, if that is not known yet. */
	private void place(WorldView wv)
	{
		final Object goals = targets();
		if (path == stepsOf && goals.equals(targetsOf) && wv.getScene() == stepsScene && wv.getPlane() == stepsPlane)
		{
			return;
		}
		final int n = path.size();
		steps = new int[n][];
		atSea = new boolean[n];
		housed = new boolean[n];
		int last = 0;
		for (int i = 0; i < n; i++)
		{
			last = at(path, i);
			final WorldPoint p = point(last);
			steps[i] = tiles(wv, p);
			atSea[i] = (boolean) call(sailing, path.get(i));
			housed[i] = steps[i].length > 0 && (boolean) call(inHouse, null, p.getX(), p.getY());
		}
		final List<int[]> unreached = new ArrayList<>();
		for (Object t : (Collection<?>) goals)
		{
			if (n > 0 && (int) t != last)
			{
				unreached.add(tiles(wv, point((int) t)));
			}
		}
		targets = unreached.toArray(new int[0][]);
		stepsOf = path;
		targetsOf = goals;
		stepsScene = wv.getScene();
		stepsPlane = wv.getPlane();
	}

	private static int[] tiles(WorldView wv, WorldPoint p)
	{
		if (!wv.isInstance())
		{
			final int x = p.getX() - wv.getBaseX(), y = p.getY() - wv.getBaseY();
			return p.getPlane() == wv.getPlane() && x >= 0 && y >= 0 && x < wv.getSizeX() && y < wv.getSizeY() ? new int[]{x << 16 | y} : NOWHERE;
		}
		int[] all = NOWHERE;
		for (WorldPoint i : WorldPoint.toLocalInstance(wv, p))
		{
			final int x = i.getX() - wv.getBaseX(), y = i.getY() - wv.getBaseY();
			if (i.getPlane() == wv.getPlane() && x >= 0 && y >= 0 && x < wv.getSizeX() && y < wv.getSizeY())
			{
				all = Arrays.copyOf(all, all.length + 1);
				all[all.length - 1] = x << 16 | y;
			}
		}
		return all;
	}

	// ---- in the scene

	@Override
	void still(Layer to, float scale)
	{
		if (inScene && done && to.view().isTopLevel())
		{
			route(to, scale);
			for (Hint h : hints)
			{
				for (int t : tiles(to.view(), point(h.tile)))
				{
					text(to, x(t), y(t), h.higher, h.text);
				}
			}
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		if (!inScene)
		{
			return;
		}
		if (to.view().isTopLevel())
		{
			if (!done)
			{
				route(to, scale);
			}
			if (look == Look.TRACER)
			{
				tracer(to);
			}
			if (teleport != null)
			{
				pulse(to, scale);
			}
		}
		final Player player = messages.isEmpty() ? null : client.getLocalPlayer();
		if (player != null && player.getWorldView() == to.view())
		{
			final LocalPoint at = player.getLocalLocation();
			for (int i = 0; i < messages.size(); i++)
			{
				text(to, at.getX(), at.getY(), i, messages.get(i));
			}
		}
	}

	private void text(Layer to, float x, float y, int higher, String text)
	{
		to.label(to.view().getPlane(), x, y, 0, text, this.text, Letters.Behind.SHADOW, 0, to.lineHeight() + higher * (to.lineHeight() + GAP));
	}

	private static float x(int tile)
	{
		return (tile >> 16) * TILE + HALF;
	}

	private static float y(int tile)
	{
		return (tile & 0xFFFF) * TILE + HALF;
	}

	/** The plugin draws the route half as solid as its colour says. */
	private static int faint(int argb, int part)
	{
		return (argb >>> 24) / part << 24 | argb & 0xFFFFFF;
	}

	private void route(Layer to, float scale)
	{
		place(to.view());
		taken.clear();
		line(to, true, sailed, LINE * scale);
		final int half = faint(walked, 2);
		switch (look)
		{
			case LINES:
			case ARROW_LINE:
				line(to, false, half, LINE * scale);
				if (look == Look.ARROW_LINE)
				{
					arrows(to);
				}
				break;
			case TRACER:
				line(to, false, faint(walked, 4), LINE * scale);
				unreached(to, new HashSet<>(), new ArrayList<>());
				break;
			default:
				squares(to, half, scale);
		}
	}

	private void squares(Layer to, int color, float scale)
	{
		final int plane = to.view().getPlane();
		// Where the way leads over a tile twice it is not twice as solid
		final Set<Integer> seen = new HashSet<>();
		final List<Mark> marks = new ArrayList<>();
		final List<Integer> turns = new ArrayList<>();
		for (int i = 0; i < steps.length; i++)
		{
			if (atSea[i] || housed[i] || look == Look.TURN_MARKERS && !turn(i))
			{
				continue;
			}
			for (int t : steps[i])
			{
				if (seen.add(t))
				{
					marks.add(new Mark(t >> 16, t & 0xFFFF, plane, 0, color, 0));
					number(to, t, i);
				}
			}
			turns.add(i);
		}
		unreached(to, seen, marks);
		if (look != Look.TURN_MARKERS)
		{
			return;
		}
		for (int i : turns)
		{
			if (steps[i].length == 0)
			{
				continue;
			}
			final int t = steps[i][0], next = i + 1 < steps.length && steps[i + 1].length > 0 ? steps[i + 1][0] : t;
			if (next != t)
			{
				// At the edge it leads over, away from the number
				final float dx = x(next) - x(t), dy = y(next) - y(t), far = (float) Math.hypot(dx, dy), edge = HALF * 0.7f / Math.max(Math.abs(dx), Math.abs(dy));
				to.arrow(plane, x(t) + dx * edge, y(t) + dy * edge, dx / far, dy / far, HALF * 0.25f, text);
			}
			else if (i == steps.length - 1)
			{
				to.ring(plane, x(t), y(t), HALF * 0.45f, text, RING * scale);
			}
		}
	}

	/** Places that were asked for and that the route does not end at. */
	private void unreached(Layer to, Set<Integer> seen, List<Mark> marks)
	{
		for (int[] all : targets)
		{
			for (int t : all)
			{
				if (seen.add(t))
				{
					marks.add(new Mark(t >> 16, t & 0xFFFF, to.view().getPlane(), 0, faint(calculating, 2), 0));
				}
			}
		}
		to.tiles(marks);
	}

	private boolean sailedInto(int i)
	{
		return i > 0 && atSea[i - 1] && atSea[i];
	}

	/** Whether the route has another direction from this step on, starts or ends there. */
	private boolean turn(int i)
	{
		if (i == 0 || i == steps.length - 1 || steps[i - 1].length == 0 || steps[i].length == 0 || steps[i + 1].length == 0)
		{
			return true;
		}
		final int a = steps[i - 1][0], b = steps[i][0], c = steps[i + 1][0];
		return (b >> 16) - (a >> 16) != (c >> 16) - (b >> 16) || (b & 0xFFFF) - (a & 0xFFFF) != (c & 0xFFFF) - (b & 0xFFFF);
	}

	/** From the middle of one tile to that of the next, on foot or at sea. */
	private void line(Layer to, boolean sea, int color, float width)
	{
		final float shiftX = sea ? sailX : 0, shiftY = sea ? sailY : 0;
		boolean drawing = false;
		for (int i = 1; i < steps.length; i++)
		{
			if (sailedInto(i) != sea || steps[i - 1].length == 0 || steps[i].length == 0)
			{
				if (drawing)
				{
					to.endWay(color, width);
				}
				drawing = false;
				continue;
			}
			final int a = steps[i - 1][0], b = steps[i][0];
			if (!drawing)
			{
				drawing = true;
				to.startWay(to.view().getPlane());
				to.way(x(a) + shiftX, y(a) + shiftY);
				if (!sea)
				{
					number(to, a, i - 1);
				}
			}
			if (a == b)
			{
				continue;
			}
			// In between, neighbours have the edge or the corner they share: there the ground can bend. Further apart, it goes straight through the air
			if (!sea && Math.abs((a >> 16) - (b >> 16)) <= 1 && Math.abs((a & 0xFFFF) - (b & 0xFFFF)) <= 1)
			{
				to.way((x(a) + x(b)) / 2, (y(a) + y(b)) / 2);
			}
			to.way(x(b) + shiftX, y(b) + shiftY);
			if (!sea)
			{
				number(to, b, i);
			}
		}
		if (drawing)
		{
			to.endWay(color, width);
		}
	}

	/** Where the direction changes and at the end, their tips in the middle of the tile. */
	private void arrows(Layer to)
	{
		for (int i = 1; i < steps.length; i++)
		{
			if (!sailedInto(i) && steps[i - 1].length > 0 && steps[i].length > 0 && turn(i) && steps[i - 1][0] != steps[i][0])
			{
				final float x = x(steps[i][0]), y = y(steps[i][0]), dx = x - x(steps[i - 1][0]), dy = y - y(steps[i - 1][0]), far = (float) Math.hypot(dx, dy);
				final float size = HALF * 0.35f;
				to.arrow(to.view().getPlane(), x - dx / far * size, y - dy / far * size, dx / far, dy / far, size, walked);
			}
		}
	}

	/** Which step it is, or how many are left. */
	private void number(Layer to, int tile, int step)
	{
		final int all = steps.length;
		if (numbered == 0 || step % numbered != 0 && step != all - 1)
		{
			return;
		}
		final int n = remaining ? all - step - 1 : step;
		if (numbered > 1 && n == 0 || !taken.add(tile))
		{
			return;
		}
		final String s = Integer.toString(n);
		to.digits(to.view().getPlane(), x(tile), y(tile), 0, s, text, Letters.Behind.SHADOW, -to.width(s) / 2, 0);
	}

	/** A marker that runs along the next part of the route. */
	private void tracer(Layer to)
	{
		place(to.view());
		if (steps.length == 0)
		{
			return;
		}
		final int i = (int) (System.currentTimeMillis() / TRACER_STEP % Math.min(steps.length, TRACER_TILES));
		if (steps[i].length == 0 || housed[i])
		{
			return;
		}
		final int plane = to.view().getPlane(), t = steps[i][0];
		to.disc(plane, x(t), y(t), HALF * 0.35f, walked);
		if (i + 1 < steps.length && steps[i + 1].length > 0 && steps[i + 1][0] != t)
		{
			final float dx = x(steps[i + 1][0]) - x(t), dy = y(steps[i + 1][0]) - y(t), far = (float) Math.hypot(dx, dy);
			to.arrow(plane, x(t) + dx / far * HALF * 0.9f, y(t) + dy / far * HALF * 0.9f, dx / far, dy / far, HALF * 0.35f, walked);
		}
	}

	/** Rings that grow and fade around the tile to teleport from. */
	private void pulse(Layer to, float scale)
	{
		for (int t : tiles(to.view(), point(teleport)))
		{
			for (int r = 0; r < 2; r++)
			{
				final float phase = (System.currentTimeMillis() + r * PULSE_TIME / 2) % PULSE_TIME / (float) PULSE_TIME, half = HALF * (1 + phase * 2.6f);
				to.startWay(to.view().getPlane());
				to.way(x(t) - half, y(t) - half);
				to.way(x(t) + half, y(t) - half);
				to.way(x(t) + half, y(t) + half);
				to.way(x(t) - half, y(t) + half);
				to.endRound(Math.round(170 * (1 - phase)) << 24 | pulse & 0xFFFFFF, PULSE * scale);
			}
		}
	}

	// ---- on the minimap

	@Override
	void stillOnMap(MapMarks to, WorldView view)
	{
		if (onMap && done && view.isTopLevel())
		{
			map(to, view);
		}
	}

	@Override
	void onMap(MapPainter to)
	{
		if (onMap && !done)
		{
			final WorldView view = client.getTopLevelWorldView();
			to.on(view);
			map(to, view);
		}
	}

	private void map(MapMarks to, WorldView view)
	{
		place(view);
		for (int i = 0; i < steps.length; i++)
		{
			if (sailedInto(i) && steps[i - 1].length > 0 && steps[i].length > 0)
			{
				// At sea the steps are some tiles apart
				final int a = steps[i - 1][0], b = steps[i][0], dx = (b >> 16) - (a >> 16), dy = (b & 0xFFFF) - (a & 0xFFFF);
				final int n = Math.max(Math.abs(dx), Math.abs(dy));
				for (int s = 1; s <= n; s++)
				{
					to.fill((a >> 16) + Math.round(dx * s / (float) n), (a & 0xFFFF) + Math.round(dy * s / (float) n), sailed);
				}
				continue;
			}
			for (int t : steps[i])
			{
				to.fill(t >> 16, t & 0xFFFF, atSea[i] ? sailed : walked);
			}
		}
		for (int[] all : targets)
		{
			for (int t : all)
			{
				to.fill(t >> 16, t & 0xFFFF, calculating);
			}
		}
	}
}
