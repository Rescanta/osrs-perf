package com.rescanta.gpumarkers;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Point;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetPositionMode;
import net.runelite.api.widgets.WidgetType;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/**
 * A movable minimap owned by GPU Markers, independent of the orbs container and of Compact Orbs' minimap overlay.
 * Its native contentType 1338 widget lives in VIEWPORT_TRACKER_FRONT so clicks, blackouts and layer order match the
 * vanilla minimap while drawAfterLayer gives GpuMap a clean hook with no pixel-probing workaround.
 */
final class DetachedMap
{
	private static final int CONTENT_MINIMAP = 1338;
	private static final int CONTENT_COMPASS = 1339;
	private static final int SPRITE_MINIMAP_MASK = 1178;
	private static final int SPRITE_MINIMAP_FRAME = 1177;
	private static final int SPRITE_COMPASS_MASK = 1179;
	private static final int SPRITE_LOGOUT_ICON = 542;

	private static final int SCRIPT_TOPLEVEL_SIDEBUTTON_OP = 914;
	private static final int SCRIPT_TOPLEVEL_COMPASS_OP = 1050;
	private static final int SCRIPT_TOPLEVEL_COMPASS_SETOPS = 7044;
	private static final int SCRIPT_ARG_COMPONENT = -2147483645;
	private static final int SCRIPT_ARG_OPINDEX = -2147483644;
	private static final int SCRIPT_ARG_COMSUBID = -2147483643;
	private static final int VAR_COMPASS_TRIGGER = 3717;
	private static final int LOGOUT_SCRIPT_PARAM_MODERN = 1131;
	private static final int LOGOUT_SCRIPT_PARAM_CLASSIC = 1130;
	private static final int LOGOUT_TAB_INDEX = 10;

	private static final int MAP_SIZE = 152;
	private static final int COMPASS_SIZE = 35;
	private static final int LOGOUT_W = 26, LOGOUT_H = 23;
	private static final int BOX_W = 182, BOX_H = 166;
	private static final int MAP_OFF_X = 24, MAP_OFF_Y = 8;
	private static final int COMPASS_OFF_X = 5, COMPASS_OFF_Y = 5;
	private static final int LOGOUT_OFF_X = BOX_W - 2 - LOGOUT_W, LOGOUT_OFF_Y = 2;

	/** Horizontal no-click strips covering the vanilla 182x166 minimap frame (right-aligned inside 182). */
	private static final int[] VANILLA_NOCLICK_Y = {4, 44, 100, 125, 140, 155};
	private static final int[] VANILLA_NOCLICK_W = {178, 166, 161, 151, 141, 121};
	private static final int[] VANILLA_NOCLICK_H = {40, 56, 25, 15, 15, 11};

	/** Centered circular no-click strips relative to the 152x152 minimap circle. */
	private static final int[] CIRCLE_NOCLICK_Y = {6, 24, 52, 100, 124, 138};
	private static final int[] CIRCLE_NOCLICK_W = {96, 132, 150, 150, 132, 96};
	private static final int[] CIRCLE_NOCLICK_H = {18, 28, 48, 24, 14, 10};

	private static final Color MINIMAL_OUTER = new Color(18, 16, 14, 235);
	private static final Color MINIMAL_INNER = new Color(136, 121, 96, 225);
	private static final Stroke STROKE_OUTER = new BasicStroke(2.6f);
	private static final Stroke STROKE_INNER = new BasicStroke(1.2f);

	private final Client client;
	private final SpriteManager sprites;
	private final GpuMarkersConfig config;
	private final Consumer<Graphics2D> afterMap;
	private final Predicate<Widget> isSpared;

	private volatile boolean enabled;
	private boolean active;

	private Widget parent;
	private final Widget[] noClick = new Widget[6];
	private Widget compass, compassMenu, logoutStone, logoutIcon, minimap;
	private Widget hidVanilla, hidLogoutStone, hidLogoutIcon;

