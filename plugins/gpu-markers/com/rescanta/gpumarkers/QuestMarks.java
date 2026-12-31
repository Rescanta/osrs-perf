package com.rescanta.gpumarkers;

import com.google.common.collect.Multimap;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.ItemLayer;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Point;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.worldmap.WorldMapData;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/**
 * The hub plugin Quest Helper: what the step a quest is at shows in the scene and on the minimap. Every step draws itself there, and some
 * quests have steps with drawing code of their own. We draw for those whose code we know, by what their fields say. The others go on
 * drawing themselves, in the overlays rest() and mapRest(). Panels, interfaces and the world map stay with the plugin.
 */
final class QuestMarks extends Takeover
{
	private static final String ROOT = "com.questhelper.", OVERLAYS = ROOT + "overlays.QuestHelper", STEPS = ROOT + "steps.";
	private static final String WORLD_OVERLAY = OVERLAYS + "WorldOverlay", ARROW_OVERLAY = OVERLAYS + "WorldArrowOverlay", LINE_OVERLAY = OVERLAYS + "WorldLineOverlay",
		MAP_OVERLAY = OVERLAYS + "MinimapOverlay";

	/** As OverlayUtil draws a shape, and one that lights up below the mouse. */
	private static final int WIDTH = 2, FILL = 50 << 24, HOVER_WIDTH = 1, HOVER_FILL = 20 << 24;
	/** The plugin's: how far above the ground a picture and an arrow are, how far above an NPC or an object an arrow is, in pixels. */
	private static final int UP = 30, ABOVE_NPC = 15, ABOVE_OBJECT = 20;
	/** Items further away are not marked. */
	private static final int REACH = 2350;
	/** The arrow is there in the first two of four ticks. */
	private static final int BLINK = 2;

	private enum Style
	{
		NONE, OUTLINE, CONVEX_HULL, CLICK_BOX, TILE
	}

	private final Client client;
	private final SpriteManager sprites;

	private Plugin plugin;
	private Object config;
	private Class<?> configType;
	private Method getSelectedQuest, getBackgroundHelpers, getObjectManager, isInCutscene, getCurrentStep, getActiveStep, isAllowInCutscene;
	private Class<?> questStep, detailedStep, npcStep, objectStep, itemStep, tileStep, digStep, conditionalStep, ownerStep;
	private Method worldHint, arrowHint, lineHint, mapHint, objectsHint;
	private Field conditionalCurrent, ownerCurrent;
	private Field icon, iconItem, customIcons, visibility, npcs, definedPoint, worldPoint, zones, linePoints, markedTiles, tileHighlights, requirements, mapPoint, currentRender,
		hideArrow, hideMapLines, neededIcon, objectList, closestObject, objectReach, forceClickbox;
	private Method isNeeded, isFocused, isVisible, getSpade, getIconTarget, getIcon, getTilePoint, getTileIcon, getLeast, getMinX, getMaxX, getMinY, getMaxY;
	private Method renderMapLines, mapArea, onMapArea, turnMapPoint, getMapPoint;

	private Style npcStyle = Style.NONE, objectStyle = Style.NONE, itemStyle = Style.NONE;
	private int color, dark, hoverFill;
	private float width, feather;
	private boolean symbols, arrows, flash, lines, shown;

	/** What the steps of one class draw, and whether by code we know: then we do it, else they do. */
	private final class Kind
	{
		/** The step it is at, which draws in its place; null if it draws itself. */
		private final Field worldBy, arrowBy, lineBy;
		private final boolean world, arrow, line, map;
		/** Not even this: it is a step without anything in the scene. */
		private final boolean noWorld, noArrow, noLine, noMap;
		private final boolean objects, tile, spade, tileIcon, arrowOnObject, arrowOnItems, mapArrowOnObject;

		private Kind(Class<?> c)
		{
			final Class<?> w = says(c, worldHint), a = says(c, arrowHint), l = says(c, lineHint), m = says(c, mapHint);
			worldBy = by(w);
			arrowBy = by(a);
			lineBy = by(l);
			noWorld = w == questStep;
			noArrow = a == questStep;
			noLine = l == questStep;
			noMap = m == questStep;

			final Class<?> icon = says(c, "renderTileIcon", Graphics2D.class), arrow = says(c, "renderArrow", Graphics2D.class), mapArrow = says(c, "renderMinimapArrow", Graphics2D.class);
			objects = w == objectStep;
			tile = w == tileStep;
			spade = w == digStep;
			tileIcon = icon == detailedStep;
			world = (w == detailedStep || objects || tile || spade) && (tileIcon || icon == npcStep || icon == objectStep);
			arrowOnObject = arrow == objectStep;
			arrowOnItems = arrow == itemStep;
			this.arrow = a == detailedStep && (arrow == detailedStep || arrowOnObject || arrowOnItems);
			line = l == detailedStep;
			mapArrowOnObject = mapArrow == objectStep;
			map = m == detailedStep && says(c, "renderMapArrows", Graphics2D.class) == detailedStep && says(c, renderMapLines) == detailedStep
				&& (mapArrow == detailedStep || mapArrowOnObject);
		}

