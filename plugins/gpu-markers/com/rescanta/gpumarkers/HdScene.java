package com.rescanta.gpumarkers;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.runelite.api.Scene;
import net.runelite.api.hooks.DrawCallbacks;
import static org.lwjgl.opengl.GL33C.*;

/**
 * 117 HD. It draws nothing until the frame ends: during the frame it writes a list of commands. So that our marks land between
 * the scenery and the characters there too, this puts commands of its own into that list, which run our drawing.
 * 117 HD comes from the Plugin Hub, so everything about it is looked up by name.
 */
final class HdScene
{
	static final String RENDERER = "rs117.hd.renderer.zone.ZoneRenderer";
	private static final String LIST = "rs117.hd.utils.CommandBuffer";

	/** One command of ours: draws for a scene. */
	private final class Step
	{
		private final Object command;
		private Scene scene;

		private Step(String name, Consumer<Scene> what) throws ReflectiveOperationException
		{
			command = steps.newInstance(name, drawing(() -> what.accept(scene)));
		}
	}

	private final Object list;
	private final Constructor<?> steps;
	private final Step after;
	/** For the main map and each boat; the list keeps them until the frame ends. */
	private final List<Step> before = new ArrayList<>();
	private final Consumer<Scene> marks;
	private int used;
	private final MethodHandle add, apply;
	private final Object plugin;
	private final java.lang.reflect.Field matrix, camera, frozen;
	private final Object scenes;
	private final Method sceneNow;
	private final java.lang.reflect.Field flags, wide, first;
	private Water water;
	private Object waterOf;

	/** 117 HD's list of its tiles with water. A new one for every map. */
	static final class Water
	{
		private static final int IT_IS = 1;
		private final byte[] flags;
		private final int wide, first;

		private Water(byte[] flags, int wide, int first)
		{
			this.flags = flags;
			this.wide = wide;
			this.first = first;
		}

		boolean on(int plane, int x, int y)
		{
			x += first;
			y += first;
			final int at = x + (y + plane * (flags.length / 4 / wide)) * wide;
			return x >= 0 && y >= 0 && x < wide && y < flags.length / 4 / wide && (flags[at] & IT_IS) != 0;
		}
	}

	/** The two parts of our drawing: in front of the scenery but behind all characters, and in front of everything. */
	HdScene(DrawCallbacks renderer, Consumer<Scene> beforeCharacters, Consumer<Scene> last) throws ReflectiveOperationException
	{
		final ClassLoader hd = renderer.getClass().getClassLoader();
		final Class<?> lists = Class.forName(LIST, true, hd), state = Class.forName("rs117.hd.utils.RenderState", true, hd);
		list = field(renderer.getClass(), "sceneCmd").get(renderer);
		plugin = field(renderer.getClass(), "plugin").get(renderer);
		matrix = field(plugin.getClass(), "viewProjMatrix");
		camera = field(plugin.getClass(), "cameraPosition");
		frozen = field(plugin.getClass(), "enableFreezeFrame");
		scenes = field(renderer.getClass(), "sceneManager").get(renderer);
		sceneNow = scenes.getClass().getMethod("getSceneContext");
		sceneNow.setAccessible(true);
		flags = sceneNow.getReturnType().getField("tileFlags");
		wide = sceneNow.getReturnType().getField("sizeX");
		first = sceneNow.getReturnType().getField("sceneOffset");
		if (flags.getType() != byte[].class || wide.getType() != int.class || first.getType() != int.class)
		{
			throw new NoSuchFieldException("the water of 117 HD");
		}
		if (matrix.getType() != float[].class || camera.getType() != float[].class)
		{
			throw new NoSuchFieldException("the camera of 117 HD");
		}
		final MethodHandles.Lookup all = MethodHandles.publicLookup();
		add = all.unreflect(lists.getMethod("ExecuteSubCommandBuffer", lists)).asType(MethodType.methodType(void.class, Object.class, Object.class));
		apply = all.unreflect(state.getMethod("apply")).asType(MethodType.methodType(void.class, Object.class));
		final Method execute = lists.getMethod("execute", state);
		if (execute.getReturnType() != void.class)
		{
			throw new NoSuchMethodException("execute");
		}

		final Class<?> step = new ClassLoader(hd)
		{
			private Class<?> define(byte[] code)
			{
				return defineClass(null, code, 0, code.length);
			}
		}.define(step());
		steps = step.getConstructor(String.class, Consumer.class);
		marks = beforeCharacters;
		after = new Step("Outlines and labels", last);
	}

	private static java.lang.reflect.Field field(Class<?> c, String name) throws NoSuchFieldException
	{
		final java.lang.reflect.Field f = c.getDeclaredField(name);
		f.setAccessible(true);
		return f;
	}

	/** A new frame. */
	void start()
	{
		used = 0;
	}

	/** At this point of the frame. */
	void beforeCharacters(Scene scene) throws Throwable
	{
		// Frozen, it draws the same list again
		if (frozen.getBoolean(plugin))
		{
			return;
		}
		if (used == before.size())
		{
			before.add(new Step("Marks", marks));
		}
		final Step step = before.get(used++);
		step.scene = scene;
		add.invokeExact(list, step.command);
	}