	private int boxX, boxY, boxW, boxH;
	private int mapX, mapY, compassX, compassY, logoutX, logoutY;
	private int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE, lastBoxW, lastBoxH;
	private int lastParentX = Integer.MIN_VALUE, lastParentY = Integer.MIN_VALUE;
	private GpuMarkersConfig.MinimapFrame lastFrame;
	private boolean lastCompass, lastLogout, lastVisible;
	private int lastLogoutSprite = -2, lastLogoutStoneSprite = -2, lastLogoutOpacity = -1;

	private BufferedImage vanillaTrimmed;
	private BufferedImage vanillaSource;

	/** Movable invisible anchor overlay that owns the detached minimap's screen position and Alt+drag box. */
	final Overlay anchor = new Overlay()
	{
		{
			setPosition(OverlayPosition.CANVAS_TOP_RIGHT);
			setLayer(OverlayLayer.UNDER_WIDGETS);
			setPriority(1.1f);
			setMovable(true);
			setSnappable(true);
		}

		@Override
		public String getName()
		{
			return "GPU_MARKERS_DETACHED_MINIMAP";
		}

		@Override
		public Dimension render(Graphics2D graphics)
		{
			return updateLayout(getBounds());
		}
	};

	/** Runs right after VIEWPORT_TRACKER_FRONT draws our 1338 minimap: hands off to GpuMap, then draws the frame. */
	final Overlay afterLayer = new Overlay()
	{
		{
			setPosition(OverlayPosition.DYNAMIC);
			setLayer(OverlayLayer.MANUAL);
			drawAfterLayer(InterfaceID.ToplevelOsrsStretch.VIEWPORT_TRACKER_FRONT);
			drawAfterLayer(InterfaceID.ToplevelPreEoc.VIEWPORT_TRACKER_FRONT);
		}

		@Override
		public Dimension render(Graphics2D graphics)
		{
			if (!active || minimap == null)
			{
				return null;
			}
			afterMap.accept(graphics);
			drawFrame(graphics);
			return null;
		}
	};

	DetachedMap(Client client, SpriteManager sprites, GpuMarkersConfig config, Consumer<Graphics2D> afterMap, Predicate<Widget> isSpared)
	{
		this.client = client;
		this.sprites = sprites;
		this.config = config;
		this.afterMap = afterMap;
		this.isSpared = isSpared;
	}

	void setEnabled(boolean on)
	{
		enabled = on;
	}

	boolean isActive()
	{
		return active && enabled && minimap != null;
	}

	Widget minimapWidget()
	{
		return isActive() ? minimap : null;
	}

	/** Cleans up all dynamic widgets and restores the vanilla minimap if we hid it. */
	void destroy()
	{
		active = false;
		lastVisible = false;
		lastX = Integer.MIN_VALUE;
		lastY = Integer.MIN_VALUE;
		lastParentX = Integer.MIN_VALUE;
		lastParentY = Integer.MIN_VALUE;
		lastLogoutSprite = -2;
		lastLogoutStoneSprite = -2;
		lastLogoutOpacity = -1;
		restoreVanilla();
		detachWidgets();
	}

	/** Drops session state on logout without touching varbits or old widgets. */
	void loggedOut()
	{
		active = false;
		lastVisible = false;
		lastX = Integer.MIN_VALUE;
		lastY = Integer.MIN_VALUE;
		lastParentX = Integer.MIN_VALUE;
		lastParentY = Integer.MIN_VALUE;
		lastLogoutSprite = -2;
		lastLogoutStoneSprite = -2;
		lastLogoutOpacity = -1;
		hidVanilla = hidLogoutStone = hidLogoutIcon = null;
		parent = compass = compassMenu = logoutStone = logoutIcon = minimap = null;
		for (int i = 0; i < noClick.length; i++)
		{
			noClick[i] = null;
		}
	}

	private boolean shouldShow()
	{
		if (!enabled || !client.isResized() || client.getGameState() != GameState.LOGGED_IN)
		{
			return false;
		}
		if (client.getVarbitValue(VarbitID.CUTSCENE_STATUS) == 1 || client.getVarbitValue(VarbitID.MINIMAP_TOGGLE) != 0)
		{
			return false;
		}
		final Widget worldMap = client.getWidget(InterfaceID.Worldmap.UNIVERSE);
		if (worldMap != null && !worldMap.isHidden())
		{
			return false;
		}
		return activeParent() != null;
	}

