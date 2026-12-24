package com.rescanta.gpumarkers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import net.runelite.api.AABB;
import net.runelite.api.Actor;
import net.runelite.api.DecorativeObject;
import net.runelite.api.GameObject;
import net.runelite.api.GroundObject;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.Renderable;
import net.runelite.api.TileObject;
import net.runelite.api.WallObject;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;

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

	/** An outline, a hull, a clickbox or some of them. Colours are ARGB, widths pixels of the screen. */
	public static final class Look
	{
		private int color, hullLine, hullFill, boxLine, boxFill, boxLineMouse, boxFillMouse;
		private float width, feather, hullWidth, boxWidth;

		/** Feather from 0 to 4 is how much of the width fades out, as in ModelOutlineRenderer. */
		public Look outline(int argb, float width, float feather)
		{
			color = argb;
			this.width = argb >>> 24 <= Network.INVISIBLE ? 0 : width;
			this.feather = feather / 4 * (width - 0.5f);
			return this;
		}

		/** The shape without dents around it. */
		public Look hull(int line, int fill, float width)
		{
			hullLine = line;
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
	}

	private final Map<Renderable, Look> wanted = new IdentityHashMap<>();

	/** Of the characters drawn in this frame, in passes: where their triangles end, and what the shader wants to know. */
	private int count;
	private int[] ends = new int[PASS];
	private float[] low = new float[PASS * 3], high = new float[PASS * 3], colors = new float[PASS * 4], fills = new float[PASS * 4],
		looks = new float[PASS * 2];

	private int[] corners = new int[4096], triangles = new int[8192];
	private int cornersUsed, trianglesUsed;

	private final Hull hull = new Hull();
	private float[] placed = new float[4096];
	/** Hulls, above everything else. */
	final Pieces above = new Pieces();
	private WorldView view;
	/** Of the boat whose things are being handed over, as in Part.place; null for the main map. */
	private float[] boat;
	private float[] matrix;
	private float cameraX, cameraY, cameraZ;
	/** Of the interface, where the screen goes from -1 to 1. */
	private float pixelX, pixelY, mouseX, mouseY;
	private IntBuffer direct = allocate(8192);

	private static IntBuffer allocate(int ints)
	{
		return ByteBuffer.allocateDirect(ints * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
	}

	/** Matrix: by columns, without the camera's place, as in camera.glsl. Size and mouse in the interface's pixels, from the scene's top left. */
	void start(WorldView view, float[] matrix, float cameraX, float cameraY, float cameraZ, int width, int height, int mouseX, int mouseY)
	{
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
		wanted.clear();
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
		return wanted.size() + count + above.count();
	}

	/** A player or NPC, if the game draws it in this frame. */
	public Look character(Renderable character)
	{
		return wanted.computeIfAbsent(character, c -> new Look());
	}

	/** One the game does not draw, on the ground at this height. */
	void hidden(Actor character, int height, Look look)
	{
		final LocalPoint at = character.getLocalLocation();
		model(look, character, character.getCurrentOrientation(), at.getX(), height, at.getY());
	}

	public WorldView view()
	{
		return view;
	}

	boolean any()
	{
		return !wanted.isEmpty();
	}

	/** The game hands over a character. */
	void character(Renderable r, Model m, int orient, int x, int y, int z)
	{
		final Look look = wanted.get(r);
		if (look != null)
		{
			model(look, m, orient, x, y, z);
		}
	}

	/** Scenery, where ModelOutlineRenderer finds it. */
	public void object(TileObject o, Look look)
	{
		final int x = o.getX(), y = o.getY(), z = o.getZ();
		if (o instanceof GameObject)
		{
			model(look, ((GameObject) o).getRenderable(), ((GameObject) o).getModelOrientation(), x, z, y);
		}
		else if (o instanceof GroundObject)
		{
			model(look, ((GroundObject) o).getRenderable(), 0, x, z, y);
		}
		else if (o instanceof WallObject)
		{
			model(look, ((WallObject) o).getRenderable1(), 0, x, z, y);
			model(look, ((WallObject) o).getRenderable2(), 0, x, z, y);
		}
		else if (o instanceof DecorativeObject)
		{
			final DecorativeObject d = (DecorativeObject) o;
			model(look, d.getRenderable(), 0, x + d.getXOffset(), z, y + d.getYOffset());
			model(look, d.getRenderable2(), 0, x + d.getXOffset2(), z, y + d.getYOffset2());
		}
	}

	private void model(Look look, Renderable r, int orient, int x, int y, int z)
	{
		final Model m = r == null ? null : r instanceof Model ? (Model) r : r.getModel();
		if (m != null)
		{
			model(look, m, orient, x, y - r.getAnimationHeightOffset(), z);
		}
	}

	private void model(Look look, Model m, int orient, int x, int y, int z)
	{
		if (away(look, m, orient, x, y, z))
		{
			return;
		}
		final int vertices = m.getVerticesCount();
		place(m, vertices, orient, x, y, z);
		if (look.hullWidth > 0 || look.hullFill != 0)
		{
			hull(look, vertices);
		}
		if (look.width > 0)
		{
			outline(look, m, vertices);
		}
		if (look.boxLine != 0 || look.boxFill != 0)
		{
			clickbox(look, m, vertices, orient, x, y, z);
		}
	}

	/** Whether it and what is drawn around it are off the screen, by the box around it. */
	private boolean away(Look look, Model m, int orient, int x, int y, int z)
	{
		box(m.getAABB(orient), x, y, z);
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
		final int[] at = hull.points();
		if (look.hullFill >>> 24 > Network.INVISIBLE)
		{
			// Two triangles a piece, all from the first point
			for (int i = 1; i < n - 1; i += 2)
			{
				point(0, at[i]);
				point(1, at[0]);
				point(2, at[i + 1]);
				point(3, at[Math.min(i + 2, n - 1)]);
				above.fill(points[0], points[1], points[2], points[3], look.hullFill);
			}
		}
		if (look.hullLine >>> 24 > Network.INVISIBLE && look.hullWidth > 0)
		{
			final float half = look.hullWidth / 2;
			for (int i = 0; i < n; i++)
			{
				point(0, at[i]);
				point(1, at[(i + 1) % n]);
				point(2, at[(i + n - 1) % n]);
				point(3, at[(i + 2) % n]);
				above.half(points[0], points[1], points[2], points[3], true, half, half, half, look.hullLine);
				above.half(points[0], points[1], points[2], points[3], false, half, half, half, look.hullLine);
			}
		}
	}

	private final float[][] points = new float[4][3];

	private void point(int which, int vertex)
	{
		System.arraycopy(placed, vertex * 3, points[which], 0, 3);
	}

	private void outline(Look look, Model m, int vertices)
	{
		final int faces = m.getFaceCount(), bits = BOTH << count % PASS, first = cornersUsed / 4;
		room(vertices, faces);
		final float[] p = placed;
		float x0 = Float.MAX_VALUE, y0 = x0, z0 = x0, x1 = -x0, y1 = -x0, z1 = -x0;
		for (int i = 0; i < vertices; i++)
		{
			final float px = p[i * 3], py = p[i * 3 + 1], pz = p[i * 3 + 2];
			corner(px, py, pz, bits);
			x0 = Math.min(x0, px);
			y0 = Math.min(y0, py);
			z0 = Math.min(z0, pz);
			x1 = Math.max(x1, px);
			y1 = Math.max(y1, py);
			z1 = Math.max(z1, pz);
		}

		final int[] a = m.getFaceIndices1(), b = m.getFaceIndices2(), c = m.getFaceIndices3(), color3 = m.getFaceColors3();
		final byte[] clear = m.getFaceTransparencies();
		int k = trianglesUsed;
		for (int i = 0; i < faces; i++)
		{
			if (color3[i] != -2 && (clear == null || (clear[i] & 255) < 254))
			{
				triangles[k++] = first + a[i];
				triangles[k++] = first + b[i];
				triangles[k++] = first + c[i];
			}
		}
		trianglesUsed = k;
		done(x0, y0, z0, x1, y1, z1, look.color, 0, look.width, look.feather);
	}

	/** For one more, with so many corners and triangles. */
	private void room(int moreCorners, int moreTriangles)
	{
		if (corners.length < cornersUsed + moreCorners * 4)
		{
			corners = Arrays.copyOf(corners, (cornersUsed + moreCorners * 4) * 2);
		}
		if (triangles.length < trianglesUsed + moreTriangles * 3)
		{
			triangles = Arrays.copyOf(triangles, (trianglesUsed + moreTriangles * 3) * 2);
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
		corners[cornersUsed++] = Float.floatToRawIntBits(x);
		corners[cornersUsed++] = Float.floatToRawIntBits(y);
		corners[cornersUsed++] = Float.floatToRawIntBits(z);
		corners[cornersUsed++] = bits;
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
		int first = cornersUsed / 4;
		for (int i = 0; i < sides; i++)
		{
			final int at = order[i] * 3;
			corner(box[at], box[at + 1], box[at + 2], (whole ? BOTH : 1 << PASS) << slot);
		}
		for (int i = 1; i < sides - 1; i++)
		{
			triangles[trianglesUsed++] = first;
			triangles[trianglesUsed++] = first + i;
			triangles[trianglesUsed++] = first + i + 1;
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
					first = cornersUsed / 4;
					rectangleCorner(left, low, 1 << slot);
					rectangleCorner(right, low, 1 << slot);
					rectangleCorner(left, high, 1 << slot);
					rectangleCorner(right, high, 1 << slot);
					for (int k = 0; k < 2; k++)
					{
						triangles[trianglesUsed++] = first + k;
						triangles[trianglesUsed++] = first + k + 1;
						triangles[trianglesUsed++] = first + k + 2;
					}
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
		done(x0, y0, z0, x1, y1, z1, mouse ? look.boxLineMouse : look.boxLine, mouse ? look.boxFillMouse : look.boxFill,
			look.boxLine >>> 24 <= Network.INVISIBLE ? 0 : look.boxWidth, 0);
	}

	/** Where the camera sees a point, from -1 to 1. False if it is not in front of it. */
	private boolean flat(float[] from, int i, float[] to)
	{
		final float[] v = matrix;
		final float dx = from[i * 3] - cameraX, dy = from[i * 3 + 1] - cameraY, dz = from[i * 3 + 2] - cameraZ;
		final float w = v[3] * dx + v[7] * dy + v[11] * dz;
		to[i * 2] = (v[0] * dx + v[4] * dy + v[8] * dz) / w;
		to[i * 2 + 1] = (v[1] * dx + v[5] * dy + v[9] * dz) / w;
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

	private IntBuffer direct(int[] data, int length)
	{
		if (direct.capacity() < length)
		{
			direct = allocate(data.length);
		}
		direct.clear();
		direct.put(data, 0, length).flip();
		return direct;
	}

	/** Four ints each: x, height, y as floats, and the bit. Good until the next call of this or triangles(). */
	IntBuffer corners()
	{
		return direct(corners, cornersUsed);
	}

	IntBuffer triangles()
	{
		return direct(triangles, trianglesUsed);
	}

	private static float[] pass(float[] all, int size, int first, int count)
	{
		return Arrays.copyOfRange(all, first * size, (first + count) * size);
	}

	float[] low(int first, int count)
	{
		return pass(low, 3, first, count);
	}

	float[] high(int first, int count)
	{
		return pass(high, 3, first, count);
	}

	float[] colors(int first, int count)
	{
		return pass(colors, 4, first, count);
	}

	float[] fills(int first, int count)
	{
		return pass(fills, 4, first, count);
	}

	float[] looks(int first, int count)
	{
		return pass(looks, 2, first, count);
	}
}