		private Field by(Class<?> says)
		{
			return says == conditionalStep ? conditionalCurrent : says == ownerStep ? ownerCurrent : null;
		}

		private Class<?> says(Class<?> c, Method m)
		{
			return says(c, m.getName(), m.getParameterTypes());
		}

		/** The class whose method this is, or null. */
		private Class<?> says(Class<?> c, String name, Class<?>... parameters)
		{
			for (Class<?> k = c; k != null; k = k.getSuperclass())
			{
				try
				{
					k.getDeclaredMethod(name, parameters);
					return k;
				}
				catch (NoSuchMethodException e)
				{
					// Inherited
				}
			}
			return null;
		}
	}

	private final Map<Class<?>, Kind> kinds = new HashMap<>();

	/** Of this frame: the steps we draw for, those that draw themselves, and the one with the marks on the minimap. */
	private final List<Object> worlds = new ArrayList<>(), ownWorlds = new ArrayList<>();
	private Object arrow, ownArrow, line, ownLine, map, ownMap;
	private boolean cutscene;
	/** The objects of these steps that are close enough, and the items on the ground that are needed; the step of each. */
	private final List<TileObject> objects = new ArrayList<>();
	private final List<Tile> items = new ArrayList<>();
	private final List<Object> objectOf = new ArrayList<>(), itemOf = new ArrayList<>();
	/** Of the last tick: whether something on this tile is needed. It means looking through all the player has. */
	private final Map<Object, Map<Tile, Boolean>> needed = new IdentityHashMap<>();
	private List<?> baked = List.of();
	private final Outlines.Look look = new Outlines.Look();

	QuestMarks(Client client, SpriteManager sprites)
	{
		super(ROOT + "QuestHelperPlugin", null, "questhelper");
		this.client = client;
		this.sprites = sprites;
	}

	@Override
	boolean draws(String name)
	{
		return name.equals(WORLD_OVERLAY) || name.equals(ARROW_OVERLAY) || name.equals(LINE_OVERLAY);
	}

	@Override
	String mapOverlay()
	{
		return MAP_OVERLAY;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.questHelper();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final ClassLoader loader = from.getClass().getClassLoader();
		final Class<?> type = from.getClass();
		getSelectedQuest = method(type, "getSelectedQuest");
		getBackgroundHelpers = method(type, "getBackgroundHelpers");
		getObjectManager = method(type, "getRuneliteObjectManager");
		isInCutscene = method(type, "isInCutscene");
		getCurrentStep = method(Class.forName(ROOT + "questhelpers.QuestHelper", true, loader), "getCurrentStep");
		objectsHint = method(getObjectManager.getReturnType(), "makeWorldOverlayHint", Graphics2D.class);

		questStep = step(loader, "QuestStep");
		detailedStep = step(loader, "DetailedQuestStep");
		npcStep = step(loader, "NpcStep");
		objectStep = step(loader, "ObjectStep");
		itemStep = step(loader, "ItemStep");
		tileStep = step(loader, "TileStep");
		digStep = step(loader, "DigStep");
		conditionalStep = step(loader, "ConditionalStep");
		ownerStep = step(loader, "DetailedOwnerStep");
		getActiveStep = method(questStep, "getActiveStep");
		isAllowInCutscene = method(questStep, "isAllowInCutscene");
		worldHint = method(questStep, "makeWorldOverlayHint", Graphics2D.class, type);
		arrowHint = method(questStep, "makeWorldArrowOverlayHint", Graphics2D.class, type);
		lineHint = method(questStep, "makeWorldLineOverlayHint", Graphics2D.class, type);
		mapHint = method(questStep, "makeDirectionOverlayHint", Graphics2D.class, type);
		conditionalCurrent = field(conditionalStep, "currentStep");
		ownerCurrent = field(ownerStep, "currentStep");

		icon = field(questStep, "icon");
		iconItem = field(questStep, "iconItemID");
		customIcons = field(questStep, "customIcons");
		visibility = field(questStep, "visibilityHelper");
		isVisible = method(visibility.getType(), "isObjectVisible", TileObject.class);
		npcs = field(detailedStep, "npcs");
		definedPoint = field(detailedStep, "definedPoint");
		worldPoint = field(definedPoint.getType(), "worldPoint");
		zones = field(detailedStep, "highlightZones");
		linePoints = field(detailedStep, "linePoints");
		markedTiles = field(detailedStep, "markedTiles");
		tileHighlights = field(detailedStep, "tileHighlights");
		requirements = field(detailedStep, "requirements");
		mapPoint = field(detailedStep, "mapPoint");
		currentRender = field(detailedStep, "currentRender");
		hideArrow = field(detailedStep, "hideWorldArrow");
		hideMapLines = field(detailedStep, "hideMinimapLines");
		neededIcon = field(detailedStep, "iconToUseForNeededItems");
		isNeeded = method(detailedStep, "isReqValidForItemHighlighting", Class.forName(ROOT + "requirements.Requirement", true, loader), Collection.class);
		isFocused = method(detailedStep, "passesFocusChecks", NPC.class);
		renderMapLines = method(detailedStep, "renderMapLines", Graphics2D.class);
		objectList = field(objectStep, "objects");
		closestObject = field(objectStep, "closestObject");
		objectReach = field(objectStep, "maxRenderDistance");
		forceClickbox = field(objectStep, "forceClickboxHighlight");
		getSpade = method(digStep, "getSpadeImage");

		final Class<?> stepIcon = Class.forName(ROOT + "util.QuestStepIcon", true, loader), tile = Class.forName(ROOT + "tools.QuestTile", true, loader),
			zone = Class.forName(ROOT + "requirements.zone.Zone", true, loader), perspective = Class.forName(STEPS + "tools.QuestPerspective", true, loader);
		getIconTarget = method(stepIcon, "getTargetId");
		getIcon = method(stepIcon, "getIcon");
		getTilePoint = method(tile, "getWorldPoint");
		getTileIcon = method(tile, "getIconID");
		getLeast = method(zone, "getMinWorldPoint");
		getMinX = method(zone, "getMinX");
		getMaxX = method(zone, "getMaxX");
		getMinY = method(zone, "getMinY");
		getMaxY = method(zone, "getMaxY");
		mapArea = method(perspective, "getWorldMapClipArea", Client.class);
		onMapArea = method(perspective, "mapWorldPointToGraphicsPoint", Client.class, WorldPoint.class);
		turnMapPoint = method(Class.forName(STEPS + "overlay.DirectionArrow", true, loader), "renderWorldMapArrow", Rectangle.class, Point.class, mapPoint.getType());
		getMapPoint = mapPoint.getType().getMethod("getWorldPoint");

		final Method getConfig = method(type, "getConfig");
		configType = getConfig.getReturnType();
		config = call(getConfig, from);
		plugin = from;
	}