	private Widget activeParent()
	{
		if (!client.isResized())
		{
			return null;
		}
		final boolean modern = client.getVarbitValue(VarbitID.RESIZABLE_STONE_ARRANGEMENT) == 1;
		return client.getWidget(modern ? InterfaceID.ToplevelPreEoc.VIEWPORT_TRACKER_FRONT
			: InterfaceID.ToplevelOsrsStretch.VIEWPORT_TRACKER_FRONT);
	}

	private Dimension updateLayout(Rectangle bounds)
	{
		if (!shouldShow())
		{
			hideWidgets();
			restoreVanilla();
			active = false;
			return null;
		}

		final Widget targetParent = activeParent();
		if (targetParent == null)
		{
			active = false;
			return null;
		}

		if (!ensureWidgets(targetParent))
		{
			active = false;
			return null;
		}

		final GpuMarkersConfig.MinimapFrame frame = config.detachedMinimapFrame();
		final boolean showCompass = config.detachedMinimapCompass();
		final boolean showLogout = config.detachedMinimapLogout();

		maybeHideVanilla(showLogout);

		final int w = BOX_W, h = BOX_H;
		final int x, y;
		if (bounds == null || (bounds.width == 0 && bounds.height == 0))
		{
			final java.awt.Point pref = anchor.getPreferredLocation();
			if (pref != null)
			{
				x = pref.x;
				y = pref.y;
			}
			else
			{
				x = Math.max(0, client.getCanvasWidth() - w);
				y = 0;
			}
		}
		else
		{
			x = bounds.x;
			y = bounds.y;
		}

		final Point pLoc = parent.getCanvasLocation();
		final int ox = pLoc != null ? pLoc.getX() : 0;
		final int oy = pLoc != null ? pLoc.getY() : 0;

		boxX = x;
		boxY = y;
		boxW = w;
		boxH = h;
		mapX = x + MAP_OFF_X;
		mapY = y + MAP_OFF_Y;
		compassX = x + COMPASS_OFF_X;
		compassY = y + COMPASS_OFF_Y;
		logoutX = x + LOGOUT_OFF_X;
		logoutY = y + LOGOUT_OFF_Y;

		final boolean layoutChanged = !lastVisible || x != lastX || y != lastY || w != lastBoxW || h != lastBoxH
			|| ox != lastParentX || oy != lastParentY
			|| frame != lastFrame || showCompass != lastCompass || showLogout != lastLogout;

		if (layoutChanged)
		{
			applyPositions(frame, showCompass, showLogout, ox, oy);
			// Only unhide minimap on transition to visible so GpuMap's per-frame spared hide is preserved
			if (!lastVisible)
			{
				minimap.setHidden(false);
			}
			lastX = x;
			lastY = y;
			lastBoxW = w;
			lastBoxH = h;
			lastParentX = ox;
			lastParentY = oy;
			lastFrame = frame;
			lastCompass = showCompass;
			lastLogout = showLogout;
			lastVisible = true;
		}

		if (showLogout)
		{
			syncLogoutVisuals(frame);
		}

		active = true;
		return new Dimension(w, h);
	}

	private boolean ensureWidgets(Widget targetParent)
	{
		if (parent == targetParent && minimap != null && attachedTo(targetParent, minimap))
		{
			return true;
		}
		detachWidgets();
		parent = targetParent;

		for (int i = 0; i < noClick.length; i++)
		{
			final Widget w = parent.createChild(-1, WidgetType.LAYER);
			w.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
			w.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);
			w.setNoClickThrough(true);
			noClick[i] = w;
		}

