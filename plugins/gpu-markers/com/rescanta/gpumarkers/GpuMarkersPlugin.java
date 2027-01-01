package com.rescanta.gpumarkers;

import com.google.inject.Provides;
import java.awt.Graphics2D;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.events.BeforeRender;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemDespawned;
import net.runelite.api.events.ItemSpawned;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WorldViewLoaded;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.config.RuneLiteConfig;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.PluginChanged;
import net.runelite.client.events.ProfileChanged;
import net.runelite.client.game.NpcUtil;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.agility.AgilityConfig;
import net.runelite.client.plugins.fishing.FishingConfig;
import net.runelite.client.plugins.gpu.GpuPluginConfig;
import net.runelite.client.plugins.grounditems.GroundItemsConfig;
import net.runelite.client.plugins.groundmarkers.GroundMarkerConfig;
import net.runelite.client.plugins.objectindicators.ObjectIndicatorsConfig;
import net.runelite.client.plugins.tileindicators.TileIndicatorsConfig;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayManager;

/**
 * Lets the graphics card draw the marks of other plugins, inside the 3D scene: worked out once, sharp, steady
 * and behind characters. Marking and settings stay with those plugins; only their overlays are put aside, and
 * they come back when this plugin or the GPU plugin is turned off.
 */
@Slf4j
@PluginDescriptor(
	name = "GPU Markers",
	description = "Draws marked tiles and lines with the graphics card, for more FPS. Needs RuneLite's GPU plugin",
	tags = {"tiles", "ground", "lines", "npc", "performance", "fps"},
	conflicts = "Fast Ground Markers",
	enabledByDefault = false
)
public class GpuMarkersPlugin extends Plugin implements MarkScene.Source, GpuMap.Source
{
	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private ConfigManager configManager;

	@Inject
	private RuneLiteConfig runeLiteConfig;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private PluginManager pluginManager;

	@Inject
	private NpcUtil npcUtil;

	@Inject
	private GpuMarkersConfig config;

	@Inject
	private SceneHook hook;

	@Inject
	private SpriteManager spriteManager;

	@Inject
	private ScheduledExecutorService executor;

	/** A plugin whose marks we can draw, and what we hold of it while we do. */
	private static final class Held
	{
		private final Takeover marks;
		private boolean on;
		private final Set<Overlay> aside = Collections.newSetFromMap(new IdentityHashMap<>());
		private Takeover.Mute mute;
		/** Its overlay on the minimap, if we draw that too. */
		private Overlay map;
		/** Whether its minimap overlay class was found, so drawing its minimap marks will not double-draw. */
		private boolean mapOk;
		/** Not built as we know it: leave it alone until it is started again. */
		private Plugin strange;

		private Held(Takeover marks)
		{
			this.marks = marks;
		}
	}

	/** In the order they are drawn. */
	private List<Held> held = List.of();
	private MarkScene scene;
	private volatile boolean running, broken;
	/** Whether the marks were ours to draw when look() last asked. */
	private volatile boolean drawing;
	private int plane;
	private float widthScale = 1f, labelScale = 1f;
	private int renderDistance = 104;

	private final MapOverlay mapOverlay = new MapOverlay(this::drawMap);
	private final Minimap minimap = new Minimap();
	private final MapMarks stillOnMap = new MapMarks();
	private boolean mapChanged = true;
	private int mapX, mapY;
	private GpuMap gpuMap;
	private DetachedMap detachedMap;
	private boolean mapBroken;
	private boolean sharpAdded, detachedAdded;

	private void readConfig()
	{
		widthScale = config.width() / 100f;
		labelScale = config.labelSize() / 100f;
		renderDistance = config.distance();
	}

