package com.rescanta.gpumarkers;

import static org.lwjgl.opengl.GL33C.*;

/** Draws the characters to be outlined into a mask, two bits each, and lines around what is in it. */
final class OutlineRenderer
{
	/** Every card that runs the GPU plugin has 4; the shader takes 8 at most. */
	private static final int SAMPLES = Math.min(8, glGetInteger(GL_MAX_INTEGER_SAMPLES));

	private final MarkRenderer.Program mask, lines;
	private final int uMask, uSamples, uPlaces, uLow, uHigh, uColors, uFills, uLooks;
	private final int vao = glGenVertexArrays(), empty = glGenVertexArrays();
	private final int corners = glGenBuffers(), triangles = glGenBuffers();
	private final int framebuffer = glGenFramebuffers();
	private int texture, width, height;
	private final float[] places = new float[SAMPLES * 2];

	OutlineRenderer(MarkRenderer from)
	{
		mask = from.new Program("mask");
		lines = from.new Program("outline");
		uMask = lines.uniform("mask");
		uSamples = lines.uniform("samples");
		uPlaces = lines.uniform("places");
		uLow = lines.uniform("low");
		uHigh = lines.uniform("high");
		uColors = lines.uniform("colors");
		uFills = lines.uniform("fills");
		uLooks = lines.uniform("looks");

		glBindVertexArray(vao);
		glBindBuffer(GL_ARRAY_BUFFER, corners);
		glEnableVertexAttribArray(0);
		glVertexAttribPointer(0, 3, GL_FLOAT, false, 16, 0);
		glEnableVertexAttribArray(1);
		glVertexAttribIPointer(1, 1, GL_INT, 16, 12);
		glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, triangles);
		glBindVertexArray(0);
		glBindBuffer(GL_ARRAY_BUFFER, 0);
	}

	/** Binds the framebuffer; the texture is as large as the picture the GPU plugin draws into. */
	private void mask(int w, int h)
	{
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
		if (w == width && h == height)
		{
			return;
		}
		width = w;
		height = h;
		glDeleteTextures(texture);
		texture = glGenTextures();
		glBindTexture(GL_TEXTURE_2D_MULTISAMPLE, texture);
		glTexImage2DMultisample(GL_TEXTURE_2D_MULTISAMPLE, SAMPLES, GL_R32UI, w, h, true);
		glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D_MULTISAMPLE, texture, 0);
		final int status = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER);
		if (status != GL_FRAMEBUFFER_COMPLETE)
		{
			throw new IllegalStateException("outline mask: 0x" + Integer.toHexString(status));
		}
		final float[] place = new float[2];
		for (int i = 0; i < SAMPLES; i++)
		{
			glGetMultisamplefv(GL_SAMPLE_POSITION, i, place);
			places[i * 2] = place[0];
			places[i * 2 + 1] = place[1];
		}
	}

	/** Depth test and face culling are off. */
	void draw(Outlines from, int[] viewport)
	{
		final int target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), unit = glGetInteger(GL_ACTIVE_TEXTURE);
		glActiveTexture(GL_TEXTURE0 + MarkRenderer.UNIT);

		glBindVertexArray(vao);
		glBindBuffer(GL_ARRAY_BUFFER, corners);
		glBufferData(GL_ARRAY_BUFFER, from.corners(), GL_STREAM_DRAW);
		glBindBuffer(GL_ARRAY_BUFFER, 0);
		glBufferData(GL_ELEMENT_ARRAY_BUFFER, from.triangles(), GL_STREAM_DRAW);

		for (int first = 0; first < from.count(); first += Outlines.PASS)
		{
			final int count = Math.min(Outlines.PASS, from.count() - first);
			final int start = from.end(first), end = from.end(first + count);

			// The viewport may begin outside of the picture
			mask(viewport[2] + 2 * viewport[0], viewport[3] + 2 * viewport[1]);
			glClearBufferuiv(GL_COLOR, 0, new int[4]);
			glDisable(GL_BLEND);
			glEnable(GL_COLOR_LOGIC_OP);
			glLogicOp(GL_OR);
			mask.use();
			glBindVertexArray(vao);
			glDrawElements(GL_TRIANGLES, end - start, GL_UNSIGNED_INT, start * 4L);
			glDisable(GL_COLOR_LOGIC_OP);
			glEnable(GL_BLEND);

			glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
			glBindTexture(GL_TEXTURE_2D_MULTISAMPLE, texture);
			lines.use();
			glUniform1i(uMask, MarkRenderer.UNIT);
			glUniform1i(uSamples, SAMPLES);
			glUniform2fv(uPlaces, places);
			glUniform3fv(uLow, from.low(first, count));
			glUniform3fv(uHigh, from.high(first, count));
			glUniform4fv(uColors, from.colors(first, count));
			glUniform4fv(uFills, from.fills(first, count));
			glUniform2fv(uLooks, from.looks(first, count));
			glBindVertexArray(empty);
			glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count);
			glBindTexture(GL_TEXTURE_2D_MULTISAMPLE, 0);
		}
		glBindVertexArray(0);
		glActiveTexture(unit);
	}

	void free()
	{
		glDeleteProgram(mask.id);
		glDeleteProgram(lines.id);
		glDeleteVertexArrays(vao);
		glDeleteVertexArrays(empty);
		glDeleteBuffers(corners);
		glDeleteBuffers(triangles);
		glDeleteFramebuffers(framebuffer);
		glDeleteTextures(texture);
	}
}
