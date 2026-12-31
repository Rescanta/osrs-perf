package com.rescanta.gpumarkers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import net.runelite.client.plugins.gpu.GpuPlugin;
import static org.lwjgl.opengl.GL33C.*;

/** Draws the minimap into the picture of the scene, in pixels of the screen. Needs a new one for every OpenGL context. */
final class MapRenderer
{
	private static final int COLOUR = 0;
	/** Of a viewport, that every graphics card with OpenGL 4 can do. */
	private static final int LARGEST = 16384;
	/** Beside lines: how dark the edge of a mark is. */
	private static final float DARK = 0.45f;

	/** Records for one draw call. */
	private static final class Batch
	{
		private final int vao = glGenVertexArrays(), vbo = glGenBuffers();
		private final int record;
		private int count;
		/** What is on the graphics card. */
		private int[] last = {};
		private int lastLength = -1;
		private IntBuffer upload;

		/** Sizes of the attributes, in floats; COLOUR for four bytes. */
		private Batch(boolean instances, int... sizes)
		{
			glBindVertexArray(vao);
			glBindBuffer(GL_ARRAY_BUFFER, vbo);
			record = Arrays.stream(sizes).map(s -> s == COLOUR ? 1 : s).sum();
			long at = 0;
			for (int i = 0; i < sizes.length; i++)
			{
				glEnableVertexAttribArray(i);
				if (sizes[i] == COLOUR)
				{
					glVertexAttribPointer(i, GL_BGRA, GL_UNSIGNED_BYTE, true, record * 4, at);
				}
				else
				{
					glVertexAttribPointer(i, sizes[i], GL_FLOAT, false, record * 4, at);
				}
				glVertexAttribDivisor(i, instances ? 1 : 0);
				at += Math.max(1, sizes[i]) * 4L;
			}
			glBindVertexArray(0);
			glBindBuffer(GL_ARRAY_BUFFER, 0);
		}

		private void still(MapSheet.Records r)
		{
			glBindBuffer(GL_ARRAY_BUFFER, vbo);
			glBufferData(GL_ARRAY_BUFFER, r.count == r.data.length ? r.data : Arrays.copyOf(r.data, r.count), GL_STATIC_DRAW);
			glBindBuffer(GL_ARRAY_BUFFER, 0);
			count = r.count / record;
		}

		/** Sent only if it is different from the last time. */
		private void moving(MapSheet.Records r)
		{
			if (lastLength == r.count && Arrays.equals(last, 0, r.count, r.data, 0, r.count))
			{
				return;
			}
			if (last.length < r.count)
			{
				last = new int[Math.max(r.data.length, r.count)];
			}
			System.arraycopy(r.data, 0, last, 0, r.count);
			lastLength = r.count;
			count = r.count / record;
			if (count > 0)
			{
				if (upload == null || upload.capacity() < r.count)
				{
					upload = ByteBuffer.allocateDirect(Math.max(r.data.length, 256) * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
				}
				upload.clear();
				upload.put(r.data, 0, r.count).flip();
				glBindBuffer(GL_ARRAY_BUFFER, vbo);
				glBufferData(GL_ARRAY_BUFFER, upload, GL_STREAM_DRAW);
				glBindBuffer(GL_ARRAY_BUFFER, 0);
			}
		}

		private void squares()
		{
			glBindVertexArray(vao);
			glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count);
		}

		private void free()
		{
			glDeleteVertexArrays(vao);
			glDeleteBuffers(vbo);
		}
	}

	private static final class Program
	{
		private final int id, view;

		/** Common: the part that all of them share, for corners and for pixels. */
		private Program(String name, String vertCommon, String fragCommon)
		{
			id = MarkRenderer.link(source(name + ".vert").replace("//MAP", vertCommon), source(name + ".frag").replace("//MAP", fragCommon));
			view = uniform("view");
		}

		private int uniform(String name)
		{
			return glGetUniformLocation(id, name);
		}

		private void use(View v)
		{
			glUseProgram(id);
			glUniform4fv(view, v.all);
		}
	}

	/** How the map lies in the picture of the scene. */
	static final class View
	{
		/** As map.glsl has it. */
		private final float[] all = new float[16];
		/** In pixels: the rectangle around the map, from its lower left; one of the interface, and a tile. */
		private int x, y, width, height;
		private float scale, tile;