	private static Class<?> step(ClassLoader loader, String name) throws ClassNotFoundException
	{
		return Class.forName(STEPS + name, true, loader);
	}

	@Override
	void stop()
	{
		plugin = null;
		config = null;
		kinds.clear();
		none();
		needed.clear();
		baked = List.of();
		wayPoints = List.of();
		ways = List.of();
		placed = List.of();
		placedOf = null;
	}

	private Object set(String name)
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

	private Style style(String name)
	{
		return Style.valueOf(((Enum<?>) set(name)).name());
	}

	@Override
	void settings()
	{
		npcStyle = style("highlightStyleNpcs");
		objectStyle = style("highlightStyleObjects");
		itemStyle = style("highlightStyleGroundItems");
		symbols = (boolean) set("showSymbolOverlay");
		arrows = (boolean) set("showMiniMapArrow");
		flash = (boolean) set("haveMinimapArrowFlash");
		lines = (boolean) set("showWorldLines");
		width = (int) set("outlineThickness");
		feather = (int) set("outlineFeathering");
		final Color c = (Color) set("targetOverlayColor");
		color = c.getRGB();
		dark = c.darker().getRGB();
		hoverFill = HOVER_FILL | color & 0xFFFFFF;
		// Without any of them the plugin leaves out tiles and zones too
		shown = symbols || npcStyle != Style.NONE || objectStyle != Style.NONE || itemStyle != Style.NONE;
	}

	// ---- which steps there are

	@Override
	boolean changed(boolean tick)
	{
		if (tick)
		{
			needed.clear();
			placedOf = null;
		}
		find();
		final List<Object> now = new ArrayList<>();
		final Player me = client.getLocalPlayer();
		now.add(new Same(me == null ? null : me.getWorldView()));
		for (Object step : worlds)
		{
			final List<?> marked = copy((List<?>) get(markedTiles, step));
			now.addAll(Arrays.asList(new Same(step), point(step), get(icon, step), copy((List<?>) get(zones, step)), marked));
			if (marked != null)
			{
				for (Object tile : marked)
				{
					if (tile != null)
					{
						now.add(sprites.getSprite((int) call(getTileIcon, tile), 0) != null);
					}
				}
			}
		}
		now.add(copy(line == null ? null : (List<?>) get(linePoints, line)));
		if (now.equals(baked))
		{
			return false;
		}
		baked = now;
		return true;
	}

	private static List<?> copy(List<?> list)
	{
		return list == null ? null : new ArrayList<>(list);
	}

	/** Steps are compared by whether they are the same one. */
	private static final class Same
	{
		private final Object of;

		private Same(Object of)
		{
			this.of = of;
		}

		@Override
		public boolean equals(Object o)
		{
			return o instanceof Same && ((Same) o).of == of;
		}

		@Override
		public int hashCode()
		{
			return System.identityHashCode(of);
		}
	}

	private void none()
	{
		worlds.clear();
		ownWorlds.clear();
		arrow = ownArrow = line = ownLine = map = ownMap = null;
		objects.clear();
		objectOf.clear();
		items.clear();
		itemOf.clear();
	}

