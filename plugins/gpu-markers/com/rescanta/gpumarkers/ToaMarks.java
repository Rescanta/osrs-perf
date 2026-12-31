package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.CollisionData;
import net.runelite.api.CollisionDataFlag;
import net.runelite.api.GameObject;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.NpcID;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.util.ColorUtil;

/**
 * The hub plugin Tombs of Amascut: Het's mirrors, his beam and where to put the pickaxe, the puzzles of Scabaras and the way around them,
 * Apmeken's baboons, the health of Akkha's shadows, Ba-Ba's sarcophagi and Kephri's swarms. It works out what to show, and its panels stay
 * with it.
 */
final class ToaMarks extends Takeover
{
	private static final String FEATURES = "com.duckblade.osrs.toa.features.",
		MIRRORS = "het.solver.HetSolverOverlay", BEAM = "het.beamtimer.BeamTimerOverlay", PICKAXE = "het.pickaxe.DepositPickaxeOverlay",
		PUZZLES = "scabaras.overlay.ScabarasOverlay", SKIP = "scabaras.SkipObeliskOverlay", BABOONS = "apmeken.ApmekenBaboonIndicatorOverlay",
		SHADOWS = "boss.akkha.AkkhaShadowHealthOverlay", SARCOPHAGI = "boss.baba.BabaSarcophagusWarning", SWARMS = "boss.kephri.swarmer.SwarmerOverlay";
	private static final String[] ALL = {MIRRORS, BEAM, PICKAXE, PUZZLES, SKIP, BABOONS, SHADOWS, SARCOPHAGI, SWARMS};
	/** Switches the overlay of the puzzles, which is not on the plugin's own list. */
	private static final String PUZZLES_MANAGER = "scabaras.overlay.ScabarasOverlayManager";

	/** As OverlayUtil draws a shape: the plugin leaves both to it. */
	private static final int WIDTH = 2, FILL = 50 << 24;
	private static final int SKIP_WIDTH = 3;
	/** Font sizes in the plugin that look as large as RuneLite's own font. */
	private static final float FONT = 12;

	/** One of its overlays, by the names of its fields. */
	private static final class Part
	{
		private final Object overlay, switched;
		private final Map<String, Field> fields = new HashMap<>();

		/** Switched: what is on the plugin's list for it. */
		private Part(Object overlay, Object switched, String... names) throws NoSuchFieldException
		{
			this.overlay = overlay;
			this.switched = switched;
			for (String name : names)
			{
				fields.put(name, field(overlay.getClass(), name));
			}
		}

		private Object get(String name)
		{
			return Takeover.get(fields.get(name), overlay);
		}
	}

	private final Client client;
	/** Which of its parts are on: the plugin's own list. */
	private Map<?, ?> states = Map.of();
	private Part mirrors, beam, pickaxe, puzzles, skip, baboons, shadows, sarcophagi, swarms;
	private Object config;
	private Class<?> configType;

	private Object solver, raid, beamTimer, addition, lights, matching, obelisks, sequence;
	private Object[][] room, roomObjects;
	private Field solution, puzzleBase, flipsAddition, flipsLights, activeObelisks, completedTiles;
	private Method getScore, getWrong, getX, getY, getState, getTurn;
	private Method getStatue, getProgress;
	private Method isStored, hasPickaxe, getRaidState, getRoom;
	private int pickaxeColor;
	private String pickaxeText;
	private Collection<?> obeliskOrder, sequencePoints, plainBaboons, volatileBaboons;
	private Map<?, ?> tiles, shadowHealth;
	private Field tileAt, tileName, tileColor, tileNumber, tileMatched;
	private Field sarcophagusAt, sarcophagusHealth, sarcophagusScale;
	private Field swarmNpc, swarmWave;
	private Method heals;

	ToaMarks(Client client)
	{
		super("com.duckblade.osrs.toa.TombsOfAmascutPlugin", null, "tombsofamascut");
		this.client = client;
	}

