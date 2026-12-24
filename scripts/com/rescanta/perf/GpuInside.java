package com.rescanta.perf;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** Reads and sets what RuneLite's GPU plugin keeps to itself. For tools only. */
final class GpuInside
{
	private static final Map<String, Field> FIELDS = new HashMap<>();

	private GpuInside()
	{
	}

	private static Field field(Class<?> c, String name)
	{
		return FIELDS.computeIfAbsent(c.getName() + "." + name, k ->
		{
			for (Class<?> i = c; i != null; i = i.getSuperclass())
			{
				try
				{
					final Field f = i.getDeclaredField(name);
					f.setAccessible(true);
					return f;
				}
				catch (NoSuchFieldException e)
				{
					// further up
				}
			}
			throw new IllegalStateException("no " + k);
		});
	}

	@SuppressWarnings("unchecked")
	static <T> T get(Object o, String name)
	{
		try
		{
			return (T) (o instanceof Class ? field((Class<?>) o, name).get(null) : field(o.getClass(), name).get(o));
		}
		catch (IllegalAccessException e)
		{
			throw new IllegalStateException(e);
		}
	}

	static void set(Object o, String name, Object value)
	{
		try
		{
			field(o instanceof Class ? (Class<?>) o : o.getClass(), name).set(o instanceof Class ? null : o, value);
		}
		catch (IllegalAccessException e)
		{
			throw new IllegalStateException(e);
		}
	}

	static Object call(Object o, String name, Object... args) throws ReflectiveOperationException
	{
		for (Class<?> i = o instanceof Class ? (Class<?>) o : o.getClass(); i != null; i = i.getSuperclass())
		{
			for (Method m : i.getDeclaredMethods())
			{
				if (m.getName().equals(name) && m.getParameterCount() == args.length)
				{
					m.setAccessible(true);
					return m.invoke(o, args);
				}
			}
		}
		throw new NoSuchMethodException(name);
	}
}
