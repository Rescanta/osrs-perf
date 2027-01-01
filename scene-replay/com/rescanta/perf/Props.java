package com.rescanta.perf;

import com.rescanta.gpumarkers.MarkScene;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.runelite.api.AABB;
import net.runelite.api.GameObject;
import net.runelite.api.Model;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.Renderable;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.geometry.SimplePolygon;
import net.runelite.api.model.Jarvis;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;

/** Made-up objects and NPCs around the player, for benches of plugins that mark them, and pictures of what the plugin's own overlays draw. */
final class Props
{
	static final int BASE_X = 3200, BASE_Y = 3200;

	final TakeoverBench.Place place;
	/** Where the player stands. */
	final int x, y, plane;
	final Model box = box(100, 300), small = box(40, 60);
	/** What the game would hand to the GPU plugin. */
	private final List<Object[]> characters = new ArrayList<>();
	private int npcs;

	Props(TakeoverBench.Place place)
	{
		this.place = place;
		x = place.camera.playerX >> 7;
		y = place.camera.playerY >> 7;
		plane = place.camera.plane;
	}

	void clear()
	{
		characters.clear();
	}

	static Model box(int wide, int high)
	{
		final float[] vx = new float[8], vy = new float[8], vz = new float[8];
		for (int i = 0; i < 8; i++)
		{
			vx[i] = (i & 1) == 0 ? -wide / 2f : wide / 2f;
			vz[i] = (i & 2) == 0 ? -wide / 2f : wide / 2f;
			vy[i] = (i & 4) == 0 ? 0 : -high;
		}
		final int[] a = {0, 1, 4, 5, 0, 2, 1, 3, 0, 1, 2, 3}, b = {1, 5, 5, 6, 2, 6, 3, 7, 1, 3, 6, 7}, c = {4, 4, 6, 7, 4, 4, 5, 5, 2, 2, 3, 6};
		final Map<String, Function<Object[], Object>> says = new HashMap<>(), bounds = new HashMap<>();
		says.put("getVerticesCount", v -> 8);
		says.put("getFaceCount", v -> a.length);
		says.put("getVerticesX", v -> vx);
		says.put("getVerticesY", v -> vy);
		says.put("getVerticesZ", v -> vz);
		says.put("getFaceIndices1", v -> a);
		says.put("getFaceIndices2", v -> b);
		says.put("getFaceIndices3", v -> c);
		says.put("getFaceColors3", v -> new int[a.length]);
		bounds.put("getCenterY", v -> -high / 2);
		bounds.put("getExtremeX", v -> wide / 2);
		bounds.put("getExtremeY", v -> high / 2);
		bounds.put("getExtremeZ", v -> wide / 2);
		final AABB aabb = Bench.stand(AABB.class, bounds);
		says.put("getAABB", v -> aabb);
		final Model[] self = {null};
		says.put("getModel", v -> self[0]);
		return self[0] = Bench.stand(Model.class, says);
	}

	int height(LocalPoint at)
	{
		return Perspective.getTileHeight(place.bench.client, at, plane);
	}

	LocalPoint at(int sceneX, int sceneY)
	{
		return LocalPoint.fromScene(sceneX, sceneY, place.view);
	}

	GameObject object(int id, int sceneX, int sceneY, int config)
	{
		final LocalPoint at = at(sceneX, sceneY);
		final Map<String, Function<Object[], Object>> says = new HashMap<>();
		says.put("getId", a -> id);
		says.put("getSceneMinLocation", a -> new Point(sceneX, sceneY));
		says.put("getConfig", a -> config);
		says.put("getX", a -> at.getX());
		says.put("getY", a -> at.getY());
		says.put("getZ", a -> height(at));
		says.put("getLocalLocation", a -> at);
		says.put("getWorldLocation", a -> new WorldPoint(BASE_X + sceneX, BASE_Y + sceneY, plane));
		says.put("getWorldView", a -> place.view);
		says.put("getRenderable", a -> box);
		says.put("getClickbox", a -> Perspective.getClickbox(place.bench.client, place.view, box, 0, at.getX(), at.getY(), height(at)));
		says.put("getConvexHull", a -> hull(box, at));
		says.put("getCanvasTextLocation", a -> Perspective.getCanvasTextLocation(place.bench.client, (Graphics2D) a[0], at, (String) a[1], (int) a[2]));
		return Bench.stand(GameObject.class, says);
	}

