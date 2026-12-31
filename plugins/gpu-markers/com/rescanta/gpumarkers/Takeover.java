package com.rescanta.gpumarkers;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import net.runelite.api.NPC;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.ui.overlay.Overlay;

/** The marks of one other plugin, drawn by us for as long as it and its switch in our settings are on. */
abstract class Takeover
{
	/** Class names. */
	final String plugin, overlay;
	/** Of its settings. */
	final String group;

	Takeover(String plugin, String overlay, String group)
	{
		this.plugin = plugin;
		this.overlay = overlay;
		this.group = group;
	}

	/** Whether this is the overlay with the marks. */
	boolean draws(String name)
	{
		return name.equals(overlay);
	}

	/** Class name of its overlay on the minimap, or null if it has none. */
	String mapOverlay()
	{
		return null;
	}

	/** Whether this is the plugin's minimap overlay. */
	boolean drawsMap(String name)
	{
		return name.equals(mapOverlay());
	}

	/** Whether the minimap overlay class exists in the plugin's classloader, so taking it over will not double-draw. */
	boolean hasMapOverlay(ClassLoader loader)
	{
		final String name = mapOverlay();
		if (name == null)
		{
			return false;
		}
		try
		{
			Class.forName(name, false, loader);
			return true;
		}
		catch (ClassNotFoundException e)
		{
			return false;
		}
	}

	abstract boolean wanted(GpuMarkersConfig config);

	/** Finds what it needs in the running plugin. Throws if that plugin is not built as expected. */
	abstract void start(Plugin from) throws ReflectiveOperationException;

	void stop()
	{
	}

	/**
	 * Settings of the overlay to be read as off, instead of putting the whole overlay aside: for overlays that also
	 * draw things we leave to them. Null puts it aside. Asked again after settings().
	 */
	Set<String> muted()
	{
		return null;
	}

	/** Whether the plugin would show this overlay now: some take it away themselves where they are not needed. */
	boolean overlayThere(Overlay overlay)
	{
		return true;
	}

	/** An overlay of ours, there while the plugin's are put aside: for what we leave to the plugin's own code. Null for none. */
	Overlay rest()
	{
		return null;
	}

	/** The same while its overlay on the minimap is put aside. */
	Overlay mapRest()
	{
		return null;
	}

	/** Its settings changed, or it just started. */
	void settings()
	{
	}

	/** Whether still() has something new. Asked every frame, with tick set once a game tick for the costlier checks. */
	boolean changed(boolean tick)
	{
		return false;
	}

	/** Scale: of the widths set in the plugin. */
	void still(Layer to, float scale)
	{
	}

	void moving(Layer to, float scale)
	{
	}

	/** Asked for every frame, before the characters are known. */
	void outlines(Outlines to, float scale)
	{
	}

	/** Marks on the minimap that stay until changed() or settings(), if the plugin is set to show them there. */
	void stillOnMap(MapMarks to, WorldView view)
	{
	}

	/** The others, asked for every frame in which there is a minimap. */
	void onMap(MapPainter to)
	{
	}

	/** Under an NPC: where it is on its way there or, if really, the tiles it is on. All its tiles or the south-west one. */
	static void tile(Layer to, NPC n, int size, boolean really, boolean whole, int line, int fill, float width, Layer.Style style)
	{
		final LocalPoint at = really ? LocalPoint.fromWorld(to.view(), n.getWorldLocation()) : n.getLocalLocation();
		if (at == null)
		{
			return;
		}
		// Its own place is the middle of all its tiles, the real one that of the south-west tile
		final int more = (size - 1) * 64 * (really ? whole ? 1 : 0 : whole ? 0 : -1);
		to.area(to.view().getPlane(), at.getX() + more, at.getY() + more, whole ? size : 1, line, fill, width, style);
	}

	/** Text above its head. */
	static void above(Layer to, NPC n, String text, int rgb, Letters.Behind behind)
	{
		final LocalPoint at = n.getLocalLocation();
		to.label(to.view().getPlane(), at.getX(), at.getY(), n.getLogicalHeight() + 40, text, rgb, behind);
	}

	// ---- for reading plugins that cannot be compiled against

	static Field field(Class<?> c, String name) throws NoSuchFieldException
	{
		final Field f = c.getDeclaredField(name);
		f.setAccessible(true);
		return f;
	}

	static Method method(Class<?> c, String name, Class<?>... parameters) throws NoSuchMethodException
	{
		final Method m = c.getDeclaredMethod(name, parameters);
		m.setAccessible(true);
		return m;
	}

	/** The value of the field of this type, whatever it is called. */
	static Object part(Object from, Class<?> type) throws ReflectiveOperationException
	{
		for (Field f : from.getClass().getDeclaredFields())
		{
			if (f.getType() == type)
			{
				f.setAccessible(true);
				return f.get(from);
			}
		}
		throw new NoSuchFieldException(type.getName());
	}

	static Object call(Method m, Object on, Object... arguments)
	{
		try
		{
			return m.invoke(on, arguments);
		}
		catch (IllegalAccessException | InvocationTargetException e)
		{
			throw new IllegalStateException(m.toString(), e);
		}
	}

	static Object get(Field f, Object of)
	{
		try
		{
			return f.get(of);
		}
		catch (IllegalAccessException e)
		{
			throw new IllegalStateException(f.toString(), e);
		}
	}

	/** Lets an overlay see some of its settings as off, for as long as it is not undone. */
	static final class Mute
	{
		private final Overlay overlay;
		private final Set<String> names;
		private final Field field;
		private final Object real;

		Mute(Overlay overlay, Set<String> names) throws ReflectiveOperationException
		{
			this.overlay = overlay;
			this.names = Set.copyOf(names);
			field = field(overlay.getClass(), "config");
			real = field.get(overlay);
			final Class<?> type = field.getType();
			final Map<String, Object> off = new IdentityHashMap<>();
			for (String name : names)
			{
				off.put(name.intern(), off(type.getMethod(name)));
			}
			field.set(overlay, Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, m, arguments) ->
			{
				final Object no = off.get(m.getName());
				if (no != null)
				{
					return no;
				}
				try
				{
					return m.invoke(real, arguments);
				}
				catch (InvocationTargetException e)
				{
					throw e.getCause();
				}
			}));
		}

		/** For a switch, several choices, or a choice with one that is called OFF or NONE. */
		private static Object off(Method setting) throws NoSuchMethodException
		{
			if (setting.getReturnType() == boolean.class)
			{
				return false;
			}
			if (setting.getReturnType() == Set.class)
			{
				return Set.of();
			}
			if (setting.getReturnType().isEnum())
			{
				for (Object choice : setting.getReturnType().getEnumConstants())
				{
					if (((Enum<?>) choice).name().equals("OFF") || ((Enum<?>) choice).name().equals("NONE"))
					{
						return choice;
					}
				}
			}
			throw new NoSuchMethodException(setting.getName() + " is no switch");
		}

		boolean matches(Overlay o, Set<String> wanted)
		{
			return overlay == o && names.equals(wanted);
		}

		void undo() throws IllegalAccessException
		{
			field.set(overlay, real);
		}
	}
}