	@Override
	boolean draws(String name)
	{
		if (name.startsWith(FEATURES))
		{
			for (String one : ALL)
			{
				if (name.startsWith(one, FEATURES.length()) && name.length() == FEATURES.length() + one.length())
				{
					return true;
				}
			}
		}
		return false;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.toa();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Object manager = get(field(from.getClass(), "componentManager"), from);
		states = (Map<?, ?>) get(field(manager.getClass(), "states"), manager);
		final Field settings = field(manager.getClass(), "config");
		configType = settings.getType();
		config = get(settings, manager);
		raid = get(field(manager.getClass(), "raidStateTracker"), manager);

		mirrors = part(MIRRORS, "hetSolver", "premoveMode");
		solver = mirrors.get("hetSolver");
		// Live, all of them: the plugin writes into these
		room = (Object[][]) get(field(solver.getClass(), "roomStates"), solver);
		roomObjects = (Object[][]) get(field(solver.getClass(), "roomObjects"), solver);
		solution = field(solver.getClass(), "solution");
		puzzleBase = field(solver.getClass(), "puzzleBase");
		getScore = method(solution.getType(), "getScore", room.getClass());
		getWrong = method(getScore.getReturnType(), "getIncorrectStates");
		final Class<?> state = room.getClass().getComponentType().getComponentType();
		getX = method(state, "getX");
		getY = method(state, "getY");
		getState = method(state, "getState");
		getTurn = method(state, "getOrientation");

		beam = part(BEAM, "beamTimerTracker");
		beamTimer = beam.get("beamTimerTracker");
		getStatue = method(beamTimer.getClass(), "getCasterStatue");
		getProgress = method(beamTimer.getClass(), "getProgress");

		pickaxe = part(PICKAXE, "highlightObjects", "entry", "roomComplete");
		pickaxeColor = ((Color) get(field(pickaxe.overlay.getClass(), "OVERLAY_COLOR"), null)).getRGB();
		pickaxeText = (String) get(field(pickaxe.overlay.getClass(), "WARNING_TEXT"), null);
		final Class<?> util = Class.forName(FEATURES + "het.pickaxe.PickaxeUtil", true, from.getClass().getClassLoader());
		isStored = method(util, "pickaxeIsInStorage", Client.class);
		hasPickaxe = method(util, "hasPickaxe", Client.class);
		getRaidState = method(raid.getClass(), "getCurrentState");
		getRoom = method(getRaidState.getReturnType(), "getCurrentRoom");

		final Object puzzlesSwitch = component(PUZZLES_MANAGER);
		puzzles = new Part(get(field(puzzlesSwitch.getClass(), "scabarasOverlay"), puzzlesSwitch), puzzlesSwitch,
			"additionPuzzleSolver", "lightPuzzleSolver", "matchingPuzzleSolver", "obeliskPuzzleSolver", "sequencePuzzleSolver");
		addition = puzzles.get("additionPuzzleSolver");
		flipsAddition = field(addition.getClass(), "flips");
		lights = puzzles.get("lightPuzzleSolver");
		flipsLights = field(lights.getClass(), "flips");
		matching = puzzles.get("matchingPuzzleSolver");
		tiles = (Map<?, ?>) get(field(matching.getClass(), "discoveredTiles"), matching);
		final Class<?> tile = Class.forName(FEATURES + "scabaras.overlay.MatchingTile", false, from.getClass().getClassLoader());
		tileAt = field(tile, "localPoint");
		tileName = field(tile, "name");
		tileColor = field(tile, "color");
		tileNumber = field(tile, "number");
		tileMatched = field(tile, "matched");
		obelisks = puzzles.get("obeliskPuzzleSolver");
		obeliskOrder = (Collection<?>) get(field(obelisks.getClass(), "obeliskOrder"), obelisks);
		activeObelisks = field(obelisks.getClass(), "activeObelisks");
		sequence = puzzles.get("sequencePuzzleSolver");
		sequencePoints = (Collection<?>) get(field(sequence.getClass(), "points"), sequence);
		completedTiles = field(sequence.getClass(), "completedTiles");

		skip = part(SKIP, "state", "flameLower", "flameUpper");

		baboons = part(BABOONS, "apmekenBaboonIndicator");
		final Object indicator = baboons.get("apmekenBaboonIndicator");
		plainBaboons = (Collection<?>) get(field(indicator.getClass(), "baboons"), indicator);
		volatileBaboons = (Collection<?>) get(field(indicator.getClass(), "volatileBaboons"), indicator);

		shadows = part(SHADOWS, "akkhaShadowHealth");
		final Object health = shadows.get("akkhaShadowHealth");
		shadowHealth = (Map<?, ?>) get(field(health.getClass(), "akkhasShadows"), health);

		sarcophagi = part(SARCOPHAGI, "states");
		final Class<?> sarcophagus = Class.forName(FEATURES + SARCOPHAGI + "$SarcophagusState", false, from.getClass().getClassLoader());
		sarcophagusAt = field(sarcophagus, "localPoint");
		sarcophagusHealth = field(sarcophagus, "healthRatio");
		sarcophagusScale = field(sarcophagus, "healthScale");

		swarms = part(SWARMS, "aliveSwarms");
		final Class<?> swarm = Class.forName(FEATURES + "boss.kephri.swarmer.SwarmNpc", false, from.getClass().getClassLoader());
		swarmNpc = field(swarm, "npc");
		swarmWave = field(swarm, "waveSpawned");
		heals = method(swarms.overlay.getClass(), "canSwarmHealKephri", swarm);
	}

