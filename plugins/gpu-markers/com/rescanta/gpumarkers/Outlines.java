package com.rescanta.gpumarkers;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import net.runelite.api.AABB;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.DecorativeObject;
import net.runelite.api.GameObject;
import net.runelite.api.GroundObject;
import net.runelite.api.ItemLayer;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.Renderable;
import net.runelite.api.TileObject;
import net.runelite.api.WallObject;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import org.lwjgl.system.MemoryUtil;

/**
 * Characters and objects with a line around them. Characters' models are copied when the game hands them to the GPU
 * plugin. For an outline or a clickbox, what is inside and how far away the line reaches is up to the graphics card. A hull is worked
 * out here, but only which points belong to it.
 */
public final class Outlines
{
	/** Of one pass: two bits each in the mask. Inside is what has both: a clickbox needs them, an outline sets both at once. */
	static final int PASS = 16;
	private static final int BOTH = 1 | 1 << PASS;

	/** An outline, a hull, a clickbox, an arrow, a picture or some of them. Colours are ARGB, widths pixels of the screen. */
	public static final class Look
	{
		private int color, hullLine, hullLineMouse, hullFill, boxLine, boxFill, boxLineMouse, boxFillMouse;
		private float width, feather, hullWidth, boxWidth;
		private int arrow;
		private float arrowUp, pictureLeft, pictureTop;
		private BufferedImage picture;
		/** The game handed the character over in this frame. */
		private boolean met;
		/** Where the character is, as in Outlines. */
		private WorldView view;
		private float[] boat;

		void reset()
		{
			met = false;
			color = hullLine = hullLineMouse = hullFill = boxLine = boxFill = boxLineMouse = boxFillMouse = arrow = 0;
			picture = null;
			width = feather = hullWidth = boxWidth = 0;
		}

		/** Feather from 0 to 4 is how much of the width fades out, as in ModelOutlineRenderer. */
		public Look outline(int argb, float width, float feather)
		{
			color = argb;
			this.width = argb >>> 24 <= Network.INVISIBLE ? 0 : width;
			this.feather = Math.max(0, Math.min(4, feather)) / 4 * Math.max(0, width - 0.5f);
			return this;
		}

		/** The shape without dents around it. */
		public Look hull(int line, int fill, float width)
		{
			return hull(line, fill, width, line);
		}

		/** The other line is for the mouse on it. */
		public Look hull(int line, int fill, float width, int lineMouse)
		{
			hullLine = line;
			hullLineMouse = lineMouse;
			hullFill = fill;
			hullWidth = width;
			return this;
		}

		/** Where the mouse hits it, as Perspective.getClickbox. The other colours are for the mouse on it. */
		public Look clickbox(int line, int fill, float width, int lineMouse, int fillMouse)
		{
			boxLine = line;
			boxFill = fill;
			boxWidth = width;
			boxLineMouse = lineMouse;
			boxFillMouse = fillMouse;
			return this;
		}

		/** An arrow pointing down, this much above its highest point; in pixels of the interface. */
		public Look arrow(int argb, float up)
		{
			arrow = argb;
			arrowUp = up;
			return this;
		}

		/** A picture; where its left and its top are from the middle of what can be seen of it, in pixels of the interface. */
		public Look picture(BufferedImage image, float left, float top)
		{
			picture = image;
			pictureLeft = left;
			pictureTop = top;
			return this;
		}

		private boolean shapes()
		{
			return width > 0 || hullWidth > 0 || hullFill != 0 || boxLine != 0 || boxFill != 0;
		}

		private boolean signs()
		{
			return arrow != 0 || picture != null;
		}
	}

	private final Map<Renderable, Look> wanted = new IdentityHashMap<>();
	private Look[] lookPool = new Look[32];
	private int poolUsed;

	/** Of the characters drawn in this frame, in passes: where their triangles end, and what the shader wants to know. */
	private int count;
	private int[] ends = new int[PASS];
	private float[] low = new float[PASS * 3], high = new float[PASS * 3], colors = new float[PASS * 4], fills = new float[PASS * 4],
		looks = new float[PASS * 2];

	private IntBuffer directCorners = allocate(4096), directTriangles = allocate(8192);
	private long cornersAddr = MemoryUtil.memAddress(directCorners), trianglesAddr = MemoryUtil.memAddress(directTriangles);
	private int cornersUsed, trianglesUsed;

	private final Hull hull = new Hull();
	private float[] placed = new float[4096];
	/** Hulls, above everything else. */
	final Pieces above = new Pieces();
	/** On the main map, all of them. */
	final Signs signs = new Signs();
	private Icons icons;
	private WorldView view;
	/** Of the boat whose things are being handed over, as in Part.place; null for the main map. */
	private float[] boat;
	private float[] matrix;
	private float cameraX, cameraY, cameraZ;
	/** Of the interface, where the screen goes from -1 to 1. */
	private float pixelX, pixelY, mouseX, mouseY;

