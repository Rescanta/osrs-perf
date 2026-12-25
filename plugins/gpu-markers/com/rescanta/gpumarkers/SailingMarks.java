package com.rescanta.gpumarkers;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.DynamicObject;
import net.runelite.api.GameObject;
import net.runelite.api.NPC;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Renderable;
import net.runelite.api.Skill;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldEntityConfig;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.util.ColorUtil;

/**
 * The hub plugin Sailing: where the boat really is, crystal extractor, sails to trim, cargo hold, places to salvage, rapids, lightning and
 * lost crates. The rest, such as its pictures and arrows, stays with it.
 */
final class SailingMarks extends Takeover
{
	private static final String FEATURES = "com.duckblade.osrs.sailing.features.",
		TRUE_TILE = "navigation.TrueTileIndicator", RAPIDS = "navigation.RapidsOverlay", LIGHTNING = "navigation.LightningCloudsOverlay",
		EXTRACTOR = "facilities.CrystalExtractorHighlight", SAILS = "facilities.LuffOverlay", CARGO = "facilities.CargoHoldTracker",
		SALVAGE = "salvaging.SalvagingHighlight", CRATES = "barracudatrials.LostCargoHighlighter";
	private static final String[] ALL = {TRUE_TILE, RAPIDS, LIGHTNING, EXTRACTOR, SAILS, CARGO, SALVAGE, CRATES};

	/** As the plugin has them: tiles across, and what OverlayUtil draws a shape with. */
	private static final int SALVAGE_SIZE = 15, CRATE_SIZE = 5, WIDTH = 2, FILL = 50 << 24;
	private static final int HARVESTABLE = 13177;

	/** One of its overlays, by the names of its fields. */
	private static final class Part
	{
		private final Overlay overlay;
		private final Map<String, Field> fields = new HashMap<>();

		private Part(Overlay overlay, String... names) throws NoSuchFieldException
		{
			this.overlay = overlay;
			for (String name : names)
			{
				fields.put(name, field(overlay.getClass(), name));
			}
		}

		private Object get(String name)
		{
			return Takeover.get(fields.get(name), overlay);
		}

		private boolean on(String name)
		{
			return (boolean) get(name);
		}

		private int color(String name)
		{
			return ((Color) get(name)).getRGB();
		}
	}

	private final Client client;
	/** Which of its parts are on: the plugin's own list. */
	private Map<?, ?> states = Map.of();
	private Part trueTile, rapids, lightning, extractor, sails, cargo, salvage, crates;
	private Object boats, config;
	private Method getBoat, getWorldEntity, getSail, getHold, getCapacity, getUsed, rapidsColor, isSailOn, sailMode;
	private Map<?, ?> wreckLevels, stumpLevels;
	private Graphics2D nowhere;

	SailingMarks(Client client)
	{
		super("com.duckblade.osrs.sailing.SailingPlugin", null, "sailing");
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
		return c.sailing();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final Object manager = get(field(from.getClass(), "componentManager"), from);
		states = (Map<?, ?>) get(field(manager.getClass(), "states"), manager);
		config = get(field(manager.getClass(), "config"), manager);
		trueTile = part(TRUE_TILE, "boatTracker", "mode", "indicatorColor");
		rapids = part(RAPIDS, "rapids");
		lightning = part(LIGHTNING, "clouds", "cloudColor");
		extractor = part(EXTRACTOR, "extractors", "highlightHarvestable", "harvestableColour", "highlightInactive", "inactiveColour", "notified");
		sails = part(SAILS);
		cargo = part(CARGO, "overlayEnabled", "colourEmpty", "colourFull");
		salvage = part(SALVAGE, "wrecks", "stumps", "activeWrecks", "activeColour", "inactiveWrecks", "inactiveColour", "highLevelWrecks", "highLevelColour");
		crates = part(CRATES, "lostCargo", "crateColour");

		boats = trueTile.get("boatTracker");
		getBoat = method(boats.getClass(), "getBoat");
		final Class<?> boat = getBoat.getReturnType();
		getWorldEntity = method(boat, "getWorldEntity");
		getSail = method(boat, "getSailPattern");
		getHold = method(boat, "getCargoHold");
		getUsed = method(cargo.overlay.getClass(), "usedCapacity");
		getCapacity = method(cargo.overlay.getClass(), "maxCapacity");
		rapidsColor = method(rapids.overlay.getClass(), "getHighlightColour", int.class);
		final Class<?> settings = field(manager.getClass(), "config").getType();
		isSailOn = settings.getMethod("highlightTrimmableSails");
		sailMode = settings.getMethod("sailHighlightMode");
		wreckLevels = (Map<?, ?>) get(field(salvage.overlay.getClass(), "SALVAGE_LEVEL_REQ"), null);
		stumpLevels = (Map<?, ?>) get(field(salvage.overlay.getClass(), "STUMP_LEVEL_REQ"), null);
		nowhere = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
	}