	private Object component(String name) throws NoSuchFieldException
	{
		for (Object o : states.keySet())
		{
			if (o.getClass().getName().equals(FEATURES + name))
			{
				return o;
			}
		}
		throw new NoSuchFieldException(name);
	}

	private Part part(String name, String... fields) throws NoSuchFieldException
	{
		final Object o = component(name);
		return new Part(o, o, fields);
	}

	@Override
	void stop()
	{
		states = Map.of();
		mirrors = beam = pickaxe = puzzles = skip = baboons = shadows = sarcophagi = swarms = null;
		config = solver = raid = beamTimer = addition = lights = matching = obelisks = sequence = null;
		room = roomObjects = null;
		obeliskOrder = sequencePoints = plainBaboons = volatileBaboons = List.of();
		tiles = shadowHealth = Map.of();
		forget();
	}

	/** Its parts are switched one by one, by the room the player is in. */
	@Override
	boolean overlayThere(Overlay overlay)
	{
		return Boolean.TRUE.equals(states.get(puzzles != null && overlay == puzzles.overlay ? puzzles.switched : overlay));
	}

	private boolean on(Part p)
	{
		return Boolean.TRUE.equals(states.get(p.switched));
	}

	// ---- settings

	private String baboonMode, premove;
	private boolean showVolatile, onlyHealing, swarmBold, tileShown, nameShown, numberShown;
	private int melee, magic, ranged, shaman, cursed, thrall, unstable, additionColor, lightColor, healthy, low, swarmColor, matchedOpacity;
	private float baboonWidth, shadowSize, swarmSize;
	/** By the number of the step, and once it is done. */
	private final int[] obeliskColors = new int[6], sequenceColors = new int[6];
	private int obeliskDone, sequenceDone;

	private Object setting(String name)
	{
		try
		{
			return call(configType.getMethod(name), config);
		}
		catch (NoSuchMethodException e)
		{
			throw new IllegalStateException(e);
		}
	}

	private boolean on(String name)
	{
		return (boolean) setting(name);
	}

	private int color(String name)
	{
		return ((Color) setting(name)).getRGB();
	}

	/** From one colour to the other, as the plugin does it. Returns that of steps done. */
	private int steps(int[] to, String start, String end)
	{
		final Color a = (Color) setting(start), b = (Color) setting(end);
		for (int i = 0; i < to.length; i++)
		{
			to[i] = ColorUtil.colorLerp(a, b, i / 5.0).getRGB();
		}
		return ColorUtil.colorWithAlpha(Color.GRAY, a.getAlpha()).getRGB();
	}