	void last(Scene scene) throws Throwable
	{
		if (!frozen.getBoolean(plugin))
		{
			after.scene = scene;
			add.invokeExact(list, after.command);
		}
	}

	/** By columns, with the camera's place in it. */
	float[] matrix() throws IllegalAccessException
	{
		return (float[]) matrix.get(plugin);
	}

	float[] camera() throws IllegalAccessException
	{
		return (float[]) camera.get(plugin);
	}

	/** The same object as long as nothing has changed; null while there is no map. */
	Water water() throws ReflectiveOperationException
	{
		final Object scene = sceneNow.invoke(scenes), now = scene == null ? null : flags.get(scene);
		if (now != waterOf)
		{
			waterOf = now;
			water = now == null ? null : new Water((byte[]) now, wide.getInt(scene), first.getInt(scene));
		}
		return water;
	}

	/** 117 HD remembers what it has set, so all of it has to be as before when we are done. */
	private Consumer<Object> drawing(Runnable what)
	{
		return state ->
		{
			try
			{
				// What it has decided but not yet told the graphics card
				apply.invokeExact(state);
			}
			catch (Throwable t)
			{
				throw new IllegalStateException(t);
			}
			final boolean blend = glIsEnabled(GL_BLEND), depth = glIsEnabled(GL_DEPTH_TEST), cull = glIsEnabled(GL_CULL_FACE);
			final int program = glGetInteger(GL_CURRENT_PROGRAM), vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
			glEnable(GL_BLEND);
			try
			{
				what.run();
			}
			finally
			{
				set(GL_BLEND, blend);
				set(GL_DEPTH_TEST, depth);
				set(GL_CULL_FACE, cull);
				glUseProgram(program);
				glBindVertexArray(vao);
			}
		};
	}

	private static void set(int what, boolean on)
	{
		if (on)
		{
			glEnable(what);
		}
		else
		{
			glDisable(what);
		}
	}

	/**
	 * The code of this class, which cannot be compiled along because 117 HD is not there then:
	 * <pre>
	 * public class Step extends CommandBuffer {
	 *   private final Consumer then;
	 *   public Step(String name, Consumer then) { super(name); this.then = then; }
	 *   public void execute(RenderState state) { then.accept(state); }
	 * }
	 * </pre>
	 */
	private static byte[] step()
	{
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream to = new DataOutputStream(bytes))
		{
			to.writeInt(0xCAFEBABE);
			to.writeInt(52);
			to.writeShort(23);
			text(to, "com/rescanta/gpumarkers/Step"); // 1
			pair(to, 7, 1, 0);
			text(to, LIST.replace('.', '/'));
			pair(to, 7, 3, 0);
			text(to, "then"); // 5
			text(to, "Ljava/util/function/Consumer;");
			pair(to, 12, 5, 6);
			pair(to, 9, 2, 7); // 8: then
			text(to, "<init>");
			text(to, "(Ljava/lang/String;)V"); // 10
			pair(to, 12, 9, 10);
			pair(to, 10, 4, 11); // 12: super
			text(to, "(Ljava/lang/String;Ljava/util/function/Consumer;)V");
			text(to, "execute");
			text(to, "(Lrs117/hd/utils/RenderState;)V"); // 15
			text(to, "java/util/function/Consumer");
			pair(to, 7, 16, 0);
			text(to, "accept");
			text(to, "(Ljava/lang/Object;)V");
			pair(to, 12, 18, 19); // 20
			pair(to, 11, 17, 20); // 21: accept
			text(to, "Code");
			shorts(to, 0x21, 2, 4, 0, 1); // public, itself, its parent, no interfaces, one field
			shorts(to, 0x12, 5, 6, 0, 2); // then, and two methods
			method(to, 9, 13, 3, 0x2A, 0x2B, 0xB7, 0, 12, 0x2A, 0x2C, 0xB5, 0, 8, 0xB1);
			method(to, 14, 15, 2, 0x2A, 0xB4, 0, 8, 0x2B, 0xB9, 0, 21, 2, 0, 0xB1);
			to.writeShort(0);
		}
		catch (IOException e)
		{
			throw new IllegalStateException(e);
		}
		return bytes.toByteArray();
	}

	private static void text(DataOutputStream to, String s) throws IOException
	{
		to.writeByte(1);
		to.writeUTF(s);
	}

	private static void pair(DataOutputStream to, int kind, int a, int b) throws IOException
	{
		to.writeByte(kind);
		to.writeShort(a);
		if (kind != 7)
		{
			to.writeShort(b);
		}
	}

	private static void shorts(DataOutputStream to, int... all) throws IOException
	{
		for (int i : all)
		{
			to.writeShort(i);
		}
	}

	private static void method(DataOutputStream to, int name, int type, int locals, int... code) throws IOException
	{
		shorts(to, 1, name, type, 1, 22);
		to.writeInt(12 + code.length);
		shorts(to, 2, locals);
		to.writeInt(code.length);
		for (int i : code)
		{
			to.writeByte(i);
		}
		shorts(to, 0, 0);
	}
}