	private void find()
	{
		none();
		cutscene = (boolean) call(isInCutscene, plugin);
		final Player me = client.getLocalPlayer();
		if (me == null || me.getWorldView() == null)
		{
			return;
		}
		final Object quest = call(getSelectedQuest, plugin), step = quest == null ? null : call(getCurrentStep, quest);
		if (step != null)
		{
			final Object active = call(getActiveStep, step);
			if (shown && (!cutscene || active != null && (boolean) call(isAllowInCutscene, active)))
			{
				world(step);
			}
			if (!cutscene)
			{
				arrow(step);
				if (lines)
				{
					line(step);
				}
				if (active != null)
				{
					final Kind k = kind(active);
					map = k.map ? active : null;
					ownMap = k.map || k.noMap ? null : active;
				}
			}
		}
		if (shown && !cutscene)
		{
			for (Object helper : ((Map<?, ?>) call(getBackgroundHelpers, plugin)).values())
			{
				world(call(getCurrentStep, helper));
			}
		}
		for (Object s : worlds)
		{
			((List<?>) get(npcs, s)).removeIf(n -> ((NPC) n).getId() == -1);
			items(s, me);
			if (kind(s).objects)
			{
				objects(s, me, true);
			}
		}
		if (arrow != null && kind(arrow).arrowOnObject && ownWorlds.contains(arrow))
		{
			// It would find out while it draws itself, which is too late for our arrow
			objects(arrow, me, false);
		}
	}

	private Kind kind(Object step)
	{
		Kind k = kinds.get(step.getClass());
		if (k == null)
		{
			kinds.put(step.getClass(), k = new Kind(step.getClass()));
		}
		return k;
	}

	private void world(Object step)
	{
		while (step != null)
		{
			final Kind k = kind(step);
			if (k.worldBy == null)
			{
				if (!k.noWorld)
				{
					(k.world ? worlds : ownWorlds).add(step);
				}
				return;
			}
			step = get(k.worldBy, step);
		}
	}

	private void arrow(Object step)
	{
		while (step != null)
		{
			final Kind k = kind(step);
			if (k.arrowBy == null)
			{
				arrow = k.arrow ? step : null;
				ownArrow = k.arrow || k.noArrow ? null : step;
				return;
			}
			step = get(k.arrowBy, step);
		}
	}

	private void line(Object step)
	{
		while (step != null)
		{
			final Kind k = kind(step);
			if (k.lineBy == null)
			{
				line = k.line ? step : null;
				ownLine = k.line || k.noLine ? null : step;
				return;
			}
			step = get(k.lineBy, step);
		}
	}

	private void items(Object step, Player me)
	{
		@SuppressWarnings("unchecked") final Multimap<Tile, Integer> all = (Multimap<Tile, Integer>) get(tileHighlights, step);
		if (all.isEmpty())
		{
			return;
		}
		final Map<Tile, Boolean> known = needed.computeIfAbsent(step, s -> new IdentityHashMap<>());
		for (Tile t : all.keySet())
		{
			final LocalPoint at = t.getLocalLocation();
			final WorldPoint on = t.getWorldLocation();
			if (at != null && on != null && t.getItemLayer() != null && on.getPlane() == me.getWorldLocation().getPlane() && at.distanceTo(me.getLocalLocation()) <= REACH
				&& known.computeIfAbsent(t, k -> needed(step, all.get(k))))
			{
				items.add(t);
				itemOf.add(step);
			}
		}
	}

	private boolean needed(Object step, Collection<Integer> ids)
	{
		for (Object requirement : (List<?>) get(requirements, step))
		{
			if ((boolean) call(isNeeded, step, requirement, ids))
			{
				return true;
			}
		}
		return false;
	}

	/** The step wants to know which one is closest, for its arrow. */
	private void objects(Object step, Player me, boolean draw)
	{
		final List<?> all = (List<?>) get(objectList, step);
		final WorldPoint mine = all.isEmpty() ? null : real(me.getWorldView(), me.getWorldLocation());
		if (mine == null)
		{
			return;
		}
		final int reach = (int) get(objectReach, step);
		int closest = Integer.MAX_VALUE;
		TileObject first = null;
		for (Object each : all)
		{
			final TileObject o = (TileObject) each;
			final WorldPoint at = o.getWorldView() == null ? null : real(o.getWorldView(), o.getWorldLocation());
			final int away = at == null ? Integer.MAX_VALUE : at.distanceTo(mine);
			if (away > reach || at == null)
			{
				continue;
			}
			if (first == null || away < closest)
			{
				first = o;
				closest = away;
			}
			if (draw)
			{
				objects.add(o);
				objectOf.add(step);
			}
		}
		if (first != null && get(closestObject, step) != first)
		{
			try
			{
				closestObject.set(step, first);
			}
			catch (IllegalAccessException e)
			{
				throw new IllegalStateException(e);
			}
		}
	}

	// ---- places

