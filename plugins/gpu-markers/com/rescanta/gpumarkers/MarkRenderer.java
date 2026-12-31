package com.rescanta.gpumarkers;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import net.runelite.client.plugins.gpu.GpuPlugin;
import static org.lwjgl.opengl.GL33C.*;

/** Draws marks and labels into the GPU plugin's picture, with the GPU plugin's camera. One draw call a layer. */
public final class MarkRenderer
{
	/** Records for one instanced draw call. */
	private static final class Batch
	{
		private final int vao = glGenVertexArrays(), vbo = glGenBuffers();
		private int count, uploadedCount;
		/** Snapshot of the last streamed upload so unchanged per-frame data skips glBufferData. */
		private ByteBuffer last;

		/** Sizes: of the attributes, in floats; a colour of four bytes follows them. */
		private Batch(int record, int... sizes)
		{
			glBindVertexArray(vao);
			glBindBuffer(GL_ARRAY_BUFFER, vbo);
			int i = 0;
			long at = 0;
			for (int size : sizes)
			{
				glEnableVertexAttribArray(i);
				glVertexAttribPointer(i, size, GL_FLOAT, false, record, at);
				glVertexAttribDivisor(i++, 1);
				at += size * 4L;
			}
			glEnableVertexAttribArray(i);
			glVertexAttribPointer(i, GL_BGRA, GL_UNSIGNED_BYTE, true, record, at);
			glVertexAttribDivisor(i, 1);
			glBindVertexArray(0);
			glBindBuffer(GL_ARRAY_BUFFER, 0);
		}

		private void upload(ByteBuffer records, int count, int usage)
		{
			if (count > 0)
			{
				if (usage == GL_STREAM_DRAW && same(records, count))
				{
					this.count = count;
					return;
				}
				glBindBuffer(GL_ARRAY_BUFFER, vbo);
				glBufferData(GL_ARRAY_BUFFER, records, usage);
				glBindBuffer(GL_ARRAY_BUFFER, 0);
				uploadedCount = count;
				if (usage == GL_STREAM_DRAW)
				{
					remember(records);
				}
			}
			this.count = count;
		}

		private boolean same(ByteBuffer records, int count)
		{
			return uploadedCount == count && last != null && last.limit() == records.remaining() && last.equals(records);
		}

		private void remember(ByteBuffer records)
		{
			final int bytes = records.remaining();
			if (last == null || last.capacity() < bytes)
			{
				last = ByteBuffer.allocateDirect(Math.max(bytes, 1024));
			}
			final int pos = records.position();
			last.clear();
			last.put(records);
			last.flip();
			records.position(pos);
		}

		private void draw(int vertices, int mode)
		{
			if (count > 0)
			{
				glBindVertexArray(vao);
				glDrawArraysInstanced(mode, 0, vertices, count);
				glBindVertexArray(0);
			}
		}

		private void free()
		{
			glDeleteVertexArrays(vao);
			glDeleteBuffers(vbo);
			count = uploadedCount = 0;
		}
	}

	/** For labels.vert: records of Letters or Signs. */
	private static Batch labelBatch()
	{
		return new Batch(Letters.SIZE, 3, 4, 2, 1);
	}

	/** The marks of the main map or of a boat, and the camera as seen from there. */
	final class Part
	{
		private final Batch still = new Batch(Pieces.SIZE, 3, 3, 3, 3, 3), moving = new Batch(Pieces.SIZE, 3, 3, 3, 3, 3);
		private final Batch stillLabels = labelBatch(), movingLabels = labelBatch(), stillSigns = labelBatch(), movingSigns = labelBatch();
		private final float[] matrix = new float[16];
		private float cameraX, cameraY, cameraZ;

		void still(Layer layer)
		{
			still.upload(layer.pieces.finished(), layer.pieces.count(), GL_STATIC_DRAW);
			stillLabels.upload(layer.labels(), layer.labelCount(), GL_STATIC_DRAW);
			stillSigns.upload(layer.signs.finished(), layer.signs.count(), GL_STATIC_DRAW);
		}

		void moving(Layer layer)
		{
			moving.upload(layer.pieces.finished(), layer.pieces.count(), GL_STREAM_DRAW);
			movingLabels.upload(layer.labels(), layer.labelCount(), GL_STREAM_DRAW);
			movingSigns.upload(layer.signs.finished(), layer.signs.count(), GL_STREAM_DRAW);
		}