		/** Middle: in the same pixels as x and y. Higher: how much more pixels there are upwards, if the interface is stretched. */
		void at(int x, int y, int width, int height, float middleX, float middleY, float radius, float scale, float higher)
		{
			this.x = x;
			this.y = y;
			this.width = width;
			this.height = height;
			this.scale = scale;
			all[6] = middleX - x;
			all[7] = middleY - y;
			all[8] = width;
			all[9] = height;
			all[10] = scale;
			all[12] = middleX;
			all[13] = middleY;
			all[14] = radius;
			all[15] = higher;
		}

		/** Focus: what is in the middle, in tiles of the scene. Zoom: pixels of the interface for a tile. Yaw: the camera's, 16384 for a full turn. */
		void of(float focusX, float focusY, double zoom, double yaw)
		{
			tile = (float) zoom * scale;
			final double a = yaw * Math.PI / 8192;
			all[0] = (float) Math.cos(a) * tile;
			all[1] = (float) -Math.sin(a) * tile * all[15];
			all[2] = (float) Math.sin(a) * tile;
			all[3] = (float) Math.cos(a) * tile * all[15];
			all[4] = focusX;
			all[5] = focusY;
			all[11] = tile;
		}
	}

	private final Program ground, flat, line, sprite, dot, sign, word, fade;
	private final int uFirst, uWide, uUnit, uColour;
	private final Batch flats = new Batch(false, 2, COLOUR), walls = new Batch(true, 4, COLOUR);
	private final Batch symbols = new Batch(true, 2, 4, 2), icons = new Batch(true, 2, 4, 2), boats = new Batch(true, 2, 4, 2, 1);
	private final Batch tiles = new Batch(false, 2, COLOUR);
	private final Batch stillLines = new Batch(true, 4, COLOUR), lines = new Batch(true, 4, COLOUR);
	private final Batch dots = new Batch(true, 3, COLOUR), signs = new Batch(true, 4, COLOUR), words = new Batch(true, 2, 4, 2, COLOUR);
	private final int empty = glGenVertexArrays();
	private final int colours = glGenTextures(), pictures = glGenTextures(), letters = glGenTextures(), boatPictures = glGenTextures();
	private int picturesRoom, picturesThere, boatPicturesThere, first;
	private Letters inTexture;
	private int lettersHeight;

	MapRenderer(int colorBlindMode, int colorBlindIntensity)
	{
		final int before = glGetInteger(GL_CURRENT_PROGRAM);
		final String both = source("map.glsl"), vert = both + source("mapplace.glsl");
		String frag = both + source("mapshow.glsl");
		if (colorBlindMode > 0)
		{
			frag = frag.replace("//COLORBLIND", "#define COLORBLIND_MODE " + colorBlindMode + "\n" + MarkRenderer.source(GpuPlugin.class, "colorblind.glsl"));
		}
		ground = new Program("mapground", vert, frag);
		flat = new Program("mapflat", vert, frag);
		line = new Program("mapline", vert, frag);
		sprite = new Program("mapsprite", vert, frag);
		dot = new Program("mapdot", vert, frag);
		sign = new Program("mapsign", vert, frag);
		word = new Program("mapword", vert, frag);
		fade = new Program("mapfade", "", frag);
		uFirst = ground.uniform("first");
		uWide = line.uniform("wide");
		uUnit = sprite.uniform("unit");
		uColour = fade.uniform("colour");
		for (Program p : programs())
		{
			glUseProgram(p.id);
			for (String texture : new String[]{"colors", "pictures", "letters"})
			{
				glUniform1i(p.uniform(texture), MarkRenderer.UNIT);
			}
			glUniform1f(p.uniform("colorblindIntensity"), colorBlindIntensity);
		}
		glUseProgram(before);
	}

	private static String source(String name)
	{
		return MarkRenderer.source(MapRenderer.class, name);
	}

	private Program[] programs()
	{
		return new Program[]{ground, flat, line, sprite, dot, sign, word, fade};
	}

	// ---- what is on it. All of these leave the texture unit UNIT active