	/** As QuestPerspective.getWorldPointConsideringWorldView: on the main map, and where a copied part of it comes from. */
	private WorldPoint real(WorldView view, WorldPoint at)
	{
		final WorldView main = client.getTopLevelWorldView();
		if (at == null || view == main && !main.isInstance())
		{
			return at;
		}
		final LocalPoint here = LocalPoint.fromWorld(view, at), there = here == null ? null : onMain(here);
		return there == null ? at : WorldPoint.fromLocalInstance(client, there, main.getPlane());
	}

	private LocalPoint onMain(LocalPoint at)
	{
		if (at.getWorldView() == WorldView.TOPLEVEL)
		{
			return at;
		}
		final WorldView main = client.getTopLevelWorldView();
		final WorldEntity boat = main.worldEntities() == null ? null : main.worldEntities().byIndex(at.getWorldView());
		return boat == null ? null : boat.transformToMainWorld(at);
	}

	/** On the floor the player is on. More than one if a copied part of the map is there more than once. */
	private static List<LocalPoint> local(WorldView view, WorldPoint at)
	{
		final List<LocalPoint> to = new ArrayList<>(1);
		if (at != null)
		{
			for (WorldPoint there : WorldPoint.toLocalInstance(view, at))
			{
				final LocalPoint p = LocalPoint.fromWorld(view, there);
				if (p != null)
				{
					to.add(p);
				}
			}
		}
		return to;
	}

	/** On the main map and on the player's boat. */
	private List<LocalPoint> everywhere(WorldPoint at)
	{
		final WorldView main = client.getTopLevelWorldView(), mine = client.getLocalPlayer().getWorldView();
		final List<LocalPoint> to = local(main, at);
		if (mine != main)
		{
			to.addAll(local(mine, at));
		}
		return to;
	}

	private WorldPoint point(Object step)
	{
		final Object p = get(definedPoint, step);
		return p == null ? null : (WorldPoint) get(worldPoint, p);
	}

	private List<LocalPoint> placed = List.of();
	private WorldPoint placedOf;
	private Scene placedIn;
	private int placedOn;

	/** Where the arrow of a step goes; looked up again every tick. */
	private List<LocalPoint> places(Object step)
	{
		final WorldPoint at = point(step);
		if (at == null)
		{
			return List.of();
		}
		final WorldView main = client.getTopLevelWorldView();
		if (!at.equals(placedOf) || placedIn != main.getScene() || placedOn != main.getPlane())
		{
			placed = everywhere(at);
			placedOf = at;
			placedIn = main.getScene();
			placedOn = main.getPlane();
		}
		return placed;
	}

	private List<LocalPoint[]> ways = List.of();
	private List<?> wayPoints = List.of();
	private Scene wayIn;
	private int wayOn;

	/** From one point to the next, as far as both are there. */
	private List<LocalPoint[]> ways(Object step)
	{
		final List<?> points = (List<?>) get(linePoints, step);
		if (points == null || points.size() < 2)
		{
			return List.of();
		}
		final WorldView main = client.getTopLevelWorldView();
		if (!points.equals(wayPoints) || wayIn != main.getScene() || wayOn != main.getPlane())
		{
			wayPoints = new ArrayList<>(points);
			wayIn = main.getScene();
			wayOn = main.getPlane();
			ways = new ArrayList<>();
			LocalPoint before = null;
			for (Object p : points)
			{
				// One at 0, 0 is a gap
				final WorldPoint point = (WorldPoint) p;
				final List<LocalPoint> all = point == null || point.getX() == 0 && point.getY() == 0 ? List.of() : local(main, point);
				final LocalPoint at = all.isEmpty() ? null : all.get(0);
				if (before != null && at != null && !at.equals(before))
				{
					ways.add(new LocalPoint[]{before, at});
				}
				before = at;
			}
		}
		return ways;
	}

	// ---- in the scene

	@Override
	void still(Layer to, float scale)
	{
		if (client.getLocalPlayer() == null || client.getLocalPlayer().getWorldView() == null)
		{
			return;
		}
		for (Object step : worlds)
		{
			final List<?> marked = (List<?>) get(markedTiles, step);
			if (marked != null)
			{
				for (Object tile : marked)
				{
					if (tile != null)
					{
						tiles(to, everywhere((WorldPoint) call(getTilePoint, tile)), sprites.getSprite((int) call(getTileIcon, tile), 0), scale);
					}
				}
			}
			final List<?> highlighted = (List<?>) get(zones, step);
			if (highlighted != null)
			{
				for (Object zone : highlighted)
				{
					if (zone != null)
					{
						zone(to, zone, scale);
					}
				}
			}
			final Kind k = kind(step);
			if (k.tileIcon && get(icon, step) != null && (int) get(iconItem, step) != -1)
			{
				tiles(to, everywhere(point(step)), (BufferedImage) get(icon, step), scale);
			}
			if (k.tile || k.spade)
			{
				tiles(to, first(point(step)), k.spade ? (BufferedImage) call(getSpade, step) : null, scale);
			}
		}
		if (line != null && to.view().isTopLevel())
		{
			lines(to, ways(line), scale);
		}
	}