	private Part part(String name, String... fields) throws ReflectiveOperationException
	{
		for (Object o : states.keySet())
		{
			if (o.getClass().getName().equals(FEATURES + name))
			{
				return new Part((Overlay) o, fields);
			}
		}
		throw new NoSuchFieldException(name);
	}

	@Override
	void stop()
	{
		states = Map.of();
		boats = config = null;
		trueTile = rapids = lightning = extractor = sails = cargo = salvage = crates = null;
		if (nowhere != null)
		{
			nowhere.dispose();
			nowhere = null;
		}
	}

	/** Its parts are switched one by one. */
	@Override
	boolean overlayThere(Overlay overlay)
	{
		return Boolean.TRUE.equals(states.get(overlay));
	}

	private boolean on(Part p)
	{
		return Boolean.TRUE.equals(states.get(p.overlay));
	}

	/** The boat the player is on, or null. */
	private WorldView aboard()
	{
		final Player player = client.getLocalPlayer();
		final WorldView view = player == null ? null : player.getWorldView();
		return view == null || view.isTopLevel() ? null : view;
	}

	@Override
	void outlines(Outlines to, float scale)
	{
		final WorldView aboard = aboard();
		if (aboard == null)
		{
			return;
		}
		if (to.view().isTopLevel())
		{
			trueTile(to, scale);
		}
		else if (to.view() == aboard)
		{
			extractor(to, aboard, scale);
			sail(to, scale);
		}
	}

	private final float[][] corners = new float[4][3];

	/** Where the server has the boat, around its hull. At sea level, as the plugin draws it. */
	private void trueTile(Outlines to, float scale)
	{
		final String mode = ((Enum<?>) trueTile.get("mode")).name();
		if (!on(trueTile) || mode.equals("OFF")
			|| mode.equals("NAVIGATING") && client.getTopLevelWorldView().getYellowClickAction() != Constants.CLICK_ACTION_SET_HEADING)
		{
			return;
		}
		final Object boat = call(getBoat, boats);
		final WorldEntity entity = boat == null ? null : (WorldEntity) call(getWorldEntity, boat);
		final LocalPoint at = entity == null ? null : entity.getTargetLocation();
		if (at == null)
		{
			return;
		}
		final WorldEntityConfig c = entity.getConfig();
		final int angle = entity.getTargetOrientation(), halfX = c.getBoundsWidth() / 2, halfY = c.getBoundsHeight() / 2;
		final float sin = Perspective.SINEF[angle], cos = Perspective.COSINEF[angle];
		for (int i = 0; i < 4; i++)
		{
			final float x = c.getBoundsX() + (i < 2 ? halfX : -halfX), y = c.getBoundsY() + (i == 0 || i == 3 ? -halfY : halfY);
			corners[i][0] = at.getX() + x * cos + y * sin;
			corners[i][1] = 0;
			corners[i][2] = at.getY() + y * cos - x * sin;
		}
		to.above(corners, trueTile.color("indicatorColor"), scale);
	}

	private void extractor(Outlines to, WorldView aboard, float scale)
	{
		final GameObject o = on(extractor) ? (GameObject) ((Map<?, ?>) extractor.get("extractors")).get(aboard.getId()) : null;
		if (o == null)
		{
			return;
		}
		if (o.getId() == ObjectID.SAILING_CRYSTAL_EXTRACTOR_ACTIVATED)
		{
			if (!extractor.on("highlightHarvestable"))
			{
				return;
			}
			final Renderable r = o.getRenderable();
			final DynamicObject moving = r instanceof DynamicObject ? (DynamicObject) r : null;
			final boolean ready = moving != null && moving.getAnimation() != null && moving.getAnimation().getId() == HARVESTABLE;
			if (moving != null && ready != extractor.on("notified"))
			{
				// The plugin sends its notification while it draws
				extractor.overlay.render(nowhere);
			}
			if (ready)
			{
				to.object(o, new Outlines.Look().hull(extractor.color("harvestableColour"), FILL, WIDTH * scale));
			}
		}
		else if (extractor.on("highlightInactive"))
		{
			to.object(o, new Outlines.Look().hull(extractor.color("inactiveColour"), FILL, WIDTH * scale));
		}
	}

	private void sail(Outlines to, float scale)
	{
		final Object boat = on(sails) && (boolean) call(isSailOn, config) ? call(getBoat, boats) : null;
		final GameObject o = boat == null ? null : (GameObject) call(getSail, boat);
		if (o == null || !o.isOpShown(0))
		{
			return;
		}
		final int green = Color.GREEN.getRGB();
		final Outlines.Look look = new Outlines.Look();
		to.object(o, ((Enum<?>) call(sailMode, config)).name().equals("AREA") ? look.hull(green, FILL, WIDTH * scale) : look.outline(green, WIDTH * scale, 250));
	}