	void still(MapSheet sheet, MapPictures all)
	{
		glActiveTexture(GL_TEXTURE0 + MarkRenderer.UNIT);
		if (sheet.newGround)
		{
			sheet.newGround = false;
			first = sheet.first;
			glBindTexture(GL_TEXTURE_2D, colours);
			look(GL_TEXTURE_2D, GL_LINEAR);
			glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, sheet.size, sheet.size, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, sheet.ground);
			glBindTexture(GL_TEXTURE_2D, 0);
		}
		final MapSheet.Records flat = sheet.newFlat();
		if (flat != null)
		{
			flats.still(flat);
		}
		if (sheet.newThings)
		{
			sheet.newThings = false;
			walls.still(sheet.walls);
			symbols.still(sheet.symbols);
			icons.still(sheet.icons);
		}
		if (picturesThere != all.all.size())
		{
			pictures(all);
		}
		if (boatPicturesThere != all.boats.size())
		{
			boatPicturesThere = all.boats.size();
			glBindTexture(GL_TEXTURE_2D_ARRAY, boatPictures);
			room(MapPictures.BOAT_SIDE, boatPicturesThere);
			for (int i = 0; i < boatPicturesThere; i++)
			{
				picture(i, MapPictures.BOAT_SIDE, all.boats.get(i));
			}
			glGenerateMipmap(GL_TEXTURE_2D_ARRAY);
			glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
		}
	}

	private static void room(int side, int count)
	{
		look(GL_TEXTURE_2D_ARRAY, GL_LINEAR_MIPMAP_LINEAR);
		// Down to a quarter of a pixel of the game: smaller ones are never needed
		glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAX_LEVEL, 4);
		glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, side, side, count, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, 0);
	}

	private static void picture(int number, int side, int[] pixels)
	{
		glTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, number, side, side, 1, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
	}

	private static void look(int target, int smaller)
	{
		glTexParameteri(target, GL_TEXTURE_MIN_FILTER, smaller);
		glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
		glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
		glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
	}

	private void pictures(MapPictures from)
	{
		final int side = MapPictures.SIDE;
		glBindTexture(GL_TEXTURE_2D_ARRAY, pictures);
		if (from.all.size() > picturesRoom)
		{
			picturesRoom = Math.max(64, Integer.highestOneBit(from.all.size() - 1) * 2);
			picturesThere = 0;
			room(side, picturesRoom);
		}
		for (; picturesThere < from.all.size(); picturesThere++)
		{
			picture(picturesThere, side, from.all.get(picturesThere));
		}
		glGenerateMipmap(GL_TEXTURE_2D_ARRAY);
		glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
	}

	void moving(MapSheet.Records boats, MapSheet.Records tiles, MapSheet.Records stillLines, MapSheet.Records lines, MapSheet.Records dots, MapSheet.Records signs, MapSheet.Records words, Letters from)
	{
		this.boats.moving(boats);
		this.tiles.moving(tiles);
		this.stillLines.moving(stillLines);
		this.lines.moving(lines);
		this.dots.moving(dots);
		this.signs.moving(signs);
		this.words.moving(words);
		if (this.words.count > 0)
		{
			glBindTexture(GL_TEXTURE_2D, letters);
			if (from != inTexture || lettersHeight != from.height())
			{
				inTexture = from;
				lettersHeight = from.height();
				from.fresh();
				look(GL_TEXTURE_2D, GL_LINEAR);
				glTexImage2D(GL_TEXTURE_2D, 0, GL_RG8, Letters.WIDTH, lettersHeight, 0, GL_RG, GL_UNSIGNED_BYTE, from.rows(0, lettersHeight));
			}
			final int[] rows = from.fresh();
			if (rows != null)
			{
				glTexSubImage2D(GL_TEXTURE_2D, 0, 0, rows[0], Letters.WIDTH, rows[1] - rows[0], GL_RG, GL_UNSIGNED_BYTE, from.rows(rows[0], rows[1]));
			}
			glBindTexture(GL_TEXTURE_2D, 0);
		}
	}

	// ---- drawing

	/** All of the framebuffer that is bound, in a colour multiplied by its opacity. Changes the same as draw. */
	void fade(int argb)
	{
		glViewport(0, 0, LARGEST, LARGEST);
		glEnable(GL_BLEND);
		glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
		glUseProgram(fade.id);
		glUniform4f(uColour, (argb >> 16 & 0xFF) / 255f, (argb >> 8 & 0xFF) / 255f, (argb & 0xFF) / 255f, (argb >>> 24) / 255f);
		glBindVertexArray(empty);
		glDrawArrays(GL_TRIANGLES, 0, 3);
		glBindVertexArray(0);
	}

	/** Into the framebuffer that is bound. Changes viewport, blending and program: see State. */
	void draw(View v)
	{
		glActiveTexture(GL_TEXTURE0 + MarkRenderer.UNIT);
		glViewport(v.x, v.y, v.width, v.height);
		glDisable(GL_BLEND);
		ground.use(v);
		glUniform2f(uFirst, -first, -first);
		glBindTexture(GL_TEXTURE_2D, colours);
		glBindVertexArray(empty);
		glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
		glBindTexture(GL_TEXTURE_2D, 0);
		if (flats.count > 0)
		{
			flat.use(v);
			glBindVertexArray(flats.vao);
			glDrawArrays(GL_TRIANGLES, 0, flats.count);
		}

		glEnable(GL_BLEND);
		glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
		// Walls are wider close by, within limits; others always the same
		final float part = v.scale / 1.5f, near = Math.max(0, Math.min(1, (v.tile - 3) / 6));
		lines(v, walls, between(v.tile * 0.23f, Math.max(1.1f, 1.25f * part), 2.35f * part), between(v.tile * 0.11f, 0.55f * part, 0.95f * part), 0.42f + 0.16f * near);
		sprites(v, symbols, pictures, MapPictures.ROOM, v.tile / 4);
		sprites(v, boats, boatPictures, MapPictures.BOAT_ROOM, v.tile / 4);
		if (tiles.count > 0)
		{
			flat.use(v);
			glBindVertexArray(tiles.vao);
			glDrawArrays(GL_TRIANGLES, 0, tiles.count);
		}
		final float wide = Math.max(1.35f, 1.55f * part);
		lines(v, stillLines, wide, 0.65f * part, DARK);
		lines(v, lines, wide, 0.65f * part, DARK);
		sprites(v, icons, pictures, MapPictures.ROOM, v.scale);
		if (dots.count > 0)
		{
			dot.use(v);
			dots.squares();
		}
		if (signs.count > 0)
		{
			sign.use(v);
			signs.squares();
		}
		if (words.count > 0)
		{
			word.use(v);
			glBindTexture(GL_TEXTURE_2D, letters);
			words.squares();
			glBindTexture(GL_TEXTURE_2D, 0);
		}
		glBindVertexArray(0);
	}

	private static float between(float f, float least, float most)
	{
		return Math.max(least, Math.min(most, f));
	}

	private void lines(View v, Batch of, float wide, float edge, float dark)
	{
		if (of.count > 0)
		{
			line.use(v);
			// All dark edges below all lines, or they would cut each other where they meet
			glUniform3f(uWide, wide, edge, dark);
			of.squares();
			glUniform3f(uWide, wide, edge, 0);
			of.squares();
		}
	}

	private void sprites(View v, Batch of, int pictures, int room, float unit)
	{
		if (of.count > 0)
		{
			sprite.use(v);
			glUniform2f(uUnit, unit, 1f / room);
			// For all that are not turned
			glVertexAttrib1f(3, 0);
			glBindTexture(GL_TEXTURE_2D_ARRAY, pictures);
			of.squares();
			glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
		}
	}

	/** What drawing changes, to be put back. */
	static final class State
	{
		private static final int[] SWITCHES = {GL_BLEND, GL_DEPTH_TEST, GL_CULL_FACE, GL_SCISSOR_TEST};
		private final boolean[] on = new boolean[SWITCHES.length];
		final int[] viewport = new int[4];
		int framebuffer;
		private boolean elsewhere;
		private int unit, program, from, to, fromAlpha, toAlpha;

		void keep()
		{
			for (int i = 0; i < on.length; i++)
			{
				on[i] = glIsEnabled(SWITCHES[i]);
			}
			glGetIntegerv(GL_VIEWPORT, viewport);
			framebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
			unit = glGetInteger(GL_ACTIVE_TEXTURE);
			program = glGetInteger(GL_CURRENT_PROGRAM);
			from = glGetInteger(GL_BLEND_SRC_RGB);
			to = glGetInteger(GL_BLEND_DST_RGB);
			fromAlpha = glGetInteger(GL_BLEND_SRC_ALPHA);
			toAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
			glDisable(GL_DEPTH_TEST);
			glDisable(GL_CULL_FACE);
			glDisable(GL_SCISSOR_TEST);
		}

		/** Draws into another framebuffer until everything is put back. */
		void into(int other)
		{
			elsewhere = true;
			glBindFramebuffer(GL_DRAW_FRAMEBUFFER, other);
		}

		void putBack()
		{
			if (elsewhere)
			{
				elsewhere = false;
				glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
			}
			for (int i = 0; i < on.length; i++)
			{
				if (on[i])
				{
					glEnable(SWITCHES[i]);
				}
				else
				{
					glDisable(SWITCHES[i]);
				}
			}
			glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
			glActiveTexture(unit);
			glUseProgram(program);
			glBlendFuncSeparate(from, to, fromAlpha, toAlpha);
		}
	}

	void free()
	{
		for (Program p : programs())
		{
			glDeleteProgram(p.id);
		}
		for (Batch b : new Batch[]{flats, walls, symbols, icons, boats, tiles, stillLines, lines, dots, signs, words})
		{
			b.free();
		}
		glDeleteVertexArrays(empty);
		glDeleteTextures(new int[]{colours, pictures, boatPictures, letters});
	}
}