	/** The one on the player's boat goes first. */
	private List<LocalPoint> first(WorldPoint at)
	{
		final List<LocalPoint> mine = local(client.getLocalPlayer().getWorldView(), at), all = mine.isEmpty() ? local(client.getTopLevelWorldView(), at) : mine;
		return all.isEmpty() ? all : all.subList(0, 1);
	}

	private void tiles(Layer to, List<LocalPoint> places, BufferedImage picture, float scale)
	{
		for (LocalPoint at : places)
		{
			if (at.getWorldView() == to.view().getId())
			{
				to.area(to.view().getPlane(), at.getX(), at.getY(), 1, color, FILL, WIDTH * scale, Layer.Style.WHOLE);
				to.picture(to.view().getPlane(), at.getX(), at.getY(), 0, picture);
			}
		}
	}

	/** Around the tiles at its edge that are there. */
	private void zone(Layer to, Object zone, float scale)
	{
		final WorldPoint least = (WorldPoint) call(getLeast, zone);
		final WorldView main = client.getTopLevelWorldView(), mine = client.getLocalPlayer().getWorldView();
		final int[] regions = mine == main ? null : mine.getMapRegions();
		if ((regions != null && Arrays.stream(regions).anyMatch(r -> r == least.getRegionID()) ? mine : main) != to.view())
		{
			return;
		}
		final int minX = (int) call(getMinX, zone), maxX = (int) call(getMaxX, zone), minY = (int) call(getMinY, zone), maxY = (int) call(getMaxY, zone), plane = least.getPlane();
		final int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		final Consumer<WorldPoint> grow = p ->
		{
			final List<LocalPoint> there = local(to.view(), p);
			if (!there.isEmpty())
			{
				final int x = there.get(0).getSceneX(), y = there.get(0).getSceneY();
				box[0] = Math.min(box[0], x);
				box[1] = Math.min(box[1], y);
				box[2] = Math.max(box[2], x + 1);
				box[3] = Math.max(box[3], y + 1);
			}
		};
		for (int x = minX; x <= maxX; x++)
		{
			grow.accept(new WorldPoint(x, minY, plane));
			grow.accept(new WorldPoint(x, maxY, plane));
		}
		for (int y = minY; y <= maxY; y++)
		{
			grow.accept(new WorldPoint(minX, y, plane));
			grow.accept(new WorldPoint(maxX, y, plane));
		}
		if (box[2] > box[0])
		{
			to.area(to.view().getPlane(), (box[0] + box[2]) * 64, (box[1] + box[3]) * 64, box[2] - box[0], box[3] - box[1], color, FILL, WIDTH * scale, Layer.Style.WHOLE);
		}
	}