		compass = parent.createChild(-1, WidgetType.GRAPHIC);
		compass.setContentType(CONTENT_COMPASS);
		compass.setSpriteId(SPRITE_COMPASS_MASK);
		compass.setOriginalWidth(COMPASS_SIZE);
		compass.setOriginalHeight(COMPASS_SIZE);
		compass.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
		compass.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);

		compassMenu = parent.createChild(-1, WidgetType.TEXT);
		compassMenu.setOriginalWidth(COMPASS_SIZE + 1);
		compassMenu.setOriginalHeight(COMPASS_SIZE + 1);
		compassMenu.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
		compassMenu.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);
		compassMenu.setHasListener(true);
		compassMenu.setNoClickThrough(true);
		compassMenu.setOnOpListener(SCRIPT_TOPLEVEL_COMPASS_OP, SCRIPT_ARG_OPINDEX);
		compassMenu.setOnVarTransmitListener(SCRIPT_TOPLEVEL_COMPASS_SETOPS, SCRIPT_ARG_COMPONENT, SCRIPT_ARG_COMSUBID);
		compassMenu.setVarTransmitTrigger(VAR_COMPASS_TRIGGER);
		compassMenu.setAction(0, "Look North");

		logoutStone = parent.createChild(-1, WidgetType.GRAPHIC);
		logoutStone.setOriginalWidth(LOGOUT_W);
		logoutStone.setOriginalHeight(LOGOUT_H);
		logoutStone.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
		logoutStone.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);
		logoutStone.setHasListener(true);
		logoutStone.setNoClickThrough(true);
		logoutStone.setAction(0, "Logout");
		final boolean modern = targetParent.getId() == InterfaceID.ToplevelPreEoc.VIEWPORT_TRACKER_FRONT;
		final Widget nativeStone = client.getWidget(modern ? InterfaceID.ToplevelPreEoc.STONE10 : InterfaceID.ToplevelOsrsStretch.STONE10);
		final Object[] nativeOp = nativeStone != null ? nativeStone.getOnOpListener() : null;
		if (nativeOp != null && nativeOp.length > 0)
		{
			logoutStone.setOnOpListener(nativeOp);
		}
		else
		{
			logoutStone.setOnOpListener(SCRIPT_TOPLEVEL_SIDEBUTTON_OP, SCRIPT_ARG_OPINDEX,
				modern ? LOGOUT_SCRIPT_PARAM_MODERN : LOGOUT_SCRIPT_PARAM_CLASSIC, LOGOUT_TAB_INDEX);
		}

		logoutIcon = parent.createChild(-1, WidgetType.GRAPHIC);
		logoutIcon.setOriginalWidth(LOGOUT_W);
		logoutIcon.setOriginalHeight(LOGOUT_H);
		logoutIcon.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
		logoutIcon.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);
		logoutIcon.setSpriteId(SPRITE_LOGOUT_ICON);
		logoutIcon.setOpacity(100);

		minimap = parent.createChild(-1, WidgetType.GRAPHIC);
		minimap.setContentType(CONTENT_MINIMAP);
		minimap.setSpriteId(SPRITE_MINIMAP_MASK);
		minimap.setOriginalWidth(MAP_SIZE);
		minimap.setOriginalHeight(MAP_SIZE);
		minimap.setXPositionMode(WidgetPositionMode.ABSOLUTE_LEFT);
		minimap.setYPositionMode(WidgetPositionMode.ABSOLUTE_TOP);

		// Populate Look North/East/South/West menu options via native CS2 script
		client.runScript(SCRIPT_TOPLEVEL_COMPASS_SETOPS, compassMenu.getId(), compassMenu.getIndex());

		lastVisible = false;
		lastLogoutSprite = -2;
		lastLogoutStoneSprite = -2;
		lastLogoutOpacity = -1;
		return true;
	}

	private void applyPositions(GpuMarkersConfig.MinimapFrame frame, boolean showCompass, boolean showLogout, int ox, int oy)
	{
		final boolean vanillaStrips = frame == GpuMarkersConfig.MinimapFrame.VANILLA && showCompass;
		for (int i = 0; i < noClick.length; i++)
		{
			final Widget w = noClick[i];
			if (vanillaStrips)
			{
				w.setOriginalX(boxX - ox + boxW - VANILLA_NOCLICK_W[i]);
				w.setOriginalY(boxY - oy + VANILLA_NOCLICK_Y[i]);
				w.setOriginalWidth(VANILLA_NOCLICK_W[i]);
				w.setOriginalHeight(VANILLA_NOCLICK_H[i]);
			}
			else
			{
				w.setOriginalX(mapX - ox + (MAP_SIZE - CIRCLE_NOCLICK_W[i]) / 2);
				w.setOriginalY(mapY - oy + CIRCLE_NOCLICK_Y[i]);
				w.setOriginalWidth(CIRCLE_NOCLICK_W[i]);
				w.setOriginalHeight(CIRCLE_NOCLICK_H[i]);
			}
			w.setHidden(false);
			w.revalidate();
		}

		compass.setOriginalX(compassX - ox);
		compass.setOriginalY(compassY - oy);
		compass.setHidden(!showCompass);
		compass.revalidate();

		compassMenu.setOriginalX(compassX - ox);
		compassMenu.setOriginalY(compassY - oy);
		compassMenu.setHidden(!showCompass);
		compassMenu.revalidate();

		logoutStone.setOriginalX(logoutX - ox);
		logoutStone.setOriginalY(logoutY - oy);
		logoutStone.setHidden(!showLogout);
		logoutStone.revalidate();

		logoutIcon.setOriginalX(logoutX - ox);
		logoutIcon.setOriginalY(logoutY - oy);
		// In Vanilla frame drawLogoutOnTop draws the icon once above sprite 1177 so it never double-blends
		logoutIcon.setHidden(!showLogout || frame == GpuMarkersConfig.MinimapFrame.VANILLA);
		logoutIcon.revalidate();

		minimap.setOriginalX(mapX - ox);
		minimap.setOriginalY(mapY - oy);
		minimap.revalidate();
	}

	private void syncLogoutVisuals(GpuMarkersConfig.MinimapFrame frame)
	{
		final Widget nativeStone = client.getWidget(InterfaceID.ToplevelPreEoc.STONE10);
		final int sprite = nativeStone != null ? nativeStone.getSpriteId() : -1;
		lastLogoutSprite = sprite;
		// In Vanilla frame drawLogoutOnTop draws the active stone once above the ring so it never double-blends
		final int widgetSprite = frame == GpuMarkersConfig.MinimapFrame.VANILLA ? -1 : sprite;
		if (widgetSprite != lastLogoutStoneSprite)
		{
			lastLogoutStoneSprite = widgetSprite;
			logoutStone.setSpriteId(widgetSprite);
		}
		final Point mouse = client.getMouseCanvasPosition();
		final boolean hovered = mouse != null && mouse.getX() >= logoutX && mouse.getX() < logoutX + LOGOUT_W
			&& mouse.getY() >= logoutY && mouse.getY() < logoutY + LOGOUT_H;
		final int opacity = hovered ? 0 : 100;
		if (opacity != lastLogoutOpacity)
		{
			lastLogoutOpacity = opacity;
			logoutIcon.setOpacity(opacity);
		}
	}

	private void hideWidgets()
	{
		if (minimap == null)
		{
			return;
		}
		if (!lastVisible)
		{
			if (!minimap.isHidden())
			{
				minimap.setHidden(true);
			}
			return;
		}
		for (Widget w : noClick)
		{
			if (w != null)
			{
				w.setHidden(true);
			}
		}
		if (compass != null)
		{
			compass.setHidden(true);
		}
		if (compassMenu != null)
		{
			compassMenu.setHidden(true);
		}
		if (logoutStone != null)
		{
			logoutStone.setHidden(true);
		}
		if (logoutIcon != null)
		{
			logoutIcon.setHidden(true);
		}
		minimap.setHidden(true);
		lastVisible = false;
	}

	private void detachWidgets()
	{
		if (parent != null)
		{
			final Widget[] dyn = parent.getDynamicChildren();
			if (dyn != null && onlyOurs(dyn))
			{
				parent.deleteAllChildren();
			}
			else
			{
				scrub(compass);
				scrub(compassMenu);
				scrub(logoutStone);
				scrub(logoutIcon);
				scrub(minimap);
				for (Widget w : noClick)
				{
					scrub(w);
				}
			}
		}
		parent = null;
		compass = compassMenu = logoutStone = logoutIcon = minimap = null;
		for (int i = 0; i < noClick.length; i++)
		{
			noClick[i] = null;
		}
	}

	private boolean onlyOurs(Widget[] dyn)
	{
		for (Widget w : dyn)
		{
			if (w != null && !isOurs(w))
			{
				return false;
			}
		}
		return true;
	}

	private boolean isOurs(Widget w)
	{
		if (w == compass || w == compassMenu || w == logoutStone || w == logoutIcon || w == minimap)
		{
			return true;
		}
		for (Widget n : noClick)
		{
			if (w == n)
			{
				return true;
			}
		}
		return false;
	}

	private static void scrub(Widget w)
	{
		if (w != null)
		{
			w.setHidden(true);
			w.setContentType(0);
			w.setHasListener(false);
			w.setNoClickThrough(false);
		}
	}

	private static boolean attachedTo(Widget p, Widget child)
	{
		final Widget[] dyn = p.getDynamicChildren();
		if (dyn == null)
		{
			return false;
		}
		for (Widget w : dyn)
		{
			if (w == child)
			{
				return true;
			}
		}
		return false;
	}

	/** Hides the vanilla minimap container only if nothing else (like Compact Orbs) already hid the vanilla draw area. */
	private void maybeHideVanilla(boolean showLogout)
	{
		final boolean modern = client.getVarbitValue(VarbitID.RESIZABLE_STONE_ARRANGEMENT) == 1;
		final Widget vanillaDraw = client.getWidget(modern ? InterfaceID.ToplevelPreEoc.MINIMAP : InterfaceID.ToplevelOsrsStretch.MINIMAP);
		final Widget vanillaContainer = client.getWidget(modern ? InterfaceID.ToplevelPreEoc.MAP_MINIMAP : InterfaceID.ToplevelOsrsStretch.MAP_MINIMAP);
		if (hidVanilla != null && hidVanilla != vanillaContainer)
		{
			restoreVanilla();
		}
		if (vanillaDraw != null && (!vanillaDraw.isHidden() || isSpared.test(vanillaDraw))
			&& vanillaContainer != null && !vanillaContainer.isHidden())
		{
			vanillaContainer.setHidden(true);
			hidVanilla = vanillaContainer;
		}
		// Ours is there instead, also when another plugin hid the map: Compact Orbs leaves the game's button where it was
		if (modern && showLogout)
		{
			final Widget stone = client.getWidget(InterfaceID.ToplevelPreEoc.STONE10);
			if (stone != null && !stone.isHidden())
			{
				stone.setHidden(true);
				hidLogoutStone = stone;
			}
			final Widget icon = client.getWidget(InterfaceID.ToplevelPreEoc.ICON10);
			if (icon != null && !icon.isHidden())
			{
				icon.setHidden(true);
				hidLogoutIcon = icon;
			}
		}
		else
		{
			restoreVanillaLogout();
		}
	}

	private void restoreVanilla()
	{
		// Asks the game only if there is something to restore: before the first login it has no varbits yet, and throws
		if (hidVanilla != null)
		{
			if (client.getVarbitValue(VarbitID.MINIMAP_TOGGLE) == 0 && client.getVarbitValue(VarbitID.CUTSCENE_STATUS) != 1)
			{
				hidVanilla.setHidden(false);
			}
			hidVanilla = null;
		}
		restoreVanillaLogout();
	}

	private void restoreVanillaLogout()
	{
		if (hidLogoutStone == null && hidLogoutIcon == null)
		{
			return;
		}
		final boolean canShow = client.getVarbitValue(VarbitID.CUTSCENE_STATUS) != 1;
		if (hidLogoutStone != null)
		{
			if (canShow)
			{
				hidLogoutStone.setHidden(false);
			}
			hidLogoutStone = null;
		}
		if (hidLogoutIcon != null)
		{
			if (canShow)
			{
				hidLogoutIcon.setHidden(false);
			}
			hidLogoutIcon = null;
		}
	}

	private void drawFrame(Graphics2D g)
	{
		final GpuMarkersConfig.MinimapFrame frame = config.detachedMinimapFrame();
		final boolean showCompass = config.detachedMinimapCompass();
		final boolean showLogout = config.detachedMinimapLogout();

		if (frame == GpuMarkersConfig.MinimapFrame.VANILLA)
		{
			final BufferedImage ring = sprites.getSprite(SPRITE_MINIMAP_FRAME, 0);
			if (ring != null)
			{
				// Sprite 1177 is 181x165 inside 182x166 with native offset (1, 1)
				if (showCompass)
				{
					g.drawImage(ring, boxX + 1, boxY + 1, null);
				}
				else
				{
					g.drawImage(trimmedVanillaRing(ring), boxX + 16, boxY, null);
				}
			}
			// Logout X sits on top of the stone ring in vanilla modern resizable
			if (showLogout)
			{
				drawLogoutOnTop(g);
			}
		}
		else if (frame == GpuMarkersConfig.MinimapFrame.MINIMAL)
		{
			final Object oldAA = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
			final Object oldStroke = g.getRenderingHint(RenderingHints.KEY_STROKE_CONTROL);
			final Stroke prevStroke = g.getStroke();
			final Color prevColor = g.getColor();
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
			try
			{
				drawMinimalRing(g, mapX - 0.5, mapY - 0.5, MAP_SIZE + 1.0);
				if (showCompass)
				{
					drawMinimalRing(g, compassX - 0.5, compassY - 0.5, COMPASS_SIZE + 1.0);
				}
			}
			finally
			{
				g.setColor(prevColor);
				g.setStroke(prevStroke);
				if (oldAA != null)
				{
					g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
				}
				if (oldStroke != null)
				{
					g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, oldStroke);
				}
			}
		}
	}

	private static void drawMinimalRing(Graphics2D g, double x, double y, double size)
	{
		final Ellipse2D.Double outer = new Ellipse2D.Double(x, y, size, size);
		g.setColor(MINIMAL_OUTER);
		g.setStroke(STROKE_OUTER);
		g.draw(outer);
		g.setColor(MINIMAL_INNER);
		g.setStroke(STROKE_INNER);
		g.draw(outer);
	}

	private void drawLogoutOnTop(Graphics2D g)
	{
		if (lastLogoutSprite > 0)
		{
			final BufferedImage stone = sprites.getSprite(lastLogoutSprite, 0);
			if (stone != null)
			{
				g.drawImage(stone, logoutX, logoutY, null);
			}
		}
		final BufferedImage icon = sprites.getSprite(SPRITE_LOGOUT_ICON, 0);
		if (icon != null)
		{
			final Composite prev = g.getComposite();
			final float alpha = Math.max(0f, Math.min(1f, (255 - Math.max(0, lastLogoutOpacity)) / 255f));
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
			// Sprite 542 is 24x23 inside 26x23 with native offset (1, 0)
			g.drawImage(icon, logoutX + 1, logoutY, null);
			g.setComposite(prev);
		}
	}

	/** Trims off the top-left compass socket of sprite 1177 when the compass is hidden, keeping the circular stone ring. */
	private BufferedImage trimmedVanillaRing(BufferedImage ring)
	{
		if (vanillaSource == ring && vanillaTrimmed != null)
		{
			return vanillaTrimmed;
		}
		// Place sprite 1177 with its native (+1, +1) offset inside 182x166, then crop the left 16 px
		final int cropX = 16;
		final int w = 166, h = 166;
		final BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		final double cx = 100.0 - cropX, cy = 84.0, minR2 = 75.5 * 75.5, maxR2 = 83.5 * 83.5;
		for (int y = 0; y < h; y++)
		{
			final int sy = y - 1;
			if (sy < 0 || sy >= ring.getHeight())
			{
				continue;
			}
			for (int x = 0; x < w; x++)
			{
				final double dx = x + 0.5 - cx, dy = y + 0.5 - cy;
				final double r2 = dx * dx + dy * dy;
				if (r2 <= maxR2)
				{
					final int sx = x + cropX - 1;
					int argb = sx >= 0 && sx < ring.getWidth() ? ring.getRGB(sx, sy) : 0;
					// Fill the 10-11 o'clock compass socket notch by mirroring the right side of the stone ring
					if ((argb >>> 24) == 0 && r2 >= minR2 && dx < 0 && dy < 0)
					{
						final int mx = (int) Math.round(2 * cx - x - 1) + cropX - 1;
						if (mx >= 0 && mx < ring.getWidth())
						{
							argb = ring.getRGB(mx, sy);
						}
					}
					out.setRGB(x, y, argb);
				}
			}
		}
		vanillaSource = ring;
		vanillaTrimmed = out;
		return out;
	}
}
