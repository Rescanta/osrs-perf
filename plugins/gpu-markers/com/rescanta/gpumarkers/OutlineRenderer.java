package com.rescanta.gpumarkers;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import static org.lwjgl.opengl.GL33C.*;

/** Draws the characters to be outlined into a mask, two bits each, and lines around what is in it. */
final class OutlineRenderer
{
	/** Every card that runs the GPU plugin has 4; the shader takes 8 at most. */
	private final int samples = Math.min(8, glGetInteger(GL_MAX_INTEGER_SAMPLES));
	private static final int[] ZERO = new int[4];
	private static final int SUMMARY_UNIT = MarkRenderer.UNIT + 1, COARSE_UNIT = MarkRenderer.UNIT + 2;

	private final MarkRenderer.Program mask, summarize, coarsen, lines;
	private final int sLow, sHigh, sMaskSize, sTargetSize, sDiv;
	private final int cLow, cHigh, cMaskSize, cTargetSize, cDiv;
	private final int uPlaces, uLow, uHigh, uColors, uFills, uLooks;
	private final int vao = glGenVertexArrays(), empty = glGenVertexArrays();
	private final int corners = glGenBuffers(), triangles = glGenBuffers();
	private final int framebuffer = glGenFramebuffers(), summaryFbo = glGenFramebuffers(), coarseFbo = glGenFramebuffers();
	private int texture, summaryTex, coarseTex, width, height, coarseWidth, coarseHeight;
	private final float[] places = new float[samples * 2];
	private final FloatBuffer uniformBuf = ByteBuffer.allocateDirect(Outlines.PASS * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

	OutlineRenderer(MarkRenderer from)
	{
		mask = from.new Program("mask");
		summarize = from.new Program("summary", "summary");
		coarsen = from.new Program("summary", "coarse");
		lines = from.new Program("outline");

		sLow = summarize.uniform("low");
		sHigh = summarize.uniform("high");
		sMaskSize = summarize.uniform("maskSize");
		sTargetSize = summarize.uniform("targetSize");
		sDiv = summarize.uniform("div");

		cLow = coarsen.uniform("low");
		cHigh = coarsen.uniform("high");
		cMaskSize = coarsen.uniform("maskSize");
		cTargetSize = coarsen.uniform("targetSize");
		cDiv = coarsen.uniform("div");

		uPlaces = lines.uniform("places");
		uLow = lines.uniform("low");
		uHigh = lines.uniform("high");
		uColors = lines.uniform("colors");
		uFills = lines.uniform("fills");
		uLooks = lines.uniform("looks");

		final int prev = glGetInteger(GL_CURRENT_PROGRAM);
		glUseProgram(summarize.id);
		glUniform1i(summarize.uniform("mask"), MarkRenderer.UNIT);
		glUniform1i(summarize.uniform("samples"), samples);
		glUniform1f(sDiv, 1f);
		glUseProgram(coarsen.id);
		glUniform1i(coarsen.uniform("summary"), SUMMARY_UNIT);
		glUniform1f(cDiv, 4f);
		glUseProgram(lines.id);
		glUniform1i(lines.uniform("mask"), MarkRenderer.UNIT);
		glUniform1i(lines.uniform("summary"), SUMMARY_UNIT);
		glUniform1i(lines.uniform("coarse"), COARSE_UNIT);
		glUniform1i(lines.uniform("samples"), samples);
		glUseProgram(prev);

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

	/** Binds the mask framebuffer; allocates mask, 1x summary and 4x4 coarse textures on size change. */
	private void mask(int w, int h)
	{
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
		if (w == width && h == height)
		{
			return;
		}
		final int cw = (w + 3) >> 2, ch = (h + 3) >> 2;

		glDeleteTextures(texture);
		texture = glGenTextures();
		glActiveTexture(GL_TEXTURE0 + MarkRenderer.UNIT);
		glBindTexture(GL_TEXTURE_2D_MULTISAMPLE, texture);
		glTexImage2DMultisample(GL_TEXTURE_2D_MULTISAMPLE, samples, GL_R32UI, w, h, true);
		glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D_MULTISAMPLE, texture, 0);
		checkFbo("outline mask");
		final float[] place = new float[2];
		for (int i = 0; i < samples; i++)
		{
			glGetMultisamplefv(GL_SAMPLE_POSITION, i, place);
			places[i * 2] = place[0];
			places[i * 2 + 1] = place[1];
		}

		glDeleteTextures(summaryTex);
		summaryTex = glGenTextures();
		glActiveTexture(GL_TEXTURE0 + SUMMARY_UNIT);
		glBindTexture(GL_TEXTURE_2D, summaryTex);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_R32UI, w, h, 0, GL_RED_INTEGER, GL_UNSIGNED_INT, 0);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, summaryFbo);
		glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, summaryTex, 0);
		checkFbo("outline summary");

		glDeleteTextures(coarseTex);
		coarseTex = glGenTextures();
		glActiveTexture(GL_TEXTURE0 + COARSE_UNIT);
		glBindTexture(GL_TEXTURE_2D, coarseTex);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_R16UI, cw, ch, 0, GL_RED_INTEGER, GL_UNSIGNED_SHORT, 0);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, coarseFbo);
		glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, coarseTex, 0);
		checkFbo("outline coarse");

		width = w;
		height = h;
		coarseWidth = cw;
		coarseHeight = ch;

		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
		final int prev = glGetInteger(GL_CURRENT_PROGRAM);
		glUseProgram(summarize.id);
		glUniform2f(sMaskSize, width, height);
		glUniform2f(sTargetSize, width, height);
		glUseProgram(coarsen.id);
		glUniform2f(cMaskSize, width, height);
		glUniform2f(cTargetSize, coarseWidth, coarseHeight);
		glUseProgram(lines.id);
		glUniform2fv(uPlaces, places);
		glUseProgram(prev);
	}

	private static void checkFbo(String name)
	{
		final int status = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER);
		if (status != GL_FRAMEBUFFER_COMPLETE)
		{
			throw new IllegalStateException(name + ": 0x" + Integer.toHexString(status));
		}
	}

	private FloatBuffer slice(float[] all, int stride, int first, int count)
	{
		uniformBuf.clear();
		uniformBuf.put(all, first * stride, count * stride).flip();
		return uniformBuf;
	}

	/** Depth test and face culling are off. */
	void draw(Outlines from, int[] viewport)
	{
		// The viewport may begin outside of the picture; skip when minimized
		final int mw = viewport[2] + 2 * viewport[0], mh = viewport[3] + 2 * viewport[1];
		if (mw <= 0 || mh <= 0)
		{
			return;
		}
		final int target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), unit = glGetInteger(GL_ACTIVE_TEXTURE);
		final boolean blend = glIsEnabled(GL_BLEND), scissor = glIsEnabled(GL_SCISSOR_TEST);
		try
		{
			glBindVertexArray(vao);
			glBindBuffer(GL_ARRAY_BUFFER, corners);
			glBufferData(GL_ARRAY_BUFFER, from.corners(), GL_STREAM_DRAW);
			glBindBuffer(GL_ARRAY_BUFFER, 0);
			glBufferData(GL_ELEMENT_ARRAY_BUFFER, from.triangles(), GL_STREAM_DRAW);

			for (int first = 0; first < from.count(); first += Outlines.PASS)
			{
				final int count = Math.min(Outlines.PASS, from.count() - first);
				final int start = from.end(first), end = from.end(first + count);

				if (scissor)
				{
					glDisable(GL_SCISSOR_TEST);
				}
				mask(mw, mh);
				glClearBufferuiv(GL_COLOR, 0, ZERO);
				glDisable(GL_BLEND);
				glEnable(GL_COLOR_LOGIC_OP);
				glLogicOp(GL_OR);
				mask.use();
				glBindVertexArray(vao);
				glDrawElements(GL_TRIANGLES, end - start, GL_UNSIGNED_INT, start * 4L);
				glLogicOp(GL_COPY);
				glDisable(GL_COLOR_LOGIC_OP);

				// 1x summary over each character's tight screen bbox (cleared outside to 0)
				glBindFramebuffer(GL_DRAW_FRAMEBUFFER, summaryFbo);
				glViewport(0, 0, width, height);
				glClearBufferuiv(GL_COLOR, 0, ZERO);
				glActiveTexture(GL_TEXTURE0 + MarkRenderer.UNIT);
				glBindTexture(GL_TEXTURE_2D_MULTISAMPLE, texture);
				summarize.use();
				glUniform3fv(sLow, slice(from.lowData(), 3, first, count));
				glUniform3fv(sHigh, slice(from.highData(), 3, first, count));
				glBindVertexArray(empty);
				glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count);

				// 4x4 coarse OR tile over each character's tight tile bbox
				glBindFramebuffer(GL_DRAW_FRAMEBUFFER, coarseFbo);
				glViewport(0, 0, coarseWidth, coarseHeight);
				glClearBufferuiv(GL_COLOR, 0, ZERO);
				glActiveTexture(GL_TEXTURE0 + SUMMARY_UNIT);
				glBindTexture(GL_TEXTURE_2D, summaryTex);
				coarsen.use();
				glUniform3fv(cLow, slice(from.lowData(), 3, first, count));
				glUniform3fv(cHigh, slice(from.highData(), 3, first, count));
				glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count);

				// Outline composite into scene framebuffer
				glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
				glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
				if (scissor)
				{
					glEnable(GL_SCISSOR_TEST);
				}
				if (blend)
				{
					glEnable(GL_BLEND);
				}
				glActiveTexture(GL_TEXTURE0 + COARSE_UNIT);
				glBindTexture(GL_TEXTURE_2D, coarseTex);
				lines.use();
				glUniform3fv(uLow, slice(from.lowData(), 3, first, count));
				glUniform3fv(uHigh, slice(from.highData(), 3, first, count));
				glUniform4fv(uColors, slice(from.colorsData(), 4, first, count));
				glUniform4fv(uFills, slice(from.fillsData(), 4, first, count));
				glUniform2fv(uLooks, slice(from.looksData(), 2, first, count));
				glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count);
				glActiveTexture(GL_TEXTURE0 + MarkRenderer.UNIT);
				glBindTexture(GL_TEXTURE_2D_MULTISAMPLE, 0);
				glActiveTexture(GL_TEXTURE0 + SUMMARY_UNIT);
				glBindTexture(GL_TEXTURE_2D, 0);
				glActiveTexture(GL_TEXTURE0 + COARSE_UNIT);
				glBindTexture(GL_TEXTURE_2D, 0);
			}
		}
		finally
		{
			glLogicOp(GL_COPY);
			glDisable(GL_COLOR_LOGIC_OP);
			if (scissor)
			{
				glEnable(GL_SCISSOR_TEST);
			}
			else
			{
				glDisable(GL_SCISSOR_TEST);
			}
			if (blend)
			{
				glEnable(GL_BLEND);
			}
			else
			{
				glDisable(GL_BLEND);
			}
			glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
			glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
			glActiveTexture(GL_TEXTURE0 + MarkRenderer.UNIT);
			glBindTexture(GL_TEXTURE_2D_MULTISAMPLE, 0);
			glActiveTexture(GL_TEXTURE0 + SUMMARY_UNIT);
			glBindTexture(GL_TEXTURE_2D, 0);
			glActiveTexture(GL_TEXTURE0 + COARSE_UNIT);
			glBindTexture(GL_TEXTURE_2D, 0);
			glBindVertexArray(0);
			glBindBuffer(GL_ARRAY_BUFFER, 0);
			glActiveTexture(unit);
		}
	}

	void free()
	{
		glDeleteProgram(mask.id);
		glDeleteProgram(summarize.id);
		glDeleteProgram(coarsen.id);
		glDeleteProgram(lines.id);
		glDeleteVertexArrays(vao);
		glDeleteVertexArrays(empty);
		glDeleteBuffers(corners);
		glDeleteBuffers(triangles);
		glDeleteFramebuffers(framebuffer);
		glDeleteFramebuffers(summaryFbo);
		glDeleteFramebuffers(coarseFbo);
		glDeleteTextures(texture);
		glDeleteTextures(summaryTex);
		glDeleteTextures(coarseTex);
	}
}