	private static IntBuffer allocate(int ints)
	{
		return ByteBuffer.allocateDirect(ints * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
	}

	/** Matrix: by columns, without the camera's place, as in camera.glsl. Size and mouse in the interface's pixels, from the scene's top left. */
	void start(WorldView view, Icons icons, float[] matrix, float cameraX, float cameraY, float cameraZ, int width, int height, int mouseX, int mouseY)
	{
		this.icons = icons;
		pixelX = 2f / width;
		pixelY = 2f / height;
		this.mouseX = mouseX * pixelX - 1;
		this.mouseY = 1 - mouseY * pixelY;
		on(view, null);
		this.matrix = matrix;
		this.cameraX = cameraX;
		this.cameraY = cameraY;
		this.cameraZ = cameraZ;
		above.clear();
		signs.clear();
		wanted.clear();
		poolUsed = 0;
		count = cornersUsed = trianglesUsed = 0;
	}

	/** What comes next is on this map or boat. The place is read later, whenever something is on it. */
	void on(WorldView view, float[] place)
	{
		this.view = view;
		boat = place;
	}

	/** How much was asked for and drawn. */
	int asked()
	{
		return wanted.size() + count + above.count() + signs.count();
	}

	/** A player or NPC, also one that another plugin hides. */
	public Look character(Renderable character)
	{
		Look look = wanted.get(character);
		if (look == null)
		{
			if (poolUsed == lookPool.length)
			{
				lookPool = Arrays.copyOf(lookPool, lookPool.length * 2);
			}
			look = lookPool[poolUsed];
			if (look == null)
			{
				look = lookPool[poolUsed] = new Look();
			}
			else
			{
				look.reset();
			}
			poolUsed++;
			look.view = view;
			look.boat = boat;
			wanted.put(character, look);
		}
		return look;
	}

	/** One the game does not draw, on the ground at this height. */
	void hidden(Actor character, int height, Look look)
	{
		final LocalPoint at = character.getLocalLocation();
		model(look, character, character.getCurrentOrientation(), at.getX(), height, at.getY(), true);
	}

	/**
	 * After the game's characters: those asked for that it did not hand over. Another plugin hides them (Entity Hider), or they are
	 * out of view. ModelOutlineRenderer draws around hidden ones too.
	 */
	void missed(Client client)
	{
		final WorldView before = view;
		final float[] boatBefore = boat;
		for (Map.Entry<Renderable, Look> e : wanted.entrySet())
		{
			final Look look = e.getValue();
			if (look.met || !(e.getKey() instanceof Actor))
			{
				continue;
			}
			final Actor a = (Actor) e.getKey();
			final LocalPoint at = a.getLocalLocation();
			if (at == null || look.view == null)
			{
				continue;
			}
			on(look.view, look.boat);
			final int size = a.getFootprintSize(), height = Perspective.getFootprintTileHeight(client, at, look.view.getPlane(), size);
			if (farOff(look, at.getX(), height, at.getY(), size))
			{
				continue;
			}
			final int orient = a.getCurrentOrientation();
			if (look.signs())
			{
				sighted = 0;
				sight(a, orient, at.getX(), height, at.getY());
				signs(look);
			}
			if (look.shapes())
			{
				hidden(a, height, look);
			}
		}
		on(before, boatBefore);
	}

	/** Not on the screen, by a box with much room for its model: working that out costs more than all the rest. */
	private boolean farOff(Look look, int x, int y, int z, int size)
	{
		final int wide = (size + 2) * Perspective.LOCAL_TILE_SIZE, tall = (size + 3) * 2 * Perspective.LOCAL_TILE_SIZE;
		for (int i = 0; i < 8; i++)
		{
			box[i * 3] = x + ((i & 1) * 2 - 1) * wide;
			box[i * 3 + 1] = (i & 2) == 0 ? y - tall : y + Perspective.LOCAL_TILE_SIZE;
			box[i * 3 + 2] = z + ((i >> 2) * 2 - 1) * wide;
		}
		ontoMap(box, 8);
		return boxAway(look);
	}

	/**
	 * Null if it has none right now. The game throws for an object whose animation is just changing, and the next frame is fine again:
	 * no reason to give up on a plugin.
	 */
	static Model modelOf(Renderable r)
	{
		if (r == null || r instanceof Model)
		{
			return (Model) r;
		}
		try
		{
			return r.getModel();
		}
		catch (RuntimeException e)
		{
			return null;
		}
	}

	public WorldView view()
	{
		return view;
	}

	boolean any()
	{
		return !wanted.isEmpty();
	}

	/** The game hands over a character (already passed scene culling). */
	void character(Renderable r, Model m, int orient, int x, int y, int z)
	{
		final Look look = wanted.get(r);
		if (look != null)
		{
			look.met = true;
			model(look, m, orient, x, y, z, false);
			if (look.signs())
			{
				sighted = 0;
				sight(m, orient, x, y, z);
				signs(look);
			}
		}
	}

	/** Scenery and things on the ground, where ModelOutlineRenderer finds them. */
	public void object(TileObject o, Look look)
	{
		if (look.signs())
		{
			sighted = 0;
			sight(o);
			signs(look);
		}
		if (!look.shapes())
		{
			return;
		}
		final int x = o.getX(), y = o.getY(), z = o.getZ();
		if (o instanceof GameObject)
		{
			model(look, ((GameObject) o).getRenderable(), ((GameObject) o).getModelOrientation(), x, z, y, true);
		}
		else if (o instanceof GroundObject)
		{
			model(look, ((GroundObject) o).getRenderable(), 0, x, z, y, true);
		}
		else if (o instanceof WallObject)
		{
			final WallObject w = (WallObject) o;
			pair(look, w.getRenderable1(), x, z, y, w.getRenderable2(), x, z, y);
		}
		else if (o instanceof DecorativeObject)
		{
			final DecorativeObject d = (DecorativeObject) o;
			pair(look, d.getRenderable(), x + d.getXOffset(), z, y + d.getYOffset(), d.getRenderable2(), x + d.getXOffset2(), z, y + d.getYOffset2());
		}
		else if (o instanceof ItemLayer)
		{
			final ItemLayer i = (ItemLayer) o;
			final int up = z - i.getHeight();
			model(look, i.getBottom(), 0, x, up, y, true);
			model(look, i.getMiddle(), 0, x, up, y, true);
			model(look, i.getTop(), 0, x, up, y, true);
		}
	}

	/** Of all models looked at since it was set to 0: how many points the camera sees, the box around them from -1 to 1, and how deep they are. */
	private int sighted;
	private float leftmost, rightmost, lowest, highest;
	private double deep;

	private void sight(TileObject o)
	{
		final int x = o.getX(), y = o.getY(), z = o.getZ();
		if (o instanceof GameObject)
		{
			sight(((GameObject) o).getRenderable(), ((GameObject) o).getModelOrientation(), x, z, y);
		}
		else if (o instanceof GroundObject)
		{
			sight(((GroundObject) o).getRenderable(), 0, x, z, y);
		}
		else if (o instanceof WallObject)
		{
			sight(((WallObject) o).getRenderable1(), 0, x, z, y);
			sight(((WallObject) o).getRenderable2(), 0, x, z, y);
		}
		else if (o instanceof DecorativeObject)
		{
			final DecorativeObject d = (DecorativeObject) o;
			sight(d.getRenderable(), 0, x + d.getXOffset(), z, y + d.getYOffset());
			sight(d.getRenderable2(), 0, x + d.getXOffset2(), z, y + d.getYOffset2());
		}
	}

	private void sight(Renderable r, int orient, int x, int y, int z)
	{
		final Model m = modelOf(r);
		if (m != null)
		{
			sight(m, orient, x, y - r.getAnimationHeightOffset(), z);
		}
	}

	private void sight(Model m, int orient, int x, int y, int z)
	{
		final int vertices = m.getVerticesCount();
		place(m, vertices, orient, x, y, z);
		final float[] v = matrix, p = placed;
		if (sighted == 0)
		{
			leftmost = lowest = Float.MAX_VALUE;
			rightmost = highest = -Float.MAX_VALUE;
			deep = 0;
		}
		for (int i = 0; i < vertices; i++)
		{
			if (flat(p, i, one, 0))
			{
				leftmost = Math.min(leftmost, one[0]);
				rightmost = Math.max(rightmost, one[0]);
				lowest = Math.min(lowest, one[1]);
				highest = Math.max(highest, one[1]);
				deep += v[3] * (p[i * 3] - cameraX) + v[7] * (p[i * 3 + 1] - cameraY) + v[11] * (p[i * 3 + 2] - cameraZ);
				sighted++;
			}
		}
	}

	private void signs(Look look)
	{
		if (sighted == 0)
		{
			return;
		}
		// As far away as the thing itself, so that they fade with it
		final float far = (float) (deep / sighted), middle = (leftmost + rightmost) / 2;
		if (look.picture != null)
		{
			seenAt(middle, (lowest + highest) / 2, far, one);
			signs.picture(one[0], one[1], one[2], icons.place(look.picture), look.pictureLeft, look.pictureTop);
		}
		if (look.arrow != 0)
		{
			seenAt(middle, highest, far, one);
			signs.arrow(one[0], one[1], one[2], look.arrowUp, look.arrow);
		}
	}

	private final float[] one = new float[3];

	/** What the camera sees at this place of the screen, so far away. */
	private void seenAt(float x, float y, float far, float[] to)
	{
		final float[] v = matrix;
		final float right = far * x / (v[0] * v[0] + v[4] * v[4] + v[8] * v[8]), up = far * y / (v[1] * v[1] + v[5] * v[5] + v[9] * v[9]);
		to[0] = cameraX + v[0] * right + v[1] * up + v[3] * far;
		to[1] = cameraY + v[4] * right + v[5] * up + v[7] * far;
		to[2] = cameraZ + v[8] * right + v[9] * up + v[11] * far;
	}

	/** Two halves of one wall or decoration share a mask bit when outline-only, avoiding a seam between them. */
	private void pair(Look look, Renderable r1, int x1, int y1, int z1, Renderable r2, int x2, int y2, int z2)
	{
		if (r1 == null)
		{
			model(look, r2, 0, x2, y2, z2, true);
			return;
		}
		if (r2 == null || !(look.width > 0 && look.hullWidth <= 0 && look.hullFill == 0 && look.boxLine == 0 && look.boxFill == 0))
		{
			model(look, r1, 0, x1, y1, z1, true);
			model(look, r2, 0, x2, y2, z2, true);
			return;
		}
		final Model m1 = modelOf(r1);
		final Model m2 = modelOf(r2);
		if (m1 == null || m1.getVerticesCount() == 0)
		{
			model(look, r2, 0, x2, y2, z2, true);
			return;
		}
		if (m2 == null || m2.getVerticesCount() == 0)
		{
			model(look, r1, 0, x1, y1, z1, true);
			return;
		}
		final int ay1 = y1 - r1.getAnimationHeightOffset(), ay2 = y2 - r2.getAnimationHeightOffset();
		final boolean a1 = away(look, m1, 0, x1, ay1, z1), a2 = away(look, m2, 0, x2, ay2, z2);
		if (a1 && a2)
		{
			return;
		}
		if (a1)
		{
			outlineDirect(look, m2, m2.getVerticesCount(), 0, x2, ay2, z2, false);
			return;
		}
		if (a2)
		{
			outlineDirect(look, m1, m1.getVerticesCount(), 0, x1, ay1, z1, false);
			return;
		}
		final int v1 = m1.getVerticesCount(), v2 = m2.getVerticesCount(), bits = BOTH << count % PASS;
		final int prevCorners = cornersUsed, prevTris = trianglesUsed;
		room(v1 + v2, m1.getFaceCount() + m2.getFaceCount());
		final float[] bounds = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
		final int first1 = cornersUsed >> 2;
		writeOutlineVertices(m1, v1, 0, x1, ay1, z1, bits, bounds);
		cornersUsed += v1 * 4;
		emitOutlineTriangles(m1, m1.getFaceCount(), first1);
		final int first2 = cornersUsed >> 2;
		writeOutlineVertices(m2, v2, 0, x2, ay2, z2, bits, bounds);
		cornersUsed += v2 * 4;
		emitOutlineTriangles(m2, m2.getFaceCount(), first2);
		if (trianglesUsed == prevTris)
		{
			cornersUsed = prevCorners;
			return;
		}
		done(bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5], look.color, 0, look.width, look.feather);
	}