	@Override
	void settings()
	{
		baboonMode = ((Enum<?>) setting("apmekenBaboonOutline")).name();
		showVolatile = on("apmekenVolatileBaboonTiles");
		baboonWidth = (int) setting("apmekenBaboonOutlineWidth");
		melee = color("apmekenBaboonColorMelee");
		magic = color("apmekenBaboonColorMage");
		ranged = color("apmekenBaboonColorRange");
		shaman = color("apmekenBaboonColorShaman");
		cursed = color("apmekenBaboonColorCursed");
		thrall = color("apmekenBaboonColorThrall");
		unstable = color("apmekenBaboonColorVolatile");
		additionColor = color("scabarasAdditionTileColor");
		lightColor = color("scabarasLightTileColor");
		obeliskDone = steps(obeliskColors, "scabarasObeliskColorStart", "scabarasObeliskColorEnd");
		sequenceDone = steps(sequenceColors, "scabarasSequenceColorStart", "scabarasSequenceColorEnd");
		tileShown = on("scabarasMatchingDisplayModeTile");
		nameShown = on("scabarasMatchingDisplayModeName");
		numberShown = on("scabarasMatchingDisplayModeNumber");
		matchedOpacity = (int) setting("scabarasMatchingCompletedOpacity");
		healthy = color("babaSarcophagusHealthyColour");
		low = color("babaSarcophagusLowColour");
		shadowSize = (int) setting("akkhaFontSize") / FONT;
		onlyHealing = on("swarmerOnlyLabelHealing");
		swarmColor = color("swarmerFontColor");
		swarmBold = on("useBoldFont");
		swarmSize = (int) setting("swarmerFontSize") / FONT;
	}

	// ---- in the scene