	@Provides
	GpuMarkersConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(GpuMarkersConfig.class);
	}

	@Override
	protected void startUp()
	{
		broken = false;
		synchronized (this)
		{
			held = List.of(
				new Held(new PathTiles(client)),
				new Held(new PackTiles()),
				new Held(new GroundTiles(configManager.getConfig(GroundMarkerConfig.class))),
				new Held(new LineTiles()),
				new Held(new RadiusTiles(client, configManager)),
				new Held(new IndicatorTiles(client, configManager.getConfig(TileIndicatorsConfig.class), config)),
				new Held(new NpcMarks(client, npcUtil)),
				new Held(new LarvaMarks(client)),
				new Held(new ObjectMarks(client, configManager.getConfig(ObjectIndicatorsConfig.class))),
				new Held(new AgilityMarks(client, configManager.getConfig(AgilityConfig.class))),
				new Held(new RooftopMarks(client)),
				new Held(new ItemMarks(client, configManager.getConfig(GroundItemsConfig.class))),
				new Held(new FishingMarks(client, configManager.getConfig(FishingConfig.class))),
				new Held(new SailingMarks(client)),
				new Held(new ToaMarks(client)),
				new Held(new QuestMarks(client, spriteManager)),
				new Held(new BelowCharacters())
			);
		}
		final GpuPluginConfig gpuConfig = configManager.getConfig(GpuPluginConfig.class);
		scene = new MarkScene(client, gpuConfig, () -> runeLiteConfig.dynamicOverlayFont().getFont(), this);
		gpuMap = new GpuMap(client, hook, spriteManager, gpuConfig, executor, this);
		detachedMap = new DetachedMap(client, spriteManager, config, gpuMap::paintedDetached, gpuMap::isSpared);
		gpuMap.setDetached(detachedMap);
		mapBroken = sharpAdded = detachedAdded = false;
		clientThread.invoke(() ->
		{
			readConfig();
			running = true;
			hook.add(scene);
			hook.add(gpuMap);
			hook.setFastCharacters(config.fastCharacters());
			look();
		});
	}

	@Override
	protected void shutDown()
	{
		running = false;
		final MarkScene oldScene = scene;
		final GpuMap oldMap = gpuMap;
		final DetachedMap oldDetached = detachedMap;
		// At once: a plugin starting right after this one may want the overlays
		look();
		clientThread.invoke(() ->
		{
			if (oldDetached != null)
			{
				oldDetached.destroy();
			}
			if (hook.active())
			{
				if (oldScene != null)
				{
					oldScene.free();
				}
				if (oldMap != null)
				{
					oldMap.free();
				}
			}
			else if (oldMap != null)
			{
				oldMap.stop();
			}
			if (oldMap != null)
			{
				hook.remove(oldMap);
			}
			if (oldScene != null)
			{
				hook.remove(oldScene);
			}
		});
	}

	@Subscribe
	public void onBeforeRender(BeforeRender event)
	{
		if (!running)
		{
			return;
		}
		hook.check();
		// Also when the hook let go by itself, in the middle of a frame
		if (drawing != hook.active())
		{
			look();
		}
		final WorldView wv = client.getTopLevelWorldView();
		if (wv != null && wv.getPlane() != plane)
		{
			plane = wv.getPlane();
			marksChanged();
		}
	}

	@Override
	public void prepare()
	{
		if (running)
		{
			check(false);
		}
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		if (running)
		{
			check(true);
			again();
			gpuMap.checkAgain();
		}
	}

	/** Some plugins add their overlay only where they are needed, and nobody tells. */
	private synchronized void again()
	{
		for (Held h : held)
		{
			if (h.on)
			{
				try
				{
					take(h);
				}
				catch (ReflectiveOperationException | RuntimeException | LinkageError e)
				{
					strange(h, active(h.marks.plugin), e);
				}
			}
		}
	}

	private void strange(Held h, Plugin from, Throwable why)
	{
		log.warn("Cannot draw for {}, leaving it alone", h.marks.plugin, why);
		h.strange = from;
		giveBack(h);
	}

	private synchronized void check(boolean tick)
	{
		each(marks ->
		{
			if (marks.changed(tick))
			{
				marksChanged();
			}
		});
	}

	/** A plugin that turns out to be different gets its overlay back; the others go on. */
	private void each(Consumer<Takeover> what)
	{
		for (Held h : held)
		{
			if (h.on)
			{
				try
				{
					what.accept(h.marks);
				}
				catch (RuntimeException | LinkageError e)
				{
					strange(h, active(h.marks.plugin), e);
				}
			}
		}
	}

	@Subscribe
	public void onWorldViewLoaded(WorldViewLoaded event)
	{
		clientThread.invokeLater(this::reload);
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState().getState() < GameState.LOADING.getState())
		{
			if (gpuMap != null)
			{
				gpuMap.loggedOut();
			}
			if (detachedMap != null)
			{
				detachedMap.loggedOut();
			}
		}
		clientThread.invokeLater(this::reload);
	}

	private void marksChanged()
	{
		scene.changed();
		mapChanged = true;
	}

	private void reload()
	{
		if (running)
		{
			again();
			marksChanged();
		}
	}

	@Subscribe
	public void onPluginChanged(PluginChanged event)
	{
		clientThread.invokeLater(() ->
		{
			for (Held h : held)
			{
				if (h.strange == event.getPlugin())
				{
					h.strange = null;
				}
			}
			look();
		});
	}

	@Subscribe
	public void onProfileChanged(ProfileChanged event)
	{
		clientThread.invokeLater(() ->
		{
			if (!running)
			{
				return;
			}
			readConfig();
			hook.setFastCharacters(config.fastCharacters());
			look();
			settings(null);
		});
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		clientThread.invokeLater(() ->
		{
			if (!running)
			{
				return;
			}
			switch (event.getGroup())
			{
				case GpuPluginConfig.GROUP:
					scene.settingsChanged();
					gpuMap.settingsChanged();
					break;
				case RuneLiteConfig.GROUP_NAME:
					if ("fontType".equals(event.getKey()))
					{
						scene.settingsChanged();
					}
					break;
				case GpuMarkersConfig.GROUP:
					readConfig();
					hook.setFastCharacters(config.fastCharacters());
					look();
					settings(null);
					break;
				default:
					settings(event.getGroup());
			}
		});
	}

	/** Of one plugin, or all for null. */
	private synchronized void settings(String group)
	{
		final boolean[] some = {false};
		each(marks ->
		{
			if (group == null || marks.group.equals(group))
			{
				some[0] = true;
				marks.settings();
			}
		});
		if (some[0])
		{
			// They may have changed what is left to the overlays
			look();
		}
	}

	/** Puts aside the overlays whose marks we draw, and back those whose marks we do not. */
	private synchronized void look()
	{
		drawing = hook.active();
		final boolean on = running && !broken && drawing;
		overlayManager.remove(mapOverlay);
		if (on && config.minimap())
		{
			overlayManager.add(mapOverlay);
		}
		if (gpuMap != null)
		{
			final boolean sharp = on && config.wholeMinimap() && !mapBroken;
			gpuMap.setEnabled(sharp);
			gpuMap.setSteps(config.minimapSteps());
			if (sharp != sharpAdded)
			{
				sharpAdded = sharp;
				if (sharp)
				{
					overlayManager.add(gpuMap.hole);
					overlayManager.add(gpuMap.below);
				}
				else
				{
					overlayManager.remove(gpuMap.hole);
					overlayManager.remove(gpuMap.below);
					if (client.isClientThread())
					{
						gpuMap.stop();
					}
					else
					{
						clientThread.invokeLater(gpuMap::stop);
					}
				}
			}
		}
		if (detachedMap != null)
		{
			final boolean detach = running && config.detachedMinimap();
			detachedMap.setEnabled(detach);
			if (detach != detachedAdded)
			{
				detachedAdded = detach;
				if (detach)
				{
					overlayManager.add(detachedMap.anchor);
					overlayManager.add(detachedMap.afterLayer);
				}
				else
				{
					overlayManager.remove(detachedMap.anchor);
					overlayManager.remove(detachedMap.afterLayer);
					if (client.isClientThread())
					{
						detachedMap.destroy();
					}
					else
					{
						clientThread.invokeLater(detachedMap::destroy);
					}
				}
			}
		}
		for (Held h : held)
		{
			final Plugin from = on && h.marks.wanted(config) ? active(h.marks.plugin) : null;
			if (from != null && from != h.strange)
			{
				try
				{
					if (!h.on)
					{
						h.marks.start(from);
						h.marks.settings();
						h.mapOk = h.marks.hasMapOverlay(from.getClass().getClassLoader());
						if (h.marks.mapOverlay() != null && !h.mapOk)
						{
							log.warn("Minimap overlay {} not found for {}, leaving its minimap marks to it", h.marks.mapOverlay(), from.getName());
						}
						h.on = true;
						log.info("Drawing for {}", from.getName());
					}
					take(h);
				}
				catch (ReflectiveOperationException | RuntimeException | LinkageError e)
				{
					strange(h, from, e);
				}
			}
			else if (h.on)
			{
				giveBack(h);
			}
		}
		if (scene != null)
		{
			marksChanged();
		}
	}

	private Plugin active(String name)
	{
		for (Plugin p : pluginManager.getPlugins())
		{
			if (p.getClass().getName().equals(name) && pluginManager.isPluginActive(p))
			{
				return p;
			}
		}
		return null;
	}

	/** Its overlay may be there again: the plugin adds it whenever it starts. */
	private void take(Held h) throws ReflectiveOperationException
	{
		final Set<String> muted = h.marks.muted();
		if (muted == null)
		{
			unmute(h);
			// With some settings a plugin's marks are not ours to draw
			h.aside.removeIf(o ->
			{
				if (h.marks.draws(o.getClass().getName()))
				{
					return false;
				}
				if (h.marks.overlayThere(o))
				{
					overlayManager.add(o);
				}
				return true;
			});
		}
		else
		{
			for (Overlay o : h.aside)
			{
				if (h.marks.overlayThere(o))
				{
					overlayManager.add(o);
				}
			}
			h.aside.clear();
		}
		if ((!config.minimap() || !h.mapOk) && h.map != null)
		{
			if (h.marks.overlayThere(h.map))
			{
				overlayManager.add(h.map);
			}
			h.map = null;
		}
		final Overlay[] found = {null};
		overlayManager.removeIf(o ->
		{
			final String name = o.getClass().getName();
			if (config.minimap() && h.mapOk && h.marks.drawsMap(name))
			{
				h.map = o;
				return true;
			}
			if (!h.marks.draws(name))
			{
				return false;
			}
			if (muted == null)
			{
				h.aside.add(o);
				return true;
			}
			found[0] = o;
			return false;
		});
		if (found[0] != null && (h.mute == null || !h.mute.matches(found[0], muted)))
		{
			unmute(h);
			h.mute = new Takeover.Mute(found[0], muted);
		}
		put(h.marks.rest(), !h.aside.isEmpty());
		put(h.marks.mapRest(), h.map != null);
	}

	private void put(Overlay ours, boolean there)
	{
		if (ours != null && there)
		{
			overlayManager.add(ours);
		}
		else if (ours != null)
		{
			overlayManager.remove(ours);
		}
	}

	private void giveBack(Held h)
	{
		final boolean was = h.on;
		put(h.marks.rest(), false);
		put(h.marks.mapRest(), false);
		if (active(h.marks.plugin) != null)
		{
			if (h.map != null)
			{
				h.aside.add(h.map);
			}
			for (Overlay o : h.aside)
			{
				if (h.marks.overlayThere(o))
				{
					overlayManager.add(o);
				}
			}
		}
		h.map = null;
		h.mapOk = false;
		h.aside.clear();
		h.on = false;
		h.marks.stop();
		unmute(h);
		if (was)
		{
			log.info("No longer drawing for {}", h.marks.plugin);
		}
	}

	private void unmute(Held h)
	{
		if (h.mute != null)
		{
			try
			{
				h.mute.undo();
			}
			catch (IllegalAccessException e)
			{
				throw new IllegalStateException(e);
			}
			h.mute = null;
		}
	}

	// ---- what to draw

	@Override
	public Ground ground()
	{
		final WorldView wv = client.getTopLevelWorldView();
		return wv == null || client.getGameState().getState() < GameState.LOADING.getState() ? null : Ground.of(wv);
	}

	@Override
	public synchronized void still(Layer to)
	{
		final float scale = widthScale;
		each(marks -> marks.still(to, scale));
	}

	@Override
	public synchronized void moving(Layer to)
	{
		final float scale = widthScale;
		if (to.view() != null)
		{
			each(marks -> marks.moving(to, scale));
		}
	}

	@Override
	public synchronized void outlines(Outlines to)
	{
		final float scale = widthScale;
		each(marks -> marks.outlines(to, scale));
	}

	private synchronized void drawMap(Graphics2D graphics)
	{
		// The new minimap has them already
		final Widget ownMap = detachedMap == null ? null : detachedMap.minimapWidget();
		if (!drawing || client.getTopLevelWorldView() == null || gpuMap.open() || !minimap.begin(client, spriteManager, graphics, ownMap))
		{
			return;
		}
		minimap.draw(still());
		moving(minimap);
	}

	@Override
	public synchronized MapMarks still()
	{
		final WorldView wv = client.getTopLevelWorldView();
		if (mapChanged || wv.getBaseX() != mapX || wv.getBaseY() != mapY)
		{
			mapChanged = false;
			mapX = wv.getBaseX();
			mapY = wv.getBaseY();
			stillOnMap.clear();
			if (config.minimap())
			{
				stillOnMap(wv);
				if (wv.worldEntities() != null)
				{
					for (WorldEntity boat : wv.worldEntities())
					{
						stillOnMap(boat.getWorldView());
					}
				}
			}
			stillOnMap.done();
		}
		return stillOnMap;
	}

	@Override
	public synchronized void moving(MapPainter to)
	{
		if (config.minimap())
		{
			eachMap(marks -> marks.onMap(to));
		}
	}

	private void eachMap(Consumer<Takeover> what)
	{
		for (Held h : held)
		{
			if (h.on && h.mapOk)
			{
				try
				{
					what.accept(h.marks);
				}
				catch (RuntimeException | LinkageError e)
				{
					strange(h, active(h.marks.plugin), e);
				}
			}
		}
	}

	@Override
	public void mapFailed(Throwable t)
	{
		log.error("The new minimap does not work here, the game's own stays", t);
		mapBroken = true;
		look();
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		if (event.getVarbitId() == VarbitID.MINIMAP_STATE)
		{
			gpuMap.checkAgain();
		}
	}

	@Subscribe
	public void onItemSpawned(ItemSpawned event)
	{
		gpuMap.itemsChanged();
	}

	@Subscribe
	public void onItemDespawned(ItemDespawned event)
	{
		gpuMap.itemsChanged();
	}

	private void stillOnMap(WorldView view)
	{
		if (view != null)
		{
			stillOnMap.on(view);
			eachMap(marks -> marks.stillOnMap(stillOnMap, view));
		}
	}

	@Override
	public int distance()
	{
		return renderDistance;
	}

	@Override
	public float labelSize()
	{
		return labelScale;
	}

	@Override
	public void failed()
	{
		broken = true;
		look();
	}
}