	@Override
	void moving(Layer to, float scale)
	{
		final WorldView aboard = aboard();
		if (to.view().isTopLevel())
		{
			if (on(crates))
			{
				for (Object o : (Collection<?>) crates.get("lostCargo"))
				{
					if (shown((GameObject) o) != null)
					{
						area(to, (GameObject) o, CRATE_SIZE, crates.color("crateColour"), scale);
					}
				}
			}
			if (aboard != null)
			{
				salvage(to, scale);
				rapids(to, scale);
				lightning(to, scale);
			}
		}
		else if (to.view() == aboard)
		{
			cargo(to);
		}
	}

	private static void area(Layer to, GameObject o, int size, int color, float scale)
	{
		final LocalPoint at = o.getLocalLocation();
		to.area(to.view().getPlane(), at.getX(), at.getY(), size, color, FILL, WIDTH * scale, Layer.Style.WHOLE);
	}

	private ObjectComposition shown(GameObject o)
	{
		final ObjectComposition c = client.getObjectDefinition(o.getId());
		return c == null || c.getImpostorIds() == null ? c : c.getImpostor();
	}

	private void salvage(Layer to, float scale)
	{
		if (!on(salvage))
		{
			return;
		}
		final int level = client.getBoostedSkillLevel(Skill.SAILING);
		wrecks(to, "wrecks", wreckLevels, "activeWrecks", "activeColour", level, scale);
		wrecks(to, "stumps", stumpLevels, "inactiveWrecks", "inactiveColour", level, scale);
	}

	private void wrecks(Layer to, String which, Map<?, ?> levels, String on, String color, int level, float scale)
	{
		final boolean wanted = salvage.on(on), high = salvage.on("highLevelWrecks");
		for (Object w : (Collection<?>) salvage.get(which))
		{
			final Object needs = levels.get(((GameObject) w).getId());
			final boolean able = needs != null && level >= (int) needs;
			if (able ? wanted : high)
			{
				area(to, (GameObject) w, SALVAGE_SIZE, salvage.color(able ? color : "highLevelColour"), scale);
			}
		}
	}

	private void rapids(Layer to, float scale)
	{
		if (!on(rapids))
		{
			return;
		}
		for (Object r : (Collection<?>) rapids.get("rapids"))
		{
			final GameObject o = (GameObject) r;
			final ObjectComposition c = shown(o);
			if (c != null)
			{
				final Color color = (Color) call(rapidsColor, rapids.overlay, c.getId());
				if (color != null)
				{
					final LocalPoint at = o.getLocalLocation();
					to.area(to.view().getPlane(), at.getX(), at.getY(), o.sizeX(), o.sizeY(), color.getRGB(),
						FILL, WIDTH * scale, Layer.Style.WHOLE);
				}
			}
		}
	}

	private void lightning(Layer to, float scale)
	{
		if (!on(lightning))
		{
			return;
		}
		for (Object n : (Collection<?>) lightning.get("clouds"))
		{
			final NPC cloud = (NPC) n;
			final int animation = cloud.getAnimation();
			final boolean strikes = animation == AnimationID.SAILING_LIGHTNING_CLOUD_ATTACK;
			if ((strikes || animation == AnimationID.TEMPOROSS_LIGHTNING_CLOUD_CHARGING_IDLE) && cloud.getComposition() != null)
			{
				final Color color = (Color) lightning.get("cloudColor");
				tile(to, cloud, cloud.getComposition().getSize(), false, true, (strikes ? color.darker() : color).getRGB(), FILL, WIDTH * scale, Layer.Style.WHOLE);
			}
		}
	}

	private int usedBefore = Integer.MIN_VALUE, mostBefore;
	private String load;

	private void cargo(Layer to)
	{
		final Object boat = on(cargo) && cargo.on("overlayEnabled") ? call(getBoat, boats) : null;
		final GameObject hold = boat == null ? null : (GameObject) call(getHold, boat);
		if (hold == null)
		{
			return;
		}
		final int used = (int) call(getUsed, cargo.overlay), most = (int) call(getCapacity, cargo.overlay);
		if (used != usedBefore || most != mostBefore)
		{
			usedBefore = used;
			mostBefore = most;
			load = (used == -1 ? "???" : used) + "/" + (most == -1 ? "???" : most);
		}
		final LocalPoint at = hold.getLocalLocation();
		final double ratio = used >= 0 && most > 0 ? Math.max(0.0, Math.min(1.0, (double) used / most)) : 0.0;
		to.label(to.view().getPlane(), at.getX(), at.getY(), load,
			ColorUtil.colorLerp((Color) cargo.get("colourEmpty"), (Color) cargo.get("colourFull"), ratio).getRGB());
	}
}