	@Override
	void outlines(Outlines to, float scale)
	{
		if (!to.view().isTopLevel())
		{
			return;
		}
		if (on(mirrors))
		{
			for (Wrong w : wrong())
			{
				final GameObject o = w.state == EMPTY ? (GameObject) roomObjects[w.x][w.y] : null;
				if (o != null)
				{
					to.object(o, new Outlines.Look().hull(RED, FILL, WIDTH * scale));
				}
			}
		}
		if (on(beam))
		{
			beam(to, scale);
		}
		if (on(pickaxe) && !objects().isEmpty() && pickaxeMissing())
		{
			for (Object o : objects())
			{
				to.object((GameObject) o, new Outlines.Look().hull(pickaxeColor, FILL, WIDTH * scale));
			}
		}
		if (on(skip))
		{
			final String way = ((Enum<?>) skip.get("state")).name();
			final GameObject flame = way.equals("UNKNOWN") ? null : (GameObject) skip.get(way.equals("HIGHLIGHT_LOWER") ? "flameLower" : "flameUpper");
			if (flame != null)
			{
				to.object(flame, new Outlines.Look().outline(Color.GREEN.getRGB(), SKIP_WIDTH * scale, 0));
			}
		}
		if (on(baboons) && baboonMode.equals("OUTLINE"))
		{
			for (Object o : plainBaboons)
			{
				final int color = color((NPC) o);
				if (color != 0)
				{
					to.character((NPC) o).outline(color, baboonWidth * scale, 0);
				}
			}
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		if (!to.view().isTopLevel())
		{
			return;
		}
		if (on(mirrors))
		{
			mirrors(to, scale);
		}
		if (on(pickaxe))
		{
			final GameObject entry = (GameObject) pickaxe.get("entry");
			if (entry != null && pickaxeMissing())
			{
				final LocalPoint at = entry.getLocalLocation();
				to.label(to.view().getPlane(), at.getX(), at.getY(), pickaxeText, pickaxeColor);
			}
		}
		if (on(puzzles))
		{
			flips(to, (Collection<?>) get(flipsAddition, addition), additionColor, scale);
			flips(to, (Collection<?>) get(flipsLights, lights), lightColor, scale);
			steps(to, obeliskOrder, (int) get(activeObelisks, obelisks), obeliskColors, obeliskDone, scale);
			steps(to, sequencePoints, (int) get(completedTiles, sequence), sequenceColors, sequenceDone, scale);
			pairs(to, scale);
		}
		if (on(baboons))
		{
			baboons(to, scale);
		}
		if (on(shadows))
		{
			for (Map.Entry<?, ?> e : shadowHealth.entrySet())
			{
				final int health = (Integer) e.getValue();
				if (health > 0)
				{
					number(to, ((NPC) e.getKey()).getLocalLocation(), health, 0xFFFFFFFF, Letters.Behind.SHADOW, 0, shadowSize);
				}
			}
		}
		if (on(sarcophagi))
		{
			for (Object s : ((Map<?, ?>) sarcophagi.get("states")).values())
			{
				final LocalPoint at = (LocalPoint) get(sarcophagusAt, s);
				final boolean hurt = (int) get(sarcophagusHealth, s) <= (int) get(sarcophagusScale, s) / 2;
				to.area(to.view().getPlane(), at.getX(), at.getY(), 1, hurt ? low : healthy, 0, scale, Layer.Style.WHOLE);
			}
		}
		if (on(swarms))
		{
			swarms(to);
		}
	}

	/** In the middle of a place. Lower: by so many pixels of the font. */
	private static void number(Layer to, LocalPoint at, int number, int argb, Letters.Behind behind, int lower, float size)
	{
		if (at != null)
		{
			final String text = number >= 0 && number < NUMBERS.length ? NUMBERS[number] : Integer.toString(number);
			to.digits(to.view().getPlane(), at.getX(), at.getY(), 0, text, argb, behind, -to.width(text) / 2, -lower, size);
		}
	}

	private static final String[] NUMBERS = new String[512];

	static
	{
		for (int i = 0; i < NUMBERS.length; i++)
		{
			NUMBERS[i] = Integer.toString(i);
		}
	}

	// ---- Het

	private static final int RED = 0xFFFF0000, GREEN = 0xFF2CA82C, BLOCKED = 0x40FFC800;
	/** What should be on a tile, as in HetTileState. */
	private static final int EMPTY = 0, MIRROR = 1;
	/** By the way a mirror is turned, north-east first and with the clock: where one walks to push it into its place. */
	private static final int[] PUSH_X = {0, 1, 0, -1}, PUSH_Y = {1, 0, -1, 0};
	/** Flags for a wall between it and who pushes it, on its own tile and on theirs. */
	private static final int[]
		OWN_SIDE = {CollisionDataFlag.BLOCK_MOVEMENT_SOUTH, CollisionDataFlag.BLOCK_MOVEMENT_WEST, CollisionDataFlag.BLOCK_MOVEMENT_NORTH, CollisionDataFlag.BLOCK_MOVEMENT_EAST},
		THEIR_SIDE = {CollisionDataFlag.BLOCK_MOVEMENT_NORTH, CollisionDataFlag.BLOCK_MOVEMENT_EAST, CollisionDataFlag.BLOCK_MOVEMENT_SOUTH, CollisionDataFlag.BLOCK_MOVEMENT_WEST};
	private static final int WHOLE_TILE = CollisionDataFlag.BLOCK_MOVEMENT_FLOOR | CollisionDataFlag.BLOCK_MOVEMENT_FLOOR_DECORATION | CollisionDataFlag.BLOCK_MOVEMENT_FULL;
	/** The arrow that points there, to the right and ahead of the middle of a tile, in parts without dents. */
	private static final float[][] ARROW = {{16, -32, 16, 0, -16, 0, -16, -32}, {40, 0, 0, 40, -40, 0}}, COMPACT = {{64, 64, 0, 96, -64, 64}};

	/** A tile that is not as the solution needs it. */
	private static final class Wrong
	{
		private int x, y, state, turn;
	}

	private List<Wrong> wrong = List.of();
	/** What it was worked out from. */
	private Object solved;
	private Object[][] seen;

	private void forget()
	{
		wrong = List.of();
		solved = seen = null;
	}

	/** Asks the plugin again only when something in the room has changed: it goes through the whole solution. */
	private List<Wrong> wrong()
	{
		final Object now = get(solution, solver);
		if (now == null)
		{
			forget();
			return wrong;
		}
		boolean same = now == solved;
		if (seen == null)
		{
			seen = new Object[room.length][room[0].length];
			same = false;
		}
		for (int x = 0; x < seen.length; x++)
		{
			final Object[] was = seen[x], is = room[x];
			for (int y = 0; y < was.length; y++)
			{
				if (was[y] != is[y])
				{
					was[y] = is[y];
					same = false;
				}
			}
		}
		if (!same)
		{
			solved = now;
			wrong = new ArrayList<>();
			for (Object o : (Collection<?>) call(getWrong, call(getScore, now, (Object) room)))
			{
				final Wrong w = new Wrong();
				w.x = (int) call(getX, o);
				w.y = (int) call(getY, o);
				w.state = (int) call(getState, o);
				w.turn = (int) call(getTurn, o);
				wrong.add(w);
			}
		}
		return wrong;
	}

	private void mirrors(Layer to, float scale)
	{
		final List<Wrong> all = wrong();
		final Point base = all.isEmpty() ? null : (Point) get(puzzleBase, solver);
		if (base == null)
		{
			return;
		}
		final String mode = ((Enum<?>) mirrors.get("premoveMode")).name();
		final int plane = to.view().getPlane();
		final CollisionData[] maps = mode.equals("OFF") ? null : to.view().getCollisionMaps();
		final CollisionData map = maps == null ? null : maps[plane];
		for (Wrong w : all)
		{
			if (w.state != MIRROR)
			{
				continue;
			}
			final int x = base.getX() + w.x, y = base.getY() + w.y, turn = w.turn & 3;
			final int middleX = x * 128 + 64, middleY = y * 128 + 64;
			to.area(plane, middleX, middleY, 1, RED, FILL, WIDTH * scale, Layer.Style.WHOLE);
			// Half of the tile, without the corner the mirror looks away from
			final int without = 4 - turn & 3;
			to.startWay(plane);
			for (int i = 1; i < 4; i++)
			{
				final int corner = without + i & 3;
				to.way(middleX + (corner == 1 || corner == 2 ? 64 : -64), middleY + (corner > 1 ? 64 : -64));
			}
			to.fillWay(RED);
			if (mode.equals("OFF"))
			{
				continue;
			}

			final int ahead = PUSH_X[turn], up = PUSH_Y[turn], fromX = x - ahead, fromY = y - up;
			boolean blocked = false;
			if (map != null)
			{
				final int[][] flags = map.getFlags();
				blocked = (flags[x][y] & (WHOLE_TILE | OWN_SIDE[turn])) != 0 || (flags[fromX][fromY] & (WHOLE_TILE | THEIR_SIDE[turn])) != 0;
			}
			for (float[] part : mode.equals("ARROW") ? ARROW : COMPACT)
			{
				to.startWay(plane);
				for (int i = 0; i < part.length; i += 2)
				{
					to.way(fromX * 128 + 64 + part[i] * up + part[i + 1] * ahead, fromY * 128 + 64 - part[i] * ahead + part[i + 1] * up);
				}
				to.fillWay(blocked ? BLOCKED : GREEN);
			}
		}
	}

	/** RuneLite's round timers are 25 pixels wide. */
	private static final float CLOCK = 12.5f;

	private void beam(Outlines to, float scale)
	{
		final GameObject statue = (GameObject) call(getStatue, beamTimer);
		final double left = statue == null ? -1 : (double) call(getProgress, beamTimer);
		if (left >= 0)
		{
			final LocalPoint at = statue.getLocalLocation();
			final int color = (left == 0 ? Color.GREEN : Color.CYAN).getRGB();
			to.clock(at.getX(), Perspective.getTileHeight(client, at, to.view().getPlane()), at.getY(), CLOCK, 1 - left, color, color, scale);
		}
	}

	/** Where a pickaxe can be put. */
	private Collection<?> objects()
	{
		final Map<?, ?> objects = (Map<?, ?>) pickaxe.get("highlightObjects");
		return objects == null ? List.of() : objects.keySet();
	}

	/** Whether the plugin would remind of it now. */
	private boolean pickaxeMissing()
	{
		if ((boolean) call(isStored, null, client))
		{
			return false;
		}
		final Object in = call(getRoom, call(getRaidState, raid));
		return in == null || !((Enum<?>) in).name().equals("HET") || (boolean) pickaxe.get("roomComplete") && (boolean) call(hasPickaxe, null, client);
	}

	// ---- Scabaras

	private static void tile(Layer to, LocalPoint at, int argb, float scale)
	{
		to.area(to.view().getPlane(), at.getX(), at.getY(), 1, argb, Math.min(argb >>> 24, FILL >>> 24) << 24, WIDTH * scale, Layer.Style.WHOLE);
	}

	/** Tiles to step on. */
	private static void flips(Layer to, Collection<?> points, int argb, float scale)
	{
		for (Object p : points)
		{
			tile(to, (LocalPoint) p, argb, scale);
		}
	}

	/** Tiles in their order. */
	private static void steps(Layer to, Collection<?> points, int done, int[] colors, int colorDone, float scale)
	{
		int i = 0;
		for (Object p : points)
		{
			final int argb = i < done ? colorDone : colors[Math.min(i, colors.length - 1)];
			tile(to, (LocalPoint) p, argb, scale);
			number(to, (LocalPoint) p, ++i, argb, Letters.Behind.SHADOW, to.lineHeight() / 3, 1);
		}
	}

	private void pairs(Layer to, float scale)
	{
		if (!tileShown && !nameShown && !numberShown)
		{
			return;
		}
		for (Object t : tiles.values())
		{
			final LocalPoint at = (LocalPoint) get(tileAt, t);
			int argb = ((Color) get(tileColor, t)).getRGB();
			if ((boolean) get(tileMatched, t))
			{
				argb = argb & 0xFFFFFF | matchedOpacity << 24;
			}
			if (tileShown)
			{
				tile(to, at, argb, scale);
			}
			final int number = numberShown ? (int) get(tileNumber, t) : 0;
			if (nameShown)
			{
				final String name = (String) get(tileName, t);
				to.label(to.view().getPlane(), at.getX(), at.getY(), 0, numberShown ? number + " - " + name : name, argb, Letters.Behind.SHADOW,
					0, -to.lineHeight() / 3, 1);
			}
			else if (numberShown)
			{
				number(to, at, number, argb, Letters.Behind.SHADOW, to.lineHeight() / 3, 1);
			}
		}
	}

	// ---- Apmeken, Kephri

	/** 0 for those without. */
	private int color(NPC baboon)
	{
		switch (baboon.getId())
		{
			case NpcID.TOA_PATH_APMEKEN_BABOON_MELEE_1:
			case NpcID.TOA_PATH_APMEKEN_BABOON_MELEE_2:
				return melee;
			case NpcID.TOA_PATH_APMEKEN_BABOON_MAGIC_1:
			case NpcID.TOA_PATH_APMEKEN_BABOON_MAGIC_2:
				return magic;
			case NpcID.TOA_PATH_APMEKEN_BABOON_RANGED_1:
			case NpcID.TOA_PATH_APMEKEN_BABOON_RANGED_2:
				return ranged;
			case NpcID.TOA_PATH_APMEKEN_BABOON_SHAMAN:
				return shaman;
			case NpcID.TOA_PATH_APMEKEN_BABOON_CURSED:
				return cursed;
			case NpcID.TOA_PATH_APMEKEN_BABOON_THRALL:
				return thrall;
			default:
				return 0;
		}
	}

	/** The colours in the settings are those of the filling, lines are solid. */
	private void baboons(Layer to, float scale)
	{
		final boolean really = baboonMode.equals("TRUE_TILE");
		if (really || baboonMode.equals("TILE"))
		{
			for (Object o : plainBaboons)
			{
				final NPC npc = (NPC) o;
				final int color = color(npc);
				final NPCComposition c = color == 0 ? null : npc.getTransformedComposition();
				if (c != null)
				{
					tile(to, npc, c.getSize(), really, !really, color | 0xFF000000, color, baboonWidth * scale, Layer.Style.WHOLE);
				}
			}
		}
		if (showVolatile)
		{
			for (Object o : volatileBaboons)
			{
				final LocalPoint at = ((NPC) o).getLocalLocation();
				if (at != null)
				{
					to.area(to.view().getPlane(), at.getX(), at.getY(), 3, unstable | 0xFF000000, unstable, baboonWidth * scale, Layer.Style.WHOLE);
				}
			}
		}
	}

	private final Map<WorldPoint, Integer> onTile = new HashMap<>();

	/** Below each other where several share a tile. */
	private void swarms(Layer to)
	{
		onTile.clear();
		for (Object s : ((Map<?, ?>) swarms.get("aliveSwarms")).values())
		{
			final NPC npc = (NPC) get(swarmNpc, s);
			final int before = onTile.merge(npc.getWorldLocation(), 1, Integer::sum) - 1;
			if (!onlyHealing || (boolean) call(heals, swarms.overlay, s))
			{
				final LocalPoint at = npc.getLocalLocation();
				if (at != null)
				{
					to.label(to.view().getPlane(), at.getX(), at.getY(), 0, NUMBERS[Math.min((int) get(swarmWave, s), NUMBERS.length - 1)], swarmColor,
						swarmBold ? Letters.Behind.BOLD_AROUND : Letters.Behind.AROUND, 0, -before * to.lineHeight(), swarmSize);
				}
			}
		}
	}
}
