package com.rescanta.perf;

import com.google.common.collect.Multimap;
import com.rescanta.gpumarkers.SceneHook;
import java.awt.Graphics;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.GameState;
import net.runelite.api.GraphicsObject;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Projectile;
import net.runelite.api.Renderable;
import net.runelite.api.Scene;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.BeforeRender;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.groundmarkers.GroundMarkerPlugin;
import net.runelite.client.ui.DrawManager;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Saves what the graphics card gets, to play it back without the game (scene-replay): the camera of every
 * frame, each map once, and every few seconds a whole frame with characters and pictures of its stages.
 * Costs a hitch every few seconds: not for comparing performance.
 */
@Slf4j
@PluginDescriptor(
	name = "Scene Recorder",
	description = "Saves the 3D scene to ~/.local/share/osrs-perf/scenes, for work on the GPU markers. Stutters every few seconds",
	enabledByDefault = false
)
public class SceneRecorderPlugin extends Plugin implements SceneHook.Listener, SceneHook.Tap
{
	private static final long SHOT_EVERY = 4_000_000_000L, SHOT_EVERY_STILL = 30_000_000_000L;
	private static final int MAX_SHOTS = 250;

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private DrawManager drawManager;

	@Inject
	private PluginManager pluginManager;

	@Inject
	private SceneHook hook;

	private ExecutorService writer;
	private Path dir;
	private DataOutputStream camera;
	private ByteBuffer frames;

	private int scenes, shots, frame;
	private long sceneAt;
	private boolean texturesSaved;
	private long lastShot;
	private float[] lastShotCamera = new float[5];

	/** The frame being saved, or null. */
	private Shot shot;
	private Boats boats;
	private long started;
	private boolean warned;
	private int resolveFbo, resolveBuffer, resolveWidth, resolveHeight;

	private static final class Shot
	{
		private Path dir;
		private final StringBuilder calls = new StringBuilder(), meta = new StringBuilder(), entities = new StringBuilder();
		private String run;
		private int count;
		private long runStart, start;
		private final AtomicInteger dynamic = new AtomicInteger();
		private final List<int[]> zones = new ArrayList<>();
		private final List<Object[]> temp = new ArrayList<>();
		private int before;
	}