	private void writeOutlineVertices(Model m, int vertices, int orient, int x, int y, int z, int bits, float[] bounds)
	{
		final float[] vx = m.getVerticesX(), vy = m.getVerticesY(), vz = m.getVerticesZ();
		final float[] b = boat;
		long dst = cornersAddr + ((long) cornersUsed << 2);
		float x0 = bounds[0], y0 = bounds[1], z0 = bounds[2], x1 = bounds[3], y1 = bounds[4], z1 = bounds[5];
		if (b == null)
		{
			if (orient == 0)
			{
				for (int i = 0; i < vertices; i++)
				{
					final float px = vx[i] + x, py = vy[i] + y, pz = vz[i] + z;
					MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(px));
					MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(py));
					MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(pz));
					MemoryUtil.memPutInt(dst + 12, bits);
					dst += 16;
					x0 = Math.min(x0, px); y0 = Math.min(y0, py); z0 = Math.min(z0, pz);
					x1 = Math.max(x1, px); y1 = Math.max(y1, py); z1 = Math.max(z1, pz);
				}
			}
			else
			{
				final float sin = Perspective.SINEF[orient], cos = Perspective.COSINEF[orient];
				for (int i = 0; i < vertices; i++)
				{
					final float ox = vx[i], oz = vz[i];
					final float px = oz * sin + ox * cos + x, py = vy[i] + y, pz = oz * cos - ox * sin + z;
					MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(px));
					MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(py));
					MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(pz));
					MemoryUtil.memPutInt(dst + 12, bits);
					dst += 16;
					x0 = Math.min(x0, px); y0 = Math.min(y0, py); z0 = Math.min(z0, pz);
					x1 = Math.max(x1, px); y1 = Math.max(y1, py); z1 = Math.max(z1, pz);
				}
			}
		}
		else
		{
			final float sin = orient == 0 ? 0 : Perspective.SINEF[orient], cos = orient == 0 ? 1 : Perspective.COSINEF[orient];
			final float r00 = b[0] * cos - b[8] * sin, r01 = b[4], r02 = b[0] * sin + b[8] * cos;
			final float r10 = b[1] * cos - b[9] * sin, r11 = b[5], r12 = b[1] * sin + b[9] * cos;
			final float r20 = b[2] * cos - b[10] * sin, r21 = b[6], r22 = b[2] * sin + b[10] * cos;
			final float tx = b[0] * x + b[4] * y + b[8] * z + b[12];
			final float ty = b[1] * x + b[5] * y + b[9] * z + b[13];
			final float tz = b[2] * x + b[6] * y + b[10] * z + b[14];
			for (int i = 0; i < vertices; i++)
			{
				final float ox = vx[i], oy = vy[i], oz = vz[i];
				final float px = r00 * ox + r01 * oy + r02 * oz + tx;
				final float py = r10 * ox + r11 * oy + r12 * oz + ty;
				final float pz = r20 * ox + r21 * oy + r22 * oz + tz;
				MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(px));
				MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(py));
				MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(pz));
				MemoryUtil.memPutInt(dst + 12, bits);
				dst += 16;
				x0 = Math.min(x0, px); y0 = Math.min(y0, py); z0 = Math.min(z0, pz);
				x1 = Math.max(x1, px); y1 = Math.max(y1, py); z1 = Math.max(z1, pz);
			}
		}
		bounds[0] = x0; bounds[1] = y0; bounds[2] = z0; bounds[3] = x1; bounds[4] = y1; bounds[5] = z1;
	}

	private void model(Look look, Renderable r, int orient, int x, int y, int z, boolean preCull)
	{
		final Model m = modelOf(r);
		if (m != null)
		{
			model(look, m, orient, x, y - r.getAnimationHeightOffset(), z, preCull);
		}
	}

	private void model(Look look, Model m, int orient, int x, int y, int z, boolean preCull)
	{
		final boolean wantHull = look.hullWidth > 0 || look.hullFill != 0;
		final boolean wantOutline = look.width > 0;
		final boolean wantBox = look.boxLine != 0 || look.boxFill != 0;
		if (!wantHull && !wantOutline && !wantBox)
		{
			return;
		}
		if (preCull && away(look, m, orient, x, y, z))
		{
			return;
		}
		final int vertices = m.getVerticesCount();
		if (vertices == 0)
		{
			return;
		}
		// Fast fused single-pass for outline-only (no placed[] buffer, no getAABB vertex scan)
		if (wantOutline && !wantHull && !wantBox)
		{
			outlineDirect(look, m, vertices, orient, x, y, z, !preCull);
			return;
		}
		// Fast fused single-pass for hull-only (projects directly to Hull, only transforms surviving hull corners)
		if (wantHull && !wantOutline && !wantBox)
		{
			hullDirect(look, m, vertices, orient, x, y, z);
			return;
		}
		if (!preCull && away(look, m, orient, x, y, z))
		{
			return;
		}
		place(m, vertices, orient, x, y, z);
		if (wantHull)
		{
			hull(look, vertices);
		}
		if (wantOutline)
		{
			outline(look, m, vertices);
		}
		if (wantBox)
		{
			clickbox(look, m, vertices, orient, x, y, z);
		}
	}

	/** Whether it and what is drawn around it are off the screen, by the box around it. */
	private boolean away(Look look, Model m, int orient, int x, int y, int z)
	{
		box(m.getAABB(orient), x, y, z);
		return boxAway(look);
	}

	private boolean boxAway(Look look)
	{
		float left = Float.MAX_VALUE, right = -left, low = left, high = -left;
		int behind = 0;
		for (int i = 0; i < 8; i++)
		{
			if (!flat(box, i, boxFlat))
			{
				behind++;
			}
			left = Math.min(left, boxFlat[i * 2]);
			right = Math.max(right, boxFlat[i * 2]);
			low = Math.min(low, boxFlat[i * 2 + 1]);
			high = Math.max(high, boxFlat[i * 2 + 1]);
		}
		final float more = 2 * (CLICK_RADIUS + Math.max(look.width, Math.max(look.hullWidth, look.boxWidth)));
		return behind == 8 || behind == 0 && (left > 1 + more * pixelX || right < -1 - more * pixelX || low > 1 + more * pixelY || high < -1 - more * pixelY);
	}

	private boolean boundsAway(Look look, float x0, float y0, float z0, float x1, float y1, float z1)
	{
		final float[] b = box;
		for (int i = 0; i < 8; i++)
		{
			b[i * 3] = (i & 1) == 0 ? x0 : x1;
			b[i * 3 + 1] = (i & 2) == 0 ? y0 : y1;
			b[i * 3 + 2] = (i & 4) == 0 ? z0 : z1;
		}
		return boxAway(look);
	}

	private void box(AABB around, int x, int y, int z)
	{
		for (int i = 0; i < 8; i++)
		{
			box[i * 3] = x + around.getCenterX() + ((i & 1) * 2 - 1) * around.getExtremeX();
			box[i * 3 + 1] = y + around.getCenterY() + ((i >> 1 & 1) * 2 - 1) * around.getExtremeY();
			box[i * 3 + 2] = z + around.getCenterZ() + ((i >> 2) * 2 - 1) * around.getExtremeZ();
		}
		ontoMap(box, 8);
	}

	private void ontoMap(float[] p, int points)
	{
		final float[] m = boat;
		if (m == null)
		{
			return;
		}
		for (int i = 0; i < points * 3; i += 3)
		{
			final float x = p[i], y = p[i + 1], z = p[i + 2];
			p[i] = m[0] * x + m[4] * y + m[8] * z + m[12];
			p[i + 1] = m[1] * x + m[5] * y + m[9] * z + m[13];
			p[i + 2] = m[2] * x + m[6] * y + m[10] * z + m[14];
		}
	}

	/** As ModelUploader.uploadTempModel. */
	private void place(Model m, int vertices, int orient, int x, int y, int z)
	{
		if (placed.length < vertices * 3)
		{
			placed = new float[vertices * 6];
		}
		final float sin = orient == 0 ? 0 : Perspective.SINEF[orient], cos = orient == 0 ? 1 : Perspective.COSINEF[orient];
		final float[] vx = m.getVerticesX(), vy = m.getVerticesY(), vz = m.getVerticesZ(), p = placed;
		for (int i = 0, k = 0; i < vertices; i++)
		{
			p[k++] = vz[i] * sin + vx[i] * cos + x;
			p[k++] = vy[i] + y;
			p[k++] = vz[i] * cos - vx[i] * sin + z;
		}
		ontoMap(p, vertices);
	}

	/** Corners of a whole round clock. */
	private static final int ROUND = 48;

	/**
	 * A round clock above everything, on the main map, that faces the camera: as RuneLite's ProgressPieComponent. Radius in pixels of the
	 * interface, width in pixels of the screen. Part: how much of it is filled, from the top against the clock.
	 */
	void clock(float x, float height, float y, float radius, double part, int line, int fill, float width)
	{
		final float[] v = matrix;
		final float dx = x - cameraX, dy = height - cameraY, dz = y - cameraZ, deep = v[3] * dx + v[7] * dy + v[11] * dz;
		if (deep < 50)
		{
			return;
		}
		// How far to the right and up in the world is one radius on the screen, there
		final float right = deep * radius * pixelX / (v[0] * v[0] + v[4] * v[4] + v[8] * v[8]), up = deep * radius * pixelY / (v[1] * v[1] + v[5] * v[5] + v[9] * v[9]);
		if (placed.length < (ROUND + 1) * 3)
		{
			placed = new float[(ROUND + 1) * 3];
		}
		if (fill >>> 24 > Network.INVISIBLE && part > 0)
		{
			final int n = (int) Math.ceil(Math.min(1, part) * ROUND);
			clockPoint(0, x, height, y, 0, 0);
			for (int i = 0; i <= n; i++)
			{
				final double angle = 2 * Math.PI * Math.min(1, part) * i / n;
				clockPoint(1, x, height, y, (float) -Math.sin(angle) * right, (float) Math.cos(angle) * up);
				System.arraycopy(points[1], 0, placed, i * 3, 3);
			}
			for (int i = 0; i < n; i += 2)
			{
				point(1, i);
				point(2, i + 1);
				point(3, Math.min(i + 2, n));
				above.fill(points[1], points[0], points[2], points[3], fill);
			}
		}
		if (line >>> 24 > Network.INVISIBLE && width > 0)
		{
			for (int i = 0; i < ROUND; i++)
			{
				final double angle = 2 * Math.PI * i / ROUND;
				clockPoint(1, x, height, y, (float) -Math.sin(angle) * right, (float) Math.cos(angle) * up);
				System.arraycopy(points[1], 0, placed, i * 3, 3);
			}
			final float half = width / 2;
			for (int i = 0; i < ROUND; i++)
			{
				point(0, i);
				point(1, (i + 1) % ROUND);
				point(2, (i + ROUND - 1) % ROUND);
				point(3, (i + 2) % ROUND);
				above.half(points[0], points[1], points[2], points[3], true, half, half, half, line);
				above.half(points[0], points[1], points[2], points[3], false, half, half, half, line);
			}
		}
	}

	private void clockPoint(int which, float x, float height, float y, float right, float up)
	{
		final float[] v = matrix;
		points[which][0] = x + v[0] * right + v[1] * up;
		points[which][1] = height + v[4] * right + v[5] * up;
		points[which][2] = y + v[8] * right + v[9] * up;
	}

	/** A closed line above everything, on the main map: four corners as x, height, y. */
	void above(float[][] c, int argb, float width)
	{
		if (argb >>> 24 > Network.INVISIBLE && width > 0)
		{
			final float half = width / 2;
			for (int i = 0; i < 4; i++)
			{
				above.half(c[i], c[i + 1 & 3], c[i + 3 & 3], c[i + 2 & 3], true, half, half, half, argb);
				above.half(c[i], c[i + 1 & 3], c[i + 3 & 3], c[i + 2 & 3], false, half, half, half, argb);
			}
		}
	}

	/** Single-pass hull: composes model->clip matrix once, projects directly into Hull, transforms only surviving hull vertices. */
	private void hullDirect(Look look, Model m, int vertices, int orient, int x, int y, int z)
	{
		final float sin = orient == 0 ? 0 : Perspective.SINEF[orient], cos = orient == 0 ? 1 : Perspective.COSINEF[orient];
		final float[] v = matrix, b = boat;
		// World columns for model (vx, vy, vz) and origin relative to camera
		final float r00, r01, r02, r10, r11, r12, r20, r21, r22, tx, ty, tz;
		if (b == null)
		{
			r00 = cos;  r01 = 0; r02 = sin;
			r10 = 0;    r11 = 1; r12 = 0;
			r20 = -sin; r21 = 0; r22 = cos;
			tx = x - cameraX; ty = y - cameraY; tz = z - cameraZ;
		}
		else
		{
			r00 = b[0] * cos - b[8] * sin; r01 = b[4]; r02 = b[0] * sin + b[8] * cos;
			r10 = b[1] * cos - b[9] * sin; r11 = b[5]; r12 = b[1] * sin + b[9] * cos;
			r20 = b[2] * cos - b[10] * sin; r21 = b[6]; r22 = b[2] * sin + b[10] * cos;
			tx = b[0] * x + b[4] * y + b[8] * z + b[12] - cameraX;
			ty = b[1] * x + b[5] * y + b[9] * z + b[13] - cameraY;
			tz = b[2] * x + b[6] * y + b[10] * z + b[14] - cameraZ;
		}
		final float cx = v[0] * r00 + v[4] * r10 + v[8] * r20;
		final float cy = v[0] * r01 + v[4] * r11 + v[8] * r21;
		final float cz = v[0] * r02 + v[4] * r12 + v[8] * r22;
		final float ox = v[0] * tx + v[4] * ty + v[8] * tz;
		final float ux = v[1] * r00 + v[5] * r10 + v[9] * r20;
		final float uy = v[1] * r01 + v[5] * r11 + v[9] * r21;
		final float uz = v[1] * r02 + v[5] * r12 + v[9] * r22;
		final float oy = v[1] * tx + v[5] * ty + v[9] * tz;
		final float wx = v[3] * r00 + v[7] * r10 + v[11] * r20;
		final float wy = v[3] * r01 + v[7] * r11 + v[11] * r21;
		final float wz = v[3] * r02 + v[7] * r12 + v[11] * r22;
		final float ow = v[3] * tx + v[7] * ty + v[11] * tz;

		final float[] vx = m.getVerticesX(), vy = m.getVerticesY(), vz = m.getVerticesZ();
		hull.start(vertices);
		float left = Float.MAX_VALUE, right = -left, low = left, high = -left;
		int inFront = 0;
		for (int i = 0; i < vertices; i++)
		{
			final float x0 = vx[i], y0 = vy[i], z0 = vz[i];
			final float w = wx * x0 + wy * y0 + wz * z0 + ow;
			if (w >= 50)
			{
				final float fx = (cx * x0 + cy * y0 + cz * z0 + ox) / w;
				final float fy = (ux * x0 + uy * y0 + uz * z0 + oy) / w;
				hull.add(fx, fy, i);
				left = Math.min(left, fx);
				right = Math.max(right, fx);
				low = Math.min(low, fy);
				high = Math.max(high, fy);
				inFront++;
			}
		}
		if (inFront < 3)
		{
			return;
		}
		final float more = 2 * (CLICK_RADIUS + look.hullWidth);
		if (inFront == vertices && (left > 1 + more * pixelX || right < -1 - more * pixelX || low > 1 + more * pixelY || high < -1 - more * pixelY))
		{
			return;
		}
		final int n = hull.close();
		if (n == 0)
		{
			return;
		}
		final int[] at = hull.points();
		final float wx0 = tx + cameraX, wy0 = ty + cameraY, wz0 = tz + cameraZ;
		if (placed.length < n * 3)
		{
			placed = new float[n * 6];
		}
		final float[] p = placed;
		for (int i = 0, k = 0; i < n; i++)
		{
			final int vi = at[i];
			final float x0 = vx[vi], y0 = vy[vi], z0 = vz[vi];
			p[k++] = r00 * x0 + r01 * y0 + r02 * z0 + wx0;
			p[k++] = r10 * x0 + r11 * y0 + r12 * z0 + wy0;
			p[k++] = r20 * x0 + r21 * y0 + r22 * z0 + wz0;
		}
		emitHull(look, n, null);
	}

	private void hull(Look look, int vertices)
	{
		if (flat.length < vertices * 2)
		{
			flat = new float[vertices * 4];
		}
		hull.start(vertices);
		for (int i = 0; i < vertices; i++)
		{
			if (flat(placed, i, flat))
			{
				hull.add(flat[i * 2], flat[i * 2 + 1], i);
			}
		}
		final int n = hull.close();
		if (n > 0)
		{
			emitHull(look, n, hull.points());
		}
	}

	private void emitHull(Look look, int n, int[] at)
	{
		if (look.hullFill >>> 24 > Network.INVISIBLE)
		{
			// Two triangles a piece, all from the first point
			for (int i = 1; i < n - 1; i += 2)
			{
				point(0, at == null ? i : at[i]);
				point(1, at == null ? 0 : at[0]);
				point(2, at == null ? i + 1 : at[i + 1]);
				point(3, at == null ? Math.min(i + 2, n - 1) : at[Math.min(i + 2, n - 1)]);
				above.fill(points[0], points[1], points[2], points[3], look.hullFill);
			}
		}
		final int line = look.hullLineMouse != look.hullLine && mouseIn(n, at) ? look.hullLineMouse : look.hullLine;
		if (line >>> 24 > Network.INVISIBLE && look.hullWidth > 0)
		{
			final float half = look.hullWidth / 2;
			for (int i = 0; i < n; i++)
			{
				point(0, at == null ? i : at[i]);
				point(1, at == null ? (i + 1) % n : at[(i + 1) % n]);
				point(2, at == null ? (i + n - 1) % n : at[(i + n - 1) % n]);
				point(3, at == null ? (i + 2) % n : at[(i + 2) % n]);
				above.half(points[0], points[1], points[2], points[3], true, half, half, half, line);
				above.half(points[0], points[1], points[2], points[3], false, half, half, half, line);
			}
		}
	}

	/** On the same side of all lines around it. */
	private boolean mouseIn(int n, int[] at)
	{
		for (int i = 0; i < n; i++)
		{
			final int j = (i + 1) % n;
			flat(placed, at == null ? i : at[i], from, 0);
			flat(placed, at == null ? j : at[j], to, 0);
			if ((to[0] - from[0]) * (mouseY - from[1]) - (to[1] - from[1]) * (mouseX - from[0]) < 0)
			{
				return false;
			}
		}
		return true;
	}

	private final float[] from = new float[2], to = new float[2];

	private final float[][] points = new float[4][3];

	private void point(int which, int vertex)
	{
		System.arraycopy(placed, vertex * 3, points[which], 0, 3);
	}

	/** Single-pass outline: transforms vertices straight into the direct GPU upload buffer and culls by tight AABB. */
	private void outlineDirect(Look look, Model m, int vertices, int orient, int x, int y, int z, boolean cullTight)
	{
		final int faces = m.getFaceCount(), bits = BOTH << count % PASS, first = cornersUsed >> 2;
		final int prevCorners = cornersUsed;
		room(vertices, faces);
		final float[] vx = m.getVerticesX(), vy = m.getVerticesY(), vz = m.getVerticesZ();
		final float[] b = boat;
		long dst = cornersAddr + ((long) cornersUsed << 2);
		float x0 = Float.MAX_VALUE, y0 = x0, z0 = x0, x1 = -x0, y1 = -x0, z1 = -x0;

		if (b == null)
		{
			if (orient == 0)
			{
				for (int i = 0; i < vertices; i++)
				{
					final float px = vx[i] + x, py = vy[i] + y, pz = vz[i] + z;
					MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(px));
					MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(py));
					MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(pz));
					MemoryUtil.memPutInt(dst + 12, bits);
					dst += 16;
					x0 = Math.min(x0, px); y0 = Math.min(y0, py); z0 = Math.min(z0, pz);
					x1 = Math.max(x1, px); y1 = Math.max(y1, py); z1 = Math.max(z1, pz);
				}
			}
			else
			{
				final float sin = Perspective.SINEF[orient], cos = Perspective.COSINEF[orient];
				for (int i = 0; i < vertices; i++)
				{
					final float ox = vx[i], oz = vz[i];
					final float px = oz * sin + ox * cos + x, py = vy[i] + y, pz = oz * cos - ox * sin + z;
					MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(px));
					MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(py));
					MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(pz));
					MemoryUtil.memPutInt(dst + 12, bits);
					dst += 16;
					x0 = Math.min(x0, px); y0 = Math.min(y0, py); z0 = Math.min(z0, pz);
					x1 = Math.max(x1, px); y1 = Math.max(y1, py); z1 = Math.max(z1, pz);
				}
			}
		}
		else
		{
			final float sin = orient == 0 ? 0 : Perspective.SINEF[orient], cos = orient == 0 ? 1 : Perspective.COSINEF[orient];
			final float r00 = b[0] * cos - b[8] * sin, r01 = b[4], r02 = b[0] * sin + b[8] * cos;
			final float r10 = b[1] * cos - b[9] * sin, r11 = b[5], r12 = b[1] * sin + b[9] * cos;
			final float r20 = b[2] * cos - b[10] * sin, r21 = b[6], r22 = b[2] * sin + b[10] * cos;
			final float tx = b[0] * x + b[4] * y + b[8] * z + b[12];
			final float ty = b[1] * x + b[5] * y + b[9] * z + b[13];
			final float tz = b[2] * x + b[6] * y + b[10] * z + b[14];
			for (int i = 0; i < vertices; i++)
			{
				final float ox = vx[i], oy = vy[i], oz = vz[i];
				final float px = r00 * ox + r01 * oy + r02 * oz + tx;
				final float py = r10 * ox + r11 * oy + r12 * oz + ty;
				final float pz = r20 * ox + r21 * oy + r22 * oz + tz;
				MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(px));
				MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(py));
				MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(pz));
				MemoryUtil.memPutInt(dst + 12, bits);
				dst += 16;
				x0 = Math.min(x0, px); y0 = Math.min(y0, py); z0 = Math.min(z0, pz);
				x1 = Math.max(x1, px); y1 = Math.max(y1, py); z1 = Math.max(z1, pz);
			}
		}
		if (cullTight && boundsAway(look, x0, y0, z0, x1, y1, z1))
		{
			cornersUsed = prevCorners;
			return;
		}
		final int prevTris = trianglesUsed;
		cornersUsed = prevCorners + vertices * 4;
		emitOutlineTriangles(m, faces, first);
		if (trianglesUsed == prevTris)
		{
			cornersUsed = prevCorners;
			return;
		}
		done(x0, y0, z0, x1, y1, z1, look.color, 0, look.width, look.feather);
	}

	private void outline(Look look, Model m, int vertices)
	{
		final int faces = m.getFaceCount(), bits = BOTH << count % PASS, first = cornersUsed >> 2;
		final int prevCorners = cornersUsed, prevTris = trianglesUsed;
		room(vertices, faces);
		final float[] p = placed;
		long dst = cornersAddr + ((long) cornersUsed << 2);
		float x0 = Float.MAX_VALUE, y0 = x0, z0 = x0, x1 = -x0, y1 = -x0, z1 = -x0;
		for (int i = 0, k = 0; i < vertices; i++, k += 3)
		{
			final float px = p[k], py = p[k + 1], pz = p[k + 2];
			MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(px));
			MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(py));
			MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(pz));
			MemoryUtil.memPutInt(dst + 12, bits);
			dst += 16;
			x0 = Math.min(x0, px); y0 = Math.min(y0, py); z0 = Math.min(z0, pz);
			x1 = Math.max(x1, px); y1 = Math.max(y1, py); z1 = Math.max(z1, pz);
		}
		cornersUsed += vertices * 4;
		emitOutlineTriangles(m, faces, first);
		if (trianglesUsed == prevTris)
		{
			cornersUsed = prevCorners;
			return;
		}
		done(x0, y0, z0, x1, y1, z1, look.color, 0, look.width, look.feather);
	}

	private void emitOutlineTriangles(Model m, int faces, int first)
	{
		final int[] a = m.getFaceIndices1(), b = m.getFaceIndices2(), c = m.getFaceIndices3(), color3 = m.getFaceColors3();
		final byte[] clear = m.getFaceTransparencies();
		long dst = trianglesAddr + ((long) trianglesUsed << 2);
		final long start = dst;
		if (clear == null)
		{
			for (int i = 0; i < faces; i++)
			{
				if (color3[i] != -2)
				{
					MemoryUtil.memPutInt(dst, first + a[i]);
					MemoryUtil.memPutInt(dst + 4, first + b[i]);
					MemoryUtil.memPutInt(dst + 8, first + c[i]);
					dst += 12;
				}
			}
		}
		else
		{
			for (int i = 0; i < faces; i++)
			{
				if (color3[i] != -2 && (clear[i] & 255) < 254)
				{
					MemoryUtil.memPutInt(dst, first + a[i]);
					MemoryUtil.memPutInt(dst + 4, first + b[i]);
					MemoryUtil.memPutInt(dst + 8, first + c[i]);
					dst += 12;
				}
			}
		}
		trianglesUsed += (int) (dst - start >> 2);
	}

	/** For one more, with so many corners and triangles. */
	private void room(int moreCorners, int moreTriangles)
	{
		if (directCorners.capacity() < cornersUsed + moreCorners * 4)
		{
			final IntBuffer grown = allocate((cornersUsed + moreCorners * 4) * 2);
			final long nextAddr = MemoryUtil.memAddress(grown);
			if (cornersUsed > 0)
			{
				MemoryUtil.memCopy(cornersAddr, nextAddr, (long) cornersUsed << 2);
			}
			directCorners = grown;
			cornersAddr = nextAddr;
		}
		if (directTriangles.capacity() < trianglesUsed + moreTriangles * 3)
		{
			final IntBuffer grown = allocate((trianglesUsed + moreTriangles * 3) * 2);
			final long nextAddr = MemoryUtil.memAddress(grown);
			if (trianglesUsed > 0)
			{
				MemoryUtil.memCopy(trianglesAddr, nextAddr, (long) trianglesUsed << 2);
			}
			directTriangles = grown;
			trianglesAddr = nextAddr;
		}
		if (count == ends.length)
		{
			ends = Arrays.copyOf(ends, count * 2);
			low = Arrays.copyOf(low, count * 6);
			high = Arrays.copyOf(high, count * 6);
			colors = Arrays.copyOf(colors, count * 8);
			fills = Arrays.copyOf(fills, count * 8);
			looks = Arrays.copyOf(looks, count * 4);
		}
	}

	private void corner(float x, float y, float z, int bits)
	{
		final long dst = cornersAddr + ((long) cornersUsed << 2);
		MemoryUtil.memPutInt(dst, Float.floatToRawIntBits(x));
		MemoryUtil.memPutInt(dst + 4, Float.floatToRawIntBits(y));
		MemoryUtil.memPutInt(dst + 8, Float.floatToRawIntBits(z));
		MemoryUtil.memPutInt(dst + 12, bits);
		cornersUsed += 4;
	}

	private void tri(int i0, int i1, int i2)
	{
		final long dst = trianglesAddr + ((long) trianglesUsed << 2);
		MemoryUtil.memPutInt(dst, i0);
		MemoryUtil.memPutInt(dst + 4, i1);
		MemoryUtil.memPutInt(dst + 8, i2);
		trianglesUsed += 3;
	}

	/** The box around it, and what the shader wants to know. */
	private void done(float x0, float y0, float z0, float x1, float y1, float z1, int line, int fill, float width, float feather)
	{
		low[count * 3] = x0;
		low[count * 3 + 1] = y0;
		low[count * 3 + 2] = z0;
		high[count * 3] = x1;
		high[count * 3 + 1] = y1;
		high[count * 3 + 2] = z1;
		color(colors, line);
		color(fills, fill);
		looks[count * 2] = width;
		looks[count * 2 + 1] = feather;
		ends[count++] = trianglesUsed;
	}

	private void color(float[] to, int argb)
	{
		to[count * 4] = (argb >> 16 & 255) / 255f;
		to[count * 4 + 1] = (argb >> 8 & 255) / 255f;
		to[count * 4 + 2] = (argb & 255) / 255f;
		to[count * 4 + 3] = (argb >>> 24) / 255f;
	}

	/** So many pixels of the interface around each triangle can be clicked, as Perspective has it. */
	private static final int CLICK_RADIUS = 5;
	/** How far away the rectangles are put, to look as large as they should: anywhere the camera sees well. */
	private static final float RECTANGLES = 1000;

	private float[] flat = new float[4096];
	private final float[] box = new float[8 * 3], boxFlat = new float[8 * 2];

	/** A rectangle around every triangle as the camera sees it, as far as they are in the box around the model. */
	private void clickbox(Look look, Model m, int vertices, int orient, int x, int y, int z)
	{
		box(m.getAABB(orient), x, y, z);
		hull.start(8);
		for (int i = 0; i < 8; i++)
		{
			if (flat(box, i, boxFlat))
			{
				hull.add(boxFlat[i * 2], boxFlat[i * 2 + 1], i);
			}
		}
		final int sides = hull.close();
		if (sides == 0)
		{
			return;
		}
		final int[] order = hull.points();
		boolean mouse = true;
		for (int i = 0; i < sides && mouse; i++)
		{
			final int a = order[i] * 2, b = order[(i + 1) % sides] * 2;
			mouse = (boxFlat[b] - boxFlat[a]) * (mouseY - boxFlat[a + 1]) - (boxFlat[b + 1] - boxFlat[a + 1]) * (mouseX - boxFlat[a]) >= 0;
		}

		final boolean whole = m.useBoundingBox();
		final int faces = whole ? 0 : m.getFaceCount(), slot = count % PASS;
		room(sides + faces * 4, sides - 2 + faces * 2);
		int first = cornersUsed >> 2;
		for (int i = 0; i < sides; i++)
		{
			final int at = order[i] * 3;
			corner(box[at], box[at + 1], box[at + 2], (whole ? BOTH : 1 << PASS) << slot);
		}
		for (int i = 1; i < sides - 1; i++)
		{
			tri(first, first + i, first + i + 1);
		}

		if (!whole)
		{
			if (flat.length < vertices * 2)
			{
				flat = new float[vertices * 4];
			}
			for (int i = 0; i < vertices; i++)
			{
				if (!flat(placed, i, flat))
				{
					flat[i * 2] = Float.NaN;
				}
			}
			final int[] a = m.getFaceIndices1(), b = m.getFaceIndices2(), c = m.getFaceIndices3(), color3 = m.getFaceColors3();
			final float[] f = flat;
			boolean hit = false;
			for (int i = 0; i < faces; i++)
			{
				final int ia = a[i] * 2, ib = b[i] * 2, ic = c[i] * 2;
				final float left = Math.min(f[ia], Math.min(f[ib], f[ic])) - CLICK_RADIUS * pixelX, right = Math.max(f[ia], Math.max(f[ib], f[ic])) + CLICK_RADIUS * pixelX;
				final float low = Math.min(f[ia + 1], Math.min(f[ib + 1], f[ic + 1])) - CLICK_RADIUS * pixelY, high = Math.max(f[ia + 1], Math.max(f[ib + 1], f[ic + 1])) + CLICK_RADIUS * pixelY;
				// Not for a NaN either: a corner is behind the camera
				if (color3[i] != -2 && left < 1 && right > -1 && low < 1 && high > -1)
				{
					first = cornersUsed >> 2;
					rectangleCorner(left, low, 1 << slot);
					rectangleCorner(right, low, 1 << slot);
					rectangleCorner(left, high, 1 << slot);
					rectangleCorner(right, high, 1 << slot);
					tri(first, first + 1, first + 2);
					tri(first + 1, first + 2, first + 3);
					hit |= mouseX >= left && mouseX <= right && mouseY >= low && mouseY <= high;
				}
			}
			mouse &= hit;
		}
		float x0 = Float.MAX_VALUE, y0 = x0, z0 = x0, x1 = -x0, y1 = -x0, z1 = -x0;
		for (int i = 0; i < 24; i += 3)
		{
			x0 = Math.min(x0, box[i]);
			y0 = Math.min(y0, box[i + 1]);
			z0 = Math.min(z0, box[i + 2]);
			x1 = Math.max(x1, box[i]);
			y1 = Math.max(y1, box[i + 1]);
			z1 = Math.max(z1, box[i + 2]);
		}
		final int boxLine = mouse ? look.boxLineMouse : look.boxLine;
		done(x0, y0, z0, x1, y1, z1, boxLine, mouse ? look.boxFillMouse : look.boxFill,
			boxLine >>> 24 <= Network.INVISIBLE ? 0 : look.boxWidth, 0);
	}

	/** Where the camera sees a point, from -1 to 1. False if it is not in front of it. */
	private boolean flat(float[] from, int i, float[] to)
	{
		return flat(from, i, to, i * 2);
	}

	private boolean flat(float[] from, int i, float[] to, int at)
	{
		final float[] v = matrix;
		final float dx = from[i * 3] - cameraX, dy = from[i * 3 + 1] - cameraY, dz = from[i * 3 + 2] - cameraZ;
		final float w = v[3] * dx + v[7] * dy + v[11] * dz;
		to[at] = (v[0] * dx + v[4] * dy + v[8] * dz) / w;
		to[at + 1] = (v[1] * dx + v[5] * dy + v[9] * dz) / w;
		return w >= 50;
	}

	/** A corner the camera sees at this place of the screen. */
	private void rectangleCorner(float x, float y, int bits)
	{
		final float[] v = matrix;
		final float right = RECTANGLES * x / (v[0] * v[0] + v[4] * v[4] + v[8] * v[8]), up = RECTANGLES * y / (v[1] * v[1] + v[5] * v[5] + v[9] * v[9]);
		corner(cameraX + v[0] * right + v[1] * up + v[3] * RECTANGLES, cameraY + v[4] * right + v[5] * up + v[7] * RECTANGLES,
			cameraZ + v[8] * right + v[9] * up + v[11] * RECTANGLES, bits);
	}

	int count()
	{
		return count;
	}

	/** Of the triangles of the characters before this one. */
	int end(int before)
	{
		return before == 0 ? 0 : ends[before - 1];
	}

	/** Four ints each: x, height, y as floats, and the bit. */
	IntBuffer corners()
	{
		directCorners.clear().limit(cornersUsed);
		return directCorners;
	}

	IntBuffer triangles()
	{
		directTriangles.clear().limit(trianglesUsed);
		return directTriangles;
	}

	float[] lowData()
	{
		return low;
	}

	float[] highData()
	{
		return high;
	}

	float[] colorsData()
	{
		return colors;
	}

	float[] fillsData()
	{
		return fills;
	}

	float[] looksData()
	{
		return looks;
	}
}