		private int marks()
		{
			return still.count + moving.count;
		}

		boolean empty()
		{
			return marks() + labels() + signs() == 0;
		}

		private int labels()
		{
			return stillLabels.count + movingLabels.count;
		}

		private int signs()
		{
			return stillSigns.count + movingSigns.count;
		}

		private void draw()
		{
			still.draw(6, GL_TRIANGLES);
			moving.draw(6, GL_TRIANGLES);
		}

		/**
		 * A boat's: place moves and turns its points onto the main map (by columns). The shaders take points from the camera's
		 * place before the matrix, so both are worked out as if the boat stood still and the camera moved around it.
		 */
		void place(float[] place)
		{
			final float[] m = main.matrix;
			for (int c = 0; c < 3; c++)
			{
				for (int r = 0; r < 4; r++)
				{
					matrix[c * 4 + r] = m[r] * place[c * 4] + m[4 + r] * place[c * 4 + 1] + m[8 + r] * place[c * 4 + 2];
				}
			}
			System.arraycopy(m, 12, matrix, 12, 4);
			final double a = place[0], b = place[4], c = place[8], d = place[1], e = place[5], f = place[9], g = place[2], h = place[6], i = place[10];
			final double x = main.cameraX - place[12], y = main.cameraY - place[13], z = main.cameraZ - place[14];
			final double all = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
			cameraX = (float) ((x * (e * i - f * h) - b * (y * i - f * z) + c * (y * h - e * z)) / all);
			cameraY = (float) ((a * (y * i - f * z) - x * (d * i - f * g) + c * (d * z - y * g)) / all);
			cameraZ = (float) ((a * (e * z - y * h) - b * (d * z - y * g) + x * (d * h - e * g)) / all);
		}

		void free()
		{
			still.free();
			moving.free();
			stillLabels.free();
			movingLabels.free();
			stillSigns.free();
			movingSigns.free();
		}
	}

	/** A program with the camera, fog and reach of camera.glsl. */
	final class Program
	{
		final int id;
		private final int view, camera, half, fog, reach, intensity;

		Program(String name)
		{
			this(name, name);
		}

		Program(String vert, String frag)
		{
			String f = source(MarkRenderer.class, frag + ".frag");
			if (colorBlindMode > 0)
			{
				// RuneLite's own filter, so that marks change like the ground
				f = f.replace("//COLORBLIND", "#define COLORBLIND_MODE " + colorBlindMode + "\n" + source(GpuPlugin.class, "colorblind.glsl"));
			}
			id = link(source(MarkRenderer.class, vert + ".vert")
				.replace("//CAMERA", (water ? "#define WATER\n" : "") + source(MarkRenderer.class, "camera.glsl")), f);
			view = uniform("view");
			camera = uniform("camera");
			half = uniform("halfSize");
			fog = uniform("fog");
			reach = uniform("reach");
			intensity = uniform("colorblindIntensity");
		}

		int uniform(String name)
		{
			return glGetUniformLocation(id, name);
		}

		void use()
		{
			use(main);
		}

		/** Boats are drawn whole: neither fog nor the reach are worked out from where they are. */
		void use(Part part)
		{
			glUseProgram(id);
			glUniformMatrix4fv(view, false, part.matrix);
			glUniform3f(camera, part.cameraX, part.cameraY, part.cameraZ);
			glUniform2f(half, viewport[2] / 2f, viewport[3] / 2f);
			glUniform3f(fog, fogDistance, part == main ? fogDepth : 0, fogEdge);
			glUniform3f(reach, reachX, reachY, part == main ? reachFar : 1e6f);
			if (colorBlindMode > 0)
			{
				glUniform1f(intensity, colorBlindIntensity);
			}
		}
	}

	/** Nobody else uses this one: RuneLite takes 0 to 2, 117 HD the first ten or so. Every card has 48. */
	static final int UNIT = 40;

	private final int colorBlindMode;
	private final float colorBlindIntensity;
	private final boolean water;
	private final Program marks, words;
	/** Only once there are some. */
	private Program signs;
	private Batch signsAbove;
	private int icons, uSignSize, uSignScale;
	private Icons inIcons;
	private int uFirst, uPart, waterTexture, waterFirst, waterWide;
	private float[] lastWater;
	private OutlineRenderer outlines;
	private final int uSize, uScale;
	private final Batch above;
	final Part main;
	private final int texture;
	private Letters inTexture;
	private int textureHeight;