	@Override
	protected void startUp() throws IOException
	{
		dir = Files.createDirectories(Paths.get(System.getProperty("scenes.dir", Paths.get(System.getProperty("user.home"),
			".local/share/osrs-perf/scenes").toString())).resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"))));
		writer = Executors.newSingleThreadExecutor(r ->
		{
			final Thread t = new Thread(r, "Scene writer");
			t.setDaemon(true);
			return t;
		});
		camera = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(dir.resolve("camera.bin"))));
		scenes = shots = frame = 0;
		lastShot = 0;
		texturesSaved = false;
		shot = null;
		boats = new Boats(client, dir, this::write);
		started = System.nanoTime();
		warned = false;
		clientThread.invoke(() ->
		{
			frames = ByteBuffer.allocate(256 * 96);
			sceneAt = System.nanoTime();
			hook.add(this);
			hook.setTap(this);
			log.info("Recording the scene to {}", dir);
		});
	}

	@Override
	protected void shutDown()
	{
		clientThread.invoke(() ->
		{
			hook.setTap(null);
			hook.remove(this);
			if (resolveFbo != 0 && hook.gpu() != null)
			{
				glDeleteFramebuffers(resolveFbo);
				glDeleteRenderbuffers(resolveBuffer);
				resolveFbo = 0;
			}
			flush();
			boats.flush();
			final ExecutorService w = writer;
			final DataOutputStream c = camera;
			w.execute(() ->
			{
				try
				{
					c.close();
				}
				catch (IOException e)
				{
					log.warn("closing", e);
				}
			});
			w.shutdown();
			try
			{
				w.awaitTermination(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException e)
			{
				Thread.currentThread().interrupt();
			}
			log.info("Stopped recording the scene: {} frames, {} maps, {} pictures, {} boats in {}", frame, scenes, shots, boats.maps(), dir);
			say(frame + " frames and " + shots + " pictures saved" + (boats.maps() > 0 ? ", " + boats.maps() + " boats" : ""));
		});
	}

	@Subscribe
	public void onBeforeRender(BeforeRender event)
	{
		hook.check();
		// Once it recorded nothing for minutes, and nobody noticed
		if (frame == 0 && !warned && client.getGameState() == GameState.LOGGED_IN && System.nanoTime() - started > 5_000_000_000L)
		{
			warned = true;
			log.warn("Nothing is being recorded: not in front of the GPU plugin but {}", client.getDrawCallbacks());
			say("nothing is being recorded. It needs RuneLite's own GPU plugin");
		}
	}

	/** Only this client shows it. */
	private void say(String text)
	{
		if (client.getGameState() == GameState.LOGGED_IN)
		{
			client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "Scene Recorder: " + text + ".", null);
		}
	}

	@Override
	public void newContext()
	{
		resolveFbo = 0;
		texturesSaved = false;
	}

	@Override
	public void sceneSwapped(Scene scene)
	{
		if (scene.getWorldViewId() == WorldView.TOPLEVEL)
		{
			// Doors and the like change it for a moment
			sceneAt = System.nanoTime() + 300_000_000L;
		}
	}

	@Override
	public void sceneStarted(Scene scene, float cameraX, float cameraY, float cameraZ, float pitch, float yaw, int minLevel, int level, int maxLevel)
	{
		final long now = System.nanoTime();
		if (sceneAt != 0 && now >= sceneAt)
		{
			sceneAt = 0;
			saveScene(scene);
		}

		final Player player = client.getLocalPlayer();
		final LocalPoint at = player == null ? null : player.getLocalLocation();
		final boolean stretched = client.isStretchedEnabled();
		final int before = frames.position();
		frames.putLong(System.currentTimeMillis() * 1000 + now / 1000 % 1000)
			.putInt(scenes - 1)
			.putFloat(cameraX).putFloat(cameraY).putFloat(cameraZ).putFloat(pitch).putFloat(yaw)
			.putInt(client.getScale())
			.putInt(client.getViewportWidth()).putInt(client.getViewportHeight())
			.putInt(client.getViewportXOffset()).putInt(client.getViewportYOffset())
			.putInt(client.getCanvasWidth()).putInt(client.getCanvasHeight())
			.putInt(stretched ? client.getStretchedDimensions().width : client.getCanvasWidth())
			.putInt(stretched ? client.getStretchedDimensions().height : client.getCanvasHeight())
			.putInt(minLevel).putInt(level).putInt(maxLevel).putInt(client.getTopLevelWorldView().getPlane())
			.putInt(at == null ? -1 : at.getX()).putInt(at == null ? -1 : at.getY());
		frames.position(before + 96);
		frame++;
		if (!frames.hasRemaining())
		{
			flush();
		}

		final float[] here = {cameraX, cameraY, cameraZ, pitch, yaw};
		if (scenes > 0 && shots < MAX_SHOTS && now - lastShot > (java.util.Arrays.equals(here, lastShotCamera) ? SHOT_EVERY_STILL : SHOT_EVERY))
		{
			lastShot = now;
			lastShotCamera = here;
			shot = new Shot();
			shot.dir = dir.resolve(String.format("shot-%03d", ++shots));
			shot.start = shot.runStart = now;
			shot.meta.append("frame ").append(frame - 1).append("\nscene ").append(scenes - 1).append('\n');
			saveUniforms(shot);
			if (!texturesSaved)
			{
				saveTextures();
			}
		}
	}

	private void flush()
	{
		final byte[] bytes = java.util.Arrays.copyOf(frames.array(), frames.position());
		frames.clear();
		final DataOutputStream c = camera;
		write(() -> c.write(bytes));
	}

	interface Write
	{
		void run() throws IOException;
	}

	private void write(Write w)
	{
		writer.execute(() ->
		{
			try
			{
				w.run();
			}
			catch (IOException e)
			{
				log.warn("writing the scene", e);
			}
		});
	}

	// ---- the calls of a frame

	@Override
	public void call(String name, Scene scene, int id, GameObject object, boolean after)
	{
		final Shot s = shot;
		if (scene != null && scene.getWorldViewId() != WorldView.TOPLEVEL && !name.equals("dynamic"))
		{
			boats.call(hook.gpu(), name, scene, id, object == null ? null : describe(object.getRenderable()), object, after, frame - 1, s == null ? null : s.dir, this::tempPosition);
		}
		if (s == null)
		{
			return;
		}
		if (name.equals("dynamic"))
		{
			if (!after)
			{
				s.dynamic.incrementAndGet();
			}
			return;
		}
		if (!after)
		{
			final String key = name + (scene == null ? "" : "(" + scene.getWorldViewId() + (name.equals("pass") ? "," + id : "") + ")");
			final long now = System.nanoTime();
			if (!key.equals(s.run))
			{
				endRun(s, now);
				s.run = key;
				s.runStart = now;
			}
			s.count++;
		}

		final boolean main = scene != null && scene.getWorldViewId() == WorldView.TOPLEVEL;
		if (name.equals("zone") && after && main)
		{
			zone(s, id >> 8, id & 0xFF);
		}
		else if (name.equals("temp") && main)
		{
			final int at = tempPosition();
			if (!after)
			{
				s.before = at;
			}
			else if (at > s.before)
			{
				s.entities.append(s.before).append(' ').append(at).append(' ').append(object.getX()).append(' ').append(object.getY())
					.append(' ').append(object.getPlane()).append(' ').append(describe(object.getRenderable())).append('\n');
			}
		}
		else if (name.equals("pass") && id == 0 && main && !after)
		{
			grab(s, "a-scenery");
			tempRanges(s);
		}
		else if (name.equals("pass") && id == 0 && main)
		{
			tempData(s);
			grab(s, "b-characters");
		}
		else if (name.equals("end") && main && !after)
		{
			grab(s, "c-all");
			endRun(s, System.nanoTime());
			boats.finish(s.dir);
			finish(s);
			shot = null;
		}
	}

	private static void endRun(Shot s, long now)
	{
		if (s.run != null)
		{
			s.calls.append(String.format("%7.0f us  %6.0f us  %s x%d   objects so far %d%n", (s.runStart - s.start) / 1e3, (now - s.runStart) / 1e3, s.run, s.count, s.dynamic.get()));
		}
		s.count = 0;
	}

	private String describe(Renderable r)
	{
		if (r instanceof NPC)
		{
			final NPC n = (NPC) r;
			return "npc " + n.getId() + " " + n.getIndex() + " " + (n.getComposition() == null ? 1 : n.getComposition().getSize()) + " " + n.getName();
		}
		if (r instanceof Player)
		{
			return r == client.getLocalPlayer() ? "self" : "player";
		}
		if (r instanceof GraphicsObject)
		{
			return "graphics " + ((GraphicsObject) r).getId();
		}
		if (r instanceof Projectile)
		{
			return "projectile " + ((Projectile) r).getId();
		}
		return "other " + (r == null ? null : r.getClass().getSimpleName());
	}

	/** In ints, over all buffers of the client thread. */
	private int tempPosition()
	{
		int sum = 0;
		final Object[] threads = GpuInside.get(hook.gpu(), "rts");
		for (Object vao : GpuInside.<List<?>>get(GpuInside.get(threads[0], "vaoO"), "vaos"))
		{
			final IntBuffer b = GpuInside.get(GpuInside.get(vao, "vbo"), "vb");
			sum += b == null ? 0 : b.position();
		}
		return sum;
	}

	private void zone(Shot s, int x, int z)
	{
		final int[] row = drawn(GpuInside.get(hook.gpu(), "root"), x, z);
		if (row != null)
		{
			s.zones.add(row);
		}
	}

	/** Which parts of a zone's vertices were just drawn: x, z, then start and length of each. */
	static int[] drawn(Object context, int x, int z)
	{
		final Object[][] zones = GpuInside.get(context, "zones");
		final Object zone = zones[x][z];
		if (!GpuInside.<Boolean>get(zone, "initialized"))
		{
			return null;
		}
		final IntBuffer off = GpuInside.get(zone.getClass(), "drawOff"), len = GpuInside.get(zone.getClass(), "drawEnd");
		final int n = off.limit();
		final int[] row = new int[2 + 2 * n];
		row[0] = x;
		row[1] = z;
		for (int i = 0; i < n; i++)
		{
			row[2 + 2 * i] = off.get(i);
			row[3 + 2 * i] = len.get(i);
		}
		return row;
	}

	private void tempRanges(Shot s)
	{
		final Object[] threads = GpuInside.get(hook.gpu(), "rts");
		for (int i = 0; i < threads.length; i++)
		{
			for (Object vao : GpuInside.<List<?>>get(GpuInside.get(threads[i], "vaoO"), "vaos"))
			{
				final Object vbo = GpuInside.get(vao, "vbo");
				final IntBuffer b = GpuInside.get(vbo, "vb");
				final int off = GpuInside.get(vao, "off");
				if (b == null || off == 0)
				{
					continue;
				}
				final Object[] ranges = GpuInside.get(vao, "ranges");
				final float[] rows = new float[off * 22];
				for (int r = 0; r < off; r++)
				{
					rows[r * 22] = GpuInside.<Integer>get(ranges[r], "endpos");
					System.arraycopy(GpuInside.<float[]>get(ranges[r], "projection"), 0, rows, r * 22 + 1, 16);
					rows[r * 22 + 17] = GpuInside.<Byte>get(ranges[r], "h");
					rows[r * 22 + 18] = GpuInside.<Byte>get(ranges[r], "s");
					rows[r * 22 + 19] = GpuInside.<Byte>get(ranges[r], "l");
					rows[r * 22 + 20] = GpuInside.<Byte>get(ranges[r], "a");
					rows[r * 22 + 21] = GpuInside.<Byte>get(ranges[r], "renderMethod");
				}
				s.temp.add(new Object[]{i, GpuInside.<Integer>get(vbo, "bufId"), b.position(), rows, null});
			}
		}
	}

	private void tempData(Shot s)
	{
		for (Object[] t : s.temp)
		{
			t[4] = buffer((Integer) t[1], (Integer) t[2]);
		}
	}

	static int[] buffer(int id, int ints)
	{
		final int[] data = new int[ints];
		glBindBuffer(GL_ARRAY_BUFFER, id);
		glGetBufferSubData(GL_ARRAY_BUFFER, 0, data);
		glBindBuffer(GL_ARRAY_BUFFER, 0);
		return data;
	}

	private void finish(Shot s)
	{
		drawManager.requestNextFrameListener(image -> write(() -> ImageIO.write(rgb(image), "png", s.dir.resolve("d-screen.png").toFile())));
		s.meta.append("objects ").append(s.dynamic.get()).append('\n');
		write(() ->
		{
			Files.createDirectories(s.dir);
			Files.writeString(s.dir.resolve("calls.txt"), s.calls);
			Files.writeString(s.dir.resolve("meta.txt"), s.meta);
			Files.writeString(s.dir.resolve("entities.txt"), s.entities);
			try (DataOutputStream o = open(s.dir.resolve("frame.bin")))
			{
				o.writeInt(s.zones.size());
				for (int[] z : s.zones)
				{
					ints(o, z);
				}
				o.writeInt(s.temp.size());
				for (Object[] t : s.temp)
				{
					o.writeInt((Integer) t[0]);
					final float[] rows = (float[]) t[3];
					o.writeInt(rows.length);
					for (float f : rows)
					{
						o.writeFloat(f);
					}
					ints(o, (int[]) t[4]);
				}
			}
		});
	}

	private static BufferedImage rgb(Image image)
	{
		final BufferedImage b = new BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_RGB);
		final Graphics g = b.getGraphics();
		g.drawImage(image, 0, 0, null);
		g.dispose();
		return b;
	}

	static DataOutputStream open(Path p) throws IOException
	{
		return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(p), 1 << 16));
	}

	static void ints(DataOutputStream o, int[] data) throws IOException
	{
		o.writeInt(data.length);
		final ByteBuffer b = ByteBuffer.allocate(data.length * 4);
		b.asIntBuffer().put(data);
		o.write(b.array());
	}

	/** The picture so far, without the antialiasing's extra samples. */
	private void grab(Shot s, String name)
	{
		final int target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), source = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
		final int type = glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
		final int attachment = glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
		final int prevRb = glGetInteger(GL_RENDERBUFFER_BINDING);
		final int width, height, samples;
		if (type == GL_TEXTURE)
		{
			final int prevTex = glGetInteger(GL_TEXTURE_BINDING_2D);
			glBindTexture(GL_TEXTURE_2D, attachment);
			width = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH);
			height = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT);
			samples = 0;
			glBindTexture(GL_TEXTURE_2D, prevTex);
		}
		else
		{
			glBindRenderbuffer(GL_RENDERBUFFER, attachment);
			width = glGetRenderbufferParameteri(GL_RENDERBUFFER, GL_RENDERBUFFER_WIDTH);
			height = glGetRenderbufferParameteri(GL_RENDERBUFFER, GL_RENDERBUFFER_HEIGHT);
			samples = glGetRenderbufferParameteri(GL_RENDERBUFFER, GL_RENDERBUFFER_SAMPLES);
		}
		if (name.startsWith("a"))
		{
			s.meta.append("picture ").append(width).append(' ').append(height).append(' ').append(samples).append('\n');
		}
		if (resolveFbo == 0 || width != resolveWidth || height != resolveHeight)
		{
			if (resolveFbo == 0)
			{
				resolveFbo = glGenFramebuffers();
				resolveBuffer = glGenRenderbuffers();
			}
			resolveWidth = width;
			resolveHeight = height;
			glBindRenderbuffer(GL_RENDERBUFFER, resolveBuffer);
			glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8, width, height);
			glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFbo);
			glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, resolveBuffer);
		}
		glBindRenderbuffer(GL_RENDERBUFFER, prevRb);
		glBindFramebuffer(GL_READ_FRAMEBUFFER, target);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFbo);
		glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
		glBindFramebuffer(GL_READ_FRAMEBUFFER, resolveFbo);
		final int[] pixels = new int[width * height];
		glReadPixels(0, 0, width, height, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
		glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
		write(() ->
		{
			final BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
			for (int y = 0; y < height; y++)
			{
				image.setRGB(0, height - 1 - y, width, 1, pixels, y * width, width);
			}
			Files.createDirectories(s.dir);
			ImageIO.write(image, "png", s.dir.resolve(name + ".png").toFile());
		});
	}

	private static void saveUniforms(Shot s)
	{
		final int program = glGetInteger(GL_CURRENT_PROGRAM), n = glGetProgrami(program, GL_ACTIVE_UNIFORMS);
		final IntBuffer size = BufferUtils.createIntBuffer(1), type = BufferUtils.createIntBuffer(1);
		final float[] f = new float[16];
		final int[] v = new int[4], view = new int[4];
		glGetIntegerv(GL_VIEWPORT, view);
		s.meta.append("viewport ").append(view[0]).append(' ').append(view[1]).append(' ').append(view[2]).append(' ').append(view[3]).append('\n');
		for (int i = 0; i < n; i++)
		{
			final String name = glGetActiveUniform(program, i, size, type);
			final int at = glGetUniformLocation(program, name), count = size.get(0), kind = type.get(0);
			if (at < 0)
			{
				continue;
			}
			s.meta.append("uniform ").append(name.replace("[0]", ""));
			final boolean whole = kind == GL_INT || kind == GL_INT_VEC3 || kind == GL_INT_VEC4 || kind == GL_SAMPLER_2D_ARRAY;
			final int parts = kind == GL_FLOAT_MAT4 ? 16 : kind == GL_FLOAT_VEC4 || kind == GL_INT_VEC4 ? 4 : kind == GL_INT_VEC3 ? 3 : kind == GL_FLOAT_VEC2 ? 2 : 1;
			for (int e = 0; e < count; e++)
			{
				if (whole)
				{
					glGetUniformiv(program, at + e, v);
				}
				else
				{
					glGetUniformfv(program, at + e, f);
				}
				for (int p = 0; p < parts; p++)
				{
					s.meta.append(' ').append(whole ? (Object) v[p] : (Object) f[p]);
				}
			}
			s.meta.append('\n');
		}
	}

	private void saveTextures()
	{
		final int id = GpuInside.<Integer>get(hook.gpu(), "textureArrayId");
		if (id <= 0)
		{
			return;
		}
		texturesSaved = true;
		final int prev = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY);
		glBindTexture(GL_TEXTURE_2D_ARRAY, id);
		final int layers = glGetTexLevelParameteri(GL_TEXTURE_2D_ARRAY, 0, GL_TEXTURE_DEPTH), width = glGetTexLevelParameteri(GL_TEXTURE_2D_ARRAY, 0, GL_TEXTURE_WIDTH);
		final int filter = glGetTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER);
		final ByteBuffer pixels = BufferUtils.createByteBuffer(layers * width * width * 4);
		glGetTexImage(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
		glBindTexture(GL_TEXTURE_2D_ARRAY, prev);
		final byte[] bytes = new byte[pixels.remaining()];
		pixels.get(bytes);
		write(() ->
		{
			try (DataOutputStream o = open(dir.resolve("textures.bin")))
			{
				o.writeInt(width);
				o.writeInt(layers);
				o.writeInt(filter);
				o.write(bytes);
			}
		});
	}

	// ---- a map

	private void saveScene(Scene scene)
	{
		final int number = scenes++;
		final Object[][] zones = GpuInside.get(GpuInside.get(hook.gpu(), "root"), "zones");
		final List<int[]> rows = new ArrayList<>(), data = new ArrayList<>();
		final long total = zones(zones, rows, data);

		final WorldView wv = client.getTopLevelWorldView();
		final int[][][] heights = deep(scene.getTileHeights());
		final byte[][][] settings = deep(scene.getExtendedTileSettings());
		final int[][][] templates = scene.isInstance() ? deep(scene.getInstanceTemplateChunks()) : null;
		final String meta = "base " + scene.getBaseX() + " " + scene.getBaseY() + "\ninstance " + scene.isInstance() + "\nplane " + wv.getPlane()
			+ "\nregions " + java.util.Arrays.toString(scene.getMapRegions()) + "\n";
		final String marks = marks(wv);
		final long bytes = total;
		write(() ->
		{
			final Path at = Files.createDirectories(dir.resolve(String.format("map-%03d", number)));
			Files.writeString(at.resolve("meta.txt"), meta);
			Files.write(at.resolve("marks.txt"), marks.getBytes(StandardCharsets.UTF_8));
			ground(at.resolve("ground.bin"), heights, settings, templates);
			zones(at.resolve("zones.bin"), rows, data);
			log.info("Saved map {}: {} zones, {} MB", number, rows.size(), bytes >> 20);
		});
	}

	/** Copies the solid vertices of a map from the graphics card. Returns their bytes. */
	static long zones(Object[][] zones, List<int[]> rows, List<int[]> data)
	{
		long total = 0;
		for (int x = 0; x < zones.length; x++)
		{
			for (int z = 0; z < zones[x].length; z++)
			{
				final Object zone = zones[x][z], vbo = GpuInside.get(zone, "vboO");
				if (!GpuInside.<Boolean>get(zone, "initialized") || vbo == null)
				{
					continue;
				}
				final int[] levels = GpuInside.get(zone, "levelOffsets");
				final int[][] ids = GpuInside.get(zone, "rids"), from = GpuInside.get(zone, "roofStart"), to = GpuInside.get(zone, "roofEnd");
				final List<Integer> row = new ArrayList<>(List.of(x, z, levels[0], levels[1], levels[2], levels[3]));
				for (int l = 0; l < 4; l++)
				{
					row.add(ids[l].length);
					for (int i = 0; i < ids[l].length; i++)
					{
						row.add(ids[l][i]);
						row.add(from[l][i]);
						row.add(to[l][i]);
					}
				}
				rows.add(row.stream().mapToInt(i -> i).toArray());
				final int[] vertices = buffer(GpuInside.<Integer>get(vbo, "bufId"), GpuInside.<Integer>get(vbo, "len"));
				data.add(vertices);
				total += vertices.length * 4L;
			}
		}
		return total;
	}

	static void ground(Path to, int[][][] heights, byte[][][] settings, int[][][] templates) throws IOException
	{
		try (DataOutputStream o = open(to))
		{
			o.writeInt(heights.length);
			o.writeInt(heights[0].length);
			o.writeInt(heights[0][0].length);
			for (int[][] a : heights)
			{
				for (int[] b : a)
				{
					ints(o, b);
				}
			}
			o.writeInt(settings.length);
			o.writeInt(settings[0].length);
			o.writeInt(settings[0][0].length);
			for (byte[][] a : settings)
			{
				for (byte[] b : a)
				{
					o.write(b);
				}
			}
			o.writeBoolean(templates != null);
			if (templates != null)
			{
				for (int[][] a : templates)
				{
					for (int[] b : a)
					{
						ints(o, b);
					}
				}
			}
		}
	}

	static void zones(Path to, List<int[]> rows, List<int[]> data) throws IOException
	{
		try (DataOutputStream o = open(to))
		{
			o.writeInt(rows.size());
			for (int i = 0; i < rows.size(); i++)
			{
				ints(o, rows.get(i));
				ints(o, data.get(i));
			}
		}
	}

	static int[][][] deep(int[][][] a)
	{
		final int[][][] c = new int[a.length][][];
		for (int i = 0; i < a.length; i++)
		{
			c[i] = new int[a[i].length][];
			for (int j = 0; j < a[i].length; j++)
			{
				c[i][j] = a[i][j].clone();
			}
		}
		return c;
	}

	static byte[][][] deep(byte[][][] a)
	{
		final byte[][][] c = new byte[a.length][][];
		for (int i = 0; i < a.length; i++)
		{
			c[i] = new byte[a[i].length][];
			for (int j = 0; j < a[i].length; j++)
			{
				c[i][j] = a[i][j].clone();
			}
		}
		return c;
	}

	/** The tiles of Ground Markers: tile in the scene, plane, colour, label. */
	private String marks(WorldView wv)
	{
		final StringBuilder s = new StringBuilder();
		try
		{
			for (Plugin p : pluginManager.getPlugins())
			{
				if (!(p instanceof GroundMarkerPlugin))
				{
					continue;
				}
				final Method m = GroundMarkerPlugin.class.getDeclaredMethod("getPoints");
				m.setAccessible(true);
				for (Map.Entry<?, ?> e : ((Multimap<?, ?>) m.invoke(p)).entries())
				{
					final WorldPoint w = (WorldPoint) GpuInside.call(e.getValue(), "getWorldPoint");
					final java.awt.Color c = (java.awt.Color) GpuInside.call(e.getValue(), "getColor");
					final LocalPoint l = e.getKey() == wv ? LocalPoint.fromWorld(wv, w) : null;
					if (l != null)
					{
						s.append(l.getSceneX()).append(' ').append(l.getSceneY()).append(' ').append(w.getPlane()).append(' ')
							.append(c == null ? 0 : c.getRGB()).append(' ').append(GpuInside.call(e.getValue(), "getLabel")).append('\n');
					}
				}
			}
		}
		catch (ReflectiveOperationException e)
		{
			log.warn("reading the marked tiles", e);
		}
		return s.toString();
	}

	@Override
	public void failed(Throwable t)
	{
		hook.setTap(null);
	}

	static
	{
		assert ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
	}
}