	/** As the client does it. */
	Polygon hull(Model m, LocalPoint at)
	{
		final int n = m.getVerticesCount();
		final int[] px = new int[n], py = new int[n];
		Perspective.modelToCanvas(place.bench.client, place.view, n, at.getX(), at.getY(), height(at), 0, m.getVerticesX(), m.getVerticesZ(), m.getVerticesY(), px, py);
		final SimplePolygon p = Jarvis.convexHull(px, py);
		return p == null ? null : new Polygon(Arrays.copyOfRange(p.getX(), p.getLeft(), p.getRight() + 1), Arrays.copyOfRange(p.getY(), p.getLeft(), p.getRight() + 1), p.size());
	}

	NPC npc(int id, float sceneX, float sceneY, int size)
	{
		final int number = ++npcs, half = (size - 1) * 64;
		final LocalPoint at = new LocalPoint((int) (sceneX * 128) + 64 + half, (int) (sceneY * 128) + 64 + half, place.view);
		final WorldPoint on = new WorldPoint(BASE_X + Math.round(sceneX), BASE_Y + Math.round(sceneY), plane);
		final Map<String, Function<Object[], Object>> says = new HashMap<>(), kind = new HashMap<>();
		kind.put("getSize", a -> size);
		final NPCComposition composition = Bench.stand(NPCComposition.class, kind);
		says.put("getId", a -> id);
		says.put("getIndex", a -> number);
		says.put("getLocalLocation", a -> at);
		says.put("getWorldLocation", a -> on);
		says.put("getWorldView", a -> place.view);
		says.put("getComposition", a -> composition);
		says.put("getTransformedComposition", a -> composition);
		says.put("getFootprintSize", a -> size);
		says.put("getModel", a -> small);
		says.put("getLogicalHeight", a -> 60);
		says.put("getMinimapLocation", a -> Perspective.localToMinimap(place.bench.client, at));
		says.put("getConvexHull", a -> hull(small, at));
		says.put("getCanvasImageLocation", a -> Perspective.getCanvasImageLocation(place.bench.client, at, (BufferedImage) a[0], (int) a[1]));
		says.put("getCanvasTilePoly", a -> Perspective.getCanvasTileAreaPoly(place.bench.client, at, size));
		says.put("getCanvasTextLocation", a -> Perspective.getCanvasTextLocation(place.bench.client, (Graphics2D) a[0], at, (String) a[1], (int) a[2]));
		final NPC npc = Bench.stand(NPC.class, says);
		characters.add(new Object[]{npc, at});
		return npc;
	}

	/** With -Dhidden=true as if Entity Hider hid them all: the marks on them have to stay the same. */
	void handOver(MarkScene to)
	{
		if (Boolean.getBoolean("hidden"))
		{
			return;
		}
		for (Object[] c : characters)
		{
			final LocalPoint at = (LocalPoint) c[1];
			to.character(place.bench.scene, Bench.stand(GameObject.class, Map.of("getRenderable", a -> (Renderable) c[0])), small, 0, at.getX(), height(at), at.getY());
		}
	}

	/** The shot with these overlays on top. Their picture is enlarged with the rest of the interface. */
	BufferedImage with(List<? extends Overlay> overlays)
	{
		final BufferedImage canvas = new BufferedImage(place.camera.canvasWidth, place.camera.canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE), all = place.bench.picture();
		draw(overlays, canvas.createGraphics());
		final Graphics2D g = all.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.drawImage(canvas, 0, 0, all.getWidth(), all.getHeight(), null);
		g.dispose();
		return all;
	}

	static void draw(List<? extends Overlay> overlays, Graphics2D g)
	{
		for (Overlay o : overlays)
		{
			// As OverlayRenderer does before each
			g.setFont(FontManager.getRunescapeFont());
			g.setStroke(new java.awt.BasicStroke(1));
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
			o.render(g);
		}
	}
}