	private final int[] viewport = new int[4];
	private int clientHeight = 1;
	private float fogDistance, fogDepth, fogEdge;
	private float reachX, reachY, reachFar;

	/** Needs a new one for every OpenGL context. Water: marks on it come later than the others, see onWater(). */
	public MarkRenderer(int colorBlindMode, int colorBlindIntensity, boolean water)
	{
		this.water = water;
		this.colorBlindMode = colorBlindMode;
		this.colorBlindIntensity = colorBlindIntensity;
		marks = new Program("marks");
		words = new Program("labels");
		uSize = words.uniform("size");
		uScale = words.uniform("scale");
		final int prev = glGetInteger(GL_CURRENT_PROGRAM);
		glUseProgram(words.id);
		glUniform1i(words.uniform("letters"), UNIT);
		main = new Part();
		above = new Batch(Pieces.SIZE, 3, 3, 3, 3, 3);
		texture = glGenTextures();
		if (water)
		{
			glUseProgram(marks.id);
			glUniform1i(marks.uniform("water"), UNIT);
			uFirst = marks.uniform("first");
			uPart = marks.uniform("part");
			waterTexture = glGenTextures();
			water(new float[]{Float.MAX_VALUE}, 1, 0);
		}
		glUseProgram(prev);
	}

	/** The height of the water's surface on each tile, Float.MAX_VALUE without water; one row for each y. First: where scene tile 0 is. */
	void water(float[] heights, int wide, int first)
	{
		if (first == waterFirst && wide == waterWide && lastWater != null && Arrays.equals(lastWater, heights))
		{
			return;
		}
		waterFirst = first;
		waterWide = wide;
		lastWater = heights;
		final int unit = glGetInteger(GL_ACTIVE_TEXTURE);
		glActiveTexture(GL_TEXTURE0 + UNIT);
		glBindTexture(GL_TEXTURE_2D, waterTexture);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_R32F, wide, heights.length / wide, 0, GL_RED, GL_FLOAT, heights);
		glBindTexture(GL_TEXTURE_2D, 0);
		glActiveTexture(unit);
	}

	static int link(String vert, String frag)
	{
		final int v = shader(GL_VERTEX_SHADER, vert), f = shader(GL_FRAGMENT_SHADER, frag), id = glCreateProgram();
		glAttachShader(id, v);
		glAttachShader(id, f);
		glLinkProgram(id);
		glDeleteShader(v);
		glDeleteShader(f);
		if (glGetProgrami(id, GL_LINK_STATUS) == 0)
		{
			throw new IllegalStateException(glGetProgramInfoLog(id));
		}
		return id;
	}

	private static int shader(int type, String source)
	{
		final int s = glCreateShader(type);
		glShaderSource(s, source);
		glCompileShader(s);
		if (glGetShaderi(s, GL_COMPILE_STATUS) == 0)
		{
			throw new IllegalStateException(glGetShaderInfoLog(s));
		}
		return s;
	}

	static String source(Class<?> near, String name)
	{
		try (InputStream in = near.getResourceAsStream(name))
		{
			if (in == null)
			{
				throw new IllegalStateException("no " + name);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException e)
		{
			throw new IllegalStateException(e);
		}
	}

	public int pieces()
	{
		return main.marks();
	}

	/** The camera as handed to the GPU plugin; zoom and size as the client has them. */
	void camera(double x, double y, double z, double pitch, double yaw, int zoom, int width, int height)
	{
		final double sp = Math.sin(pitch), cp = Math.cos(pitch), sy = Math.sin(yaw), cy = Math.cos(yaw);
		final double fx = 2.0 * zoom / width, fy = -2.0 * zoom / height;
		final float[] matrix = main.matrix;
		// GpuPlugin: scale(zoom) * projection(width, height, 50) * rotateX(pitch) * rotateY(yaw), by columns
		matrix[0] = (float) (fx * cy);
		matrix[1] = (float) (fy * sp * sy);
		matrix[3] = (float) (-cp * sy);
		matrix[4] = 0;
		matrix[5] = (float) (fy * cp);
		matrix[7] = (float) sp;
		matrix[8] = (float) (fx * sy);
		matrix[9] = (float) (-fy * sp * cy);
		matrix[11] = (float) (cp * cy);
		main.cameraX = (float) x;
		main.cameraY = (float) y;
		main.cameraZ = (float) z;
		clientHeight = height;
	}

	/** As another plugin has it: a matrix by columns with the camera's place in it, and the height of the scene in the interface. */
	void camera(float[] all, float[] at, int height)
	{
		final float[] matrix = main.matrix;
		for (int c = 0; c < 3; c++)
		{
			matrix[c * 4] = all[c * 4];
			matrix[c * 4 + 1] = all[c * 4 + 1];
			matrix[c * 4 + 2] = all[c * 4 + 2];
			matrix[c * 4 + 3] = all[c * 4 + 3];
		}
		// How deep the camera's own place is
		matrix[14] = all[14] + all[2] * at[0] + all[6] * at[1] + all[10] * at[2];
		main.cameraX = at[0];
		main.cameraY = at[1];
		main.cameraZ = at[2];
		clientHeight = height;
	}

	/** Pixels of the interface from one side of the picture to the other, by the camera. */
	int across(int zoom, int row)
	{
		final double a = main.matrix[row], b = main.matrix[4 + row], c = main.matrix[8 + row];
		return (int) Math.round(2 * zoom / Math.sqrt(a * a + b * b + c * c));
	}

	/** The GPU plugin's settings: tiles, tiles, chunks. */
	void fog(int distance, int depth, int expandedChunks)
	{
		fogDistance = distance * 128;
		fogDepth = depth * 128;
		fogEdge = expandedChunks;
	}

	/** Marks fade out over the last tile. In local units. */
	void reach(float x, float y, float distance)
	{
		reachX = x;
		reachY = y;
		reachFar = distance;
	}

	void draw(Part part)
	{
		if (part.marks() == 0)
		{
			return;
		}
		final int before = begin();
		marks(water && part == main ? 1 : 0, part);
		part.draw();
		if (water)
		{
			glBindTexture(GL_TEXTURE_2D, 0);
			glActiveTexture(unit);
		}
		end(before);
	}

	private int unit;

	/** Part: see marks.vert. */
	private void marks(int part, Part of)
	{
		marks.use(of);
		if (water)
		{
			unit = glGetInteger(GL_ACTIVE_TEXTURE);
			glActiveTexture(GL_TEXTURE0 + UNIT);
			glBindTexture(GL_TEXTURE_2D, waterTexture);
			glUniform1i(uFirst, waterFirst);
			glUniform1i(uPart, part);
		}
	}

	/** Draws water-surface marks, outlines/hulls, and labels in a single GL state bracket. */
	void ending(List<Part> parts, Outlines from, Letters letters, Icons pictures, float size)
	{
		above.upload(from.above.finished(), from.above.count(), GL_STREAM_DRAW);
		final boolean doWater = water && main.marks() > 0;
		final boolean doOutlines = from.count() > 0 || above.count > 0;
		int labelCount = 0, signCount = from.signs.count();
		for (int i = 0; i < parts.size(); i++)
		{
			labelCount += parts.get(i).labels();
			signCount += parts.get(i).signs();
		}
		if (!doWater && !doOutlines && labelCount == 0 && signCount == 0)
		{
			return;
		}
		final int before = begin();
		try
		{
			if (doWater)
			{
				final int test = glGetInteger(GL_DEPTH_FUNC);
				final boolean write = glGetBoolean(GL_DEPTH_WRITEMASK);
				glEnable(GL_DEPTH_TEST);
				glDepthFunc(GL_GEQUAL);
				glDepthMask(false);
				marks(2, main);
				main.draw();
				glBindTexture(GL_TEXTURE_2D, 0);
				glActiveTexture(unit);
				glDepthMask(write);
				glDepthFunc(test);
				glDisable(GL_DEPTH_TEST);
			}
			if (doOutlines)
			{
				if (above.count > 0)
				{
					// Around the player's reach, marks fade out. Characters do not
					final float far = reachFar;
					reachFar = 1e6f;
					marks(0, main);
					reachFar = far;
					above.draw(6, GL_TRIANGLES);
					if (water)
					{
						glBindTexture(GL_TEXTURE_2D, 0);
						glActiveTexture(unit);
					}
				}
				if (from.count() > 0)
				{
					if (outlines == null)
					{
						outlines = new OutlineRenderer(this);
					}
					outlines.draw(from, viewport);
				}
			}
			if (signCount > 0)
			{
				signs(parts, from.signs, pictures, size);
			}
			if (labelCount > 0)
			{
				final int prevUnit = glGetInteger(GL_ACTIVE_TEXTURE);
				glActiveTexture(GL_TEXTURE0 + UNIT);
				glBindTexture(GL_TEXTURE_2D, texture);
				send(letters);
				final float scale = (float) viewport[3] / clientHeight * size;
				for (int i = 0; i < parts.size(); i++)
				{
					final Part part = parts.get(i);
					if (part.labels() > 0)
					{
						words.use(part);
						glUniform2f(uSize, Letters.WIDTH, textureHeight);
						glUniform1f(uScale, scale);
						part.stillLabels.draw(4, GL_TRIANGLE_STRIP);
						part.movingLabels.draw(4, GL_TRIANGLE_STRIP);
					}
				}
				glBindTexture(GL_TEXTURE_2D, 0);
				glActiveTexture(prevUnit);
			}
		}
		finally
		{
			end(before);
		}
	}

	private void signs(List<Part> parts, Signs above, Icons pictures, float size)
	{
		if (signs == null)
		{
			signs = new Program("labels", "signs");
			uSignSize = signs.uniform("size");
			uSignScale = signs.uniform("scale");
			glUseProgram(signs.id);
			glUniform1i(signs.uniform("letters"), UNIT);
			signsAbove = labelBatch();
			icons = glGenTextures();
		}
		signsAbove.upload(above.finished(), above.count(), GL_STREAM_DRAW);
		final int prevUnit = glGetInteger(GL_ACTIVE_TEXTURE);
		glActiveTexture(GL_TEXTURE0 + UNIT);
		glBindTexture(GL_TEXTURE_2D, icons);
		// Always asked: that makes it no longer new
		final boolean fresh = pictures.fresh() | inIcons != pictures;
		if (fresh && pictures.pixels() != null)
		{
			inIcons = pictures;
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
			glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, Icons.SIDE, Icons.SIDE, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, pictures.pixels());
		}
		for (int i = 0; i < parts.size(); i++)
		{
			final Part part = parts.get(i);
			if (part.signs() > 0)
			{
				use(signs, part, size);
				part.stillSigns.draw(4, GL_TRIANGLE_STRIP);
				part.movingSigns.draw(4, GL_TRIANGLE_STRIP);
			}
		}
		if (signsAbove.count > 0)
		{
			// Around the player's reach, marks fade out. Characters do not
			final float far = reachFar;
			reachFar = 1e6f;
			use(signs, main, size);
			reachFar = far;
			signsAbove.draw(4, GL_TRIANGLE_STRIP);
		}
		glBindTexture(GL_TEXTURE_2D, 0);
		glActiveTexture(prevUnit);
	}

	private void use(Program signs, Part part, float size)
	{
		signs.use(part);
		glUniform2f(uSignSize, Icons.SIDE, Icons.SIDE);
		glUniform1f(uSignScale, (float) viewport[3] / clientHeight * size);
	}

	private int begin()
	{
		glGetIntegerv(GL_VIEWPORT, viewport);
		glDisable(GL_DEPTH_TEST);
		glDisable(GL_CULL_FACE);
		return glGetInteger(GL_CURRENT_PROGRAM);
	}

	private void end(int program)
	{
		glEnable(GL_CULL_FACE);
		glEnable(GL_DEPTH_TEST);
		glUseProgram(program);
	}

	float[] matrix()
	{
		return main.matrix;
	}

	private void send(Letters letters)
	{
		if (inTexture != letters || textureHeight != letters.height())
		{
			inTexture = letters;
			textureHeight = letters.height();
			letters.fresh();
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
			glTexImage2D(GL_TEXTURE_2D, 0, GL_RG8, Letters.WIDTH, textureHeight, 0, GL_RG, GL_UNSIGNED_BYTE, letters.rows(0, textureHeight));
			return;
		}
		final int[] rows = letters.fresh();
		if (rows != null)
		{
			glTexSubImage2D(GL_TEXTURE_2D, 0, 0, rows[0], Letters.WIDTH, rows[1] - rows[0], GL_RG, GL_UNSIGNED_BYTE, letters.rows(rows[0], rows[1]));
		}
	}

	void free()
	{
		glDeleteProgram(marks.id);
		glDeleteProgram(words.id);
		glDeleteTextures(texture);
		glDeleteTextures(waterTexture);
		main.free();
		above.free();
		if (signs != null)
		{
			glDeleteProgram(signs.id);
			glDeleteTextures(icons);
			signsAbove.free();
		}
		if (outlines != null)
		{
			outlines.free();
		}
	}
}