	/** Along the ground, where the plugin's go straight from point to point. */
	private void lines(Layer to, List<LocalPoint[]> ways, float scale)
	{
		LocalPoint end = null;
		for (LocalPoint[] w : ways)
		{
			if (!w[0].equals(end))
			{
				if (end != null)
				{
					to.endWay(color, WIDTH * scale);
				}
				to.startWay(to.view().getPlane());
				to.way(w[0].getX(), w[0].getY());
			}
			end = w[1];
			to.wayTo(end.getX(), end.getY());
		}
		if (end != null)
		{
			to.endWay(color, WIDTH * scale);
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		final int plane = to.view().getPlane();
		for (int i = 0; i < items.size(); i++)
		{
			final Tile t = items.get(i);
			final LocalPoint at = t.getLocalLocation();
			final int sprite = (int) get(neededIcon, itemOf.get(i));
			if (at.getWorldView() == to.view().getId() && (sprite != -1 || itemStyle == Style.TILE))
			{
				final int up = t.getItemLayer().getHeight();
				to.raised(plane, at.getSceneX(), at.getSceneY(), up, color, FILL, WIDTH * scale);
				if (sprite != -1)
				{
					to.picture(plane, at.getX(), at.getY(), up, sprites.getSprite(sprite, 0));
				}
			}
		}
		for (Object step : worlds)
		{
			final List<?> all = (List<?>) get(npcs, step);
			for (int i = 0; i < all.size(); i++)
			{
				final NPC n = (NPC) all.get(i);
				if (n.getWorldView() != to.view() || npcStyle != Style.TILE && !symbols || !(boolean) call(isFocused, step, n))
				{
					continue;
				}
				if (npcStyle == Style.TILE)
				{
					final NPCComposition c = n.getTransformedComposition();
					tile(to, n, c == null ? 1 : c.getSize(), false, true, color, FILL, WIDTH * scale, Layer.Style.WHOLE);
				}
				if (symbols)
				{
					final LocalPoint at = n.getLocalLocation();
					to.picture(plane, at.getX(), at.getY(), npcStyle == Style.TILE ? UP : n.getLogicalHeight() / 2, icon(step, n));
				}
			}
		}
		if (arrow == null || !arrowThere(arrow))
		{
			return;
		}
		final Kind k = kind(arrow);
		if (k.arrowOnItems)
		{
			for (Object t : ((Multimap<?, ?>) get(tileHighlights, arrow)).keySet())
			{
				pointer(to, ((Tile) t).getLocalLocation());
			}
		}
		else if (!k.arrowOnObject && npcWithArrow(arrow) == null && !(boolean) get(hideArrow, arrow))
		{
			for (LocalPoint at : places(arrow))
			{
				pointer(to, at);
			}
		}
	}

	private void pointer(Layer to, LocalPoint at)
	{
		if (at != null && at.getWorldView() == to.view().getId())
		{
			to.pointer(to.view().getPlane(), at.getX(), at.getY(), UP, color);
		}
	}

	/** The one for this NPC, or the step's. */
	private BufferedImage icon(Object step, NPC n)
	{
		final List<?> custom = (List<?>) get(customIcons, step);
		for (int i = 0; i < custom.size(); i++)
		{
			if ((int) call(getIconTarget, custom.get(i)) == n.getId())
			{
				return (BufferedImage) call(getIcon, custom.get(i));
			}
		}
		return (BufferedImage) get(icon, step);
	}

	private boolean arrowThere(Object step)
	{
		return arrows && (int) get(currentRender, step) < BLINK;
	}

	/** The arrow is above the first NPC, unless the game has its own there. */
	private NPC npcWithArrow(Object step)
	{
		final List<?> all = (List<?>) get(npcs, step);
		return all.isEmpty() || client.getHintArrowNpc() != null && all.contains(client.getHintArrowNpc()) ? null : (NPC) all.get(0);
	}

	@Override
	void outlines(Outlines to, float scale)
	{
		if (npcStyle == Style.OUTLINE || npcStyle == Style.CONVEX_HULL)
		{
			for (Object step : worlds)
			{
				final List<?> all = (List<?>) get(npcs, step);
				for (int i = 0; i < all.size(); i++)
				{
					final NPC n = (NPC) all.get(i);
					if (n.getWorldView() != to.view() || !(boolean) call(isFocused, step, n))
					{
						continue;
					}
					if (npcStyle == Style.OUTLINE)
					{
						to.character(n).outline(color, width * scale, feather);
					}
					else
					{
						to.character(n).hull(dark, hoverFill, HOVER_WIDTH * scale, color);
					}
				}
			}
		}
		if (itemStyle == Style.OUTLINE)
		{
			for (int i = 0; i < items.size(); i++)
			{
				final ItemLayer layer = items.get(i).getItemLayer();
				if (layer.getWorldView() == to.view() && (int) get(neededIcon, itemOf.get(i)) == -1)
				{
					look.reset();
					to.object(layer, look.outline(color, width * scale, feather));
				}
			}
		}
		for (int i = 0; i < objects.size(); i++)
		{
			final TileObject o = objects.get(i);
			final Object step = objectOf.get(i);
			if (o.getWorldView() != to.view())
			{
				continue;
			}
			// One without a visible part has no outline
			final Style style = !(boolean) call(isVisible, get(visibility, step), o) || objectStyle == Style.OUTLINE && (boolean) get(forceClickbox, step) ? Style.CLICK_BOX : objectStyle;
			look.reset();
			if (style == Style.CLICK_BOX)
			{
				to.object(o, look.clickbox(dark, hoverFill, HOVER_WIDTH * scale, color, hoverFill));
			}
			else if (style == Style.OUTLINE)
			{
				to.object(o, look.outline(color, width * scale, feather));
			}
		}
		if (symbols)
		{
			for (Object step : worlds)
			{
				final TileObject o = kind(step).objects && !((List<?>) get(objectList, step)).isEmpty() ? (TileObject) get(closestObject, step) : null;
				if (o != null && o.getWorldView() == to.view() && (int) get(iconItem, step) != -1 && get(icon, step) != null)
				{
					look.reset();
					to.object(o, look.picture((BufferedImage) get(icon, step), -15, -10));
				}
			}
		}
		if (arrow != null && arrowThere(arrow) && !(boolean) get(hideArrow, arrow))
		{
			final Kind k = kind(arrow);
			if (k.arrowOnObject)
			{
				final TileObject o = (TileObject) get(closestObject, arrow);
				if (o != null && o.getWorldView() == to.view())
				{
					look.reset();
					to.object(o, look.arrow(color, ABOVE_OBJECT));
				}
			}
			else if (!k.arrowOnItems)
			{
				final NPC n = npcWithArrow(arrow);
				if (n != null && n.getWorldView() == to.view())
				{
					to.character(n).arrow(color, ABOVE_NPC);
				}
			}
		}
	}

	// ---- on the minimap

	@Override
	void onMap(MapPainter to)
	{
		if (map == null || client.getLocalPlayer() == null)
		{
			return;
		}
		if (lines && !(boolean) get(hideMapLines, map))
		{
			for (LocalPoint[] w : ways(map))
			{
				to.way(w[0], w[1], color);
			}
		}
		if (!arrows || get(mapPoint, map) == null || flash && (int) get(currentRender, map) >= BLINK)
		{
			return;
		}
		if (kind(map).mapArrowOnObject)
		{
			final TileObject o = (TileObject) get(closestObject, map);
			if (o != null)
			{
				final LocalPoint on = o.getLocalLocation();
				if (on != null)
				{
					arrow(to, on);
				}
				return;
			}
			final List<LocalPoint> all = places(map);
			if (all.isEmpty())
			{
				far(to, point(map));
			}
			else
			{
				arrow(to, all.get(0));
			}
			return;
		}
		final List<LocalPoint> all = places(map);
		for (LocalPoint at : all)
		{
			arrow(to, at);
		}
		if (all.isEmpty())
		{
			far(to, point(map));
		}
		final NPC n = npcWithArrow(map);
		if (n != null && to.reaches(n.getLocalLocation()))
		{
			to.arrow(n.getLocalLocation(), color);
		}
	}

	private void arrow(MapPainter to, LocalPoint at)
	{
		if (to.reaches(at))
		{
			to.arrow(at, color);
		}
		else
		{
			to.towards(at, color);
		}
	}

	/** To somewhere that is not loaded, or on another floor. */
	private void far(MapPainter to, WorldPoint goal)
	{
		final WorldView main = client.getTopLevelWorldView();
		final LocalPoint me = client.getLocalPlayer().getLocalLocation(), here = me == null ? null : onMain(me);
		final WorldPoint mine = here == null ? null : WorldPoint.fromLocalInstance(client, here, main.getPlane());
		if (goal == null || mine == null || surface(goal) != surface(mine))
		{
			return;
		}
		final LocalPoint at = new LocalPoint(here.getX() + (goal.getX() - mine.getX()) * Perspective.LOCAL_TILE_SIZE, here.getY() + (goal.getY() - mine.getY()) * Perspective.LOCAL_TILE_SIZE,
			WorldView.TOPLEVEL);
		if (goal.getPlane() != mine.getPlane() || !to.reaches(at))
		{
			to.towards(at, color);
		}
	}

	/** Dungeons are elsewhere on the map: there is no direction from the surface to them. */
	private boolean surface(WorldPoint at)
	{
		final WorldMapData data = client.getWorldMap() == null ? null : client.getWorldMap().getWorldMapData();
		return data == null || data.surfaceContainsPosition(at.getX(), at.getY());
	}

	// ---- what the plugin's own code goes on drawing

	private void own(Method m, Object on, Graphics2D graphics)
	{
		try
		{
			if (m.getParameterCount() == 1)
			{
				m.invoke(on, graphics);
			}
			else
			{
				m.invoke(on, graphics, plugin);
			}
		}
		catch (InvocationTargetException e)
		{
			// As if it had been called by RuneLite
			throw e.getCause() instanceof RuntimeException ? (RuntimeException) e.getCause() : new IllegalStateException(m.toString(), e.getCause());
		}
		catch (IllegalAccessException e)
		{
			throw new IllegalStateException(m.toString(), e);
		}
	}

	private boolean there()
	{
		return plugin != null && client.getGameState() == GameState.LOGGED_IN;
	}

	private final Overlay rest = new Overlay()
	{
		{
			setPosition(OverlayPosition.DYNAMIC);
			setLayer(OverlayLayer.ABOVE_SCENE);
		}

		@Override
		public Dimension render(Graphics2D graphics)
		{
			if (there())
			{
				for (Object step : ownWorlds)
				{
					own(worldHint, step, graphics);
				}
				if (shown && !cutscene)
				{
					// What its own characters say
					own(objectsHint, call(getObjectManager, plugin), graphics);
				}
				if (ownArrow != null)
				{
					own(arrowHint, ownArrow, graphics);
				}
				if (ownLine != null)
				{
					own(lineHint, ownLine, graphics);
				}
			}
			return null;
		}
	};

	@Override
	Overlay rest()
	{
		return rest;
	}

	private final Overlay mapRest = new Overlay()
	{
		{
			setPosition(OverlayPosition.DYNAMIC);
			setPriority(PRIORITY_HIGH);
			setLayer(OverlayLayer.ALWAYS_ON_TOP);
		}

		@Override
		public Dimension render(Graphics2D graphics)
		{
			if (!there())
			{
				return null;
			}
			if (ownMap != null)
			{
				own(mapHint, ownMap, graphics);
			}
			else if (map != null)
			{
				// The same overlay draws on the world map
				final Rectangle area = (Rectangle) call(mapArea, null, client);
				if (area != null)
				{
					own(renderMapLines, map, graphics);
					final Object point = arrows ? get(mapPoint, map) : null;
					if (point != null)
					{
						call(turnMapPoint, null, area, call(onMapArea, null, client, call(getMapPoint, point)), point);
					}
				}
			}
			return null;
		}
	};

	@Override
	Overlay mapRest()
	{
		return mapRest;
	}
}
