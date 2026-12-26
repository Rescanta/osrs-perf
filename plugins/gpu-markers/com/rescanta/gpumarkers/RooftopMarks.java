package com.rescanta.gpumarkers;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import net.runelite.api.Client;
import net.runelite.api.Skill;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.plugins.Plugin;

/** The obstacles and marks of grace of the hub plugin Rooftop Agility Improved. */
final class RooftopMarks extends Takeover
{
	private final Client client;
	private Object manager, config;
	private Class<?> configType;
	private Method getCourse, getMarks, isStop, getNext, isDoing, getObject;
	private Field obstacles, id, minLevel, maxLevel;
	private int next, nextUnavailable, unavailable, stop, mark;

	RooftopMarks(Client client)
	{
		super("tictac7x.rooftops.TicTac7xRooftopsPlugin", "tictac7x.rooftops.Overlay", "tictac7x-rooftops");
		this.client = client;
	}

	@Override
	boolean wanted(GpuMarkersConfig c)
	{
		return c.rooftops();
	}

	@Override
	void start(Plugin from) throws ReflectiveOperationException
	{
		final ClassLoader loader = from.getClass().getClassLoader();
		configType = Class.forName("tictac7x.rooftops.TicTac7xRooftopsConfig", false, loader);
		config = part(from, configType);
		final Class<?> courses = Class.forName("tictac7x.rooftops.course.CoursesManager", false, loader);
		manager = part(from, courses);
		if (manager == null)
		{
			throw new NoSuchFieldException("no courses yet");
		}
		final Class<?> course = Class.forName("tictac7x.rooftops.course.Course", false, loader),
			obstacle = Class.forName("tictac7x.rooftops.course.Obstacle", false, loader);
		getCourse = method(courses, "getCourse");
		getMarks = method(courses, "getMarksOfGraces");
		isStop = method(courses, "isStoppingObstacle", int.class);
		getNext = method(course, "getNextObstacles");
		isDoing = method(course, "isDoingObstacle");
		obstacles = field(course, "obstacles");
		getObject = method(obstacle, "getTileObject");
		id = field(obstacle, "id");
		minLevel = field(obstacle, "minLevel");
		maxLevel = field(obstacle, "maxLevel");
	}

	@Override
	void stop()
	{
		manager = config = null;
	}

	private int color(String name)
	{
		try
		{
			return ((Color) call(configType.getMethod(name), config)).getRGB();
		}
		catch (NoSuchMethodException e)
		{
			throw new IllegalStateException(e);
		}
	}

	@Override
	void settings()
	{
		next = color("getObstacleNextColor");
		nextUnavailable = color("getObstacleNextUnavailableColor");
		unavailable = color("getObstacleUnavailableColor");
		stop = color("getObstacleStopColor");
		mark = color("getMarkOfGraceColor");
	}

	/** The plugin's line around a colour. */
	private static int line(int fill)
	{
		return fill >>> 24 == 0 ? 0 : fill & 0xFFFFFF | Math.min(255, (fill >>> 24) + 20) << 24;
	}

	@Override
	void outlines(Outlines to, float scale)
	{
		final Object course = ((Optional<?>) call(getCourse, manager)).orElse(null);
		if (course == null)
		{
			return;
		}
		final Object raw = call(getNext, course);
		final Object some = raw instanceof Optional ? ((Optional<?>) raw).orElse(null) : raw;
		final List<?> after = some instanceof List ? (List<?>) some : List.of();
		final int level = client.getBoostedSkillLevel(Skill.AGILITY);
		for (Object o : (Object[]) get(obstacles, course))
		{
			final TileObject object = (TileObject) ((Optional<?>) call(getObject, o)).orElse(null);
			final Object from = ((Optional<?>) get(minLevel, o)).orElse(null), until = ((Optional<?>) get(maxLevel, o)).orElse(null);
			if (object == null || object.getWorldView() != to.view() || from != null && level < (int) from || until != null && level > (int) until)
			{
				continue;
			}
			final Object which = get(id, o);
			boolean isNext = false;
			for (int i = 0; i < after.size(); i++)
			{
				isNext |= get(id, after.get(i)).equals(which);
			}
			final int fill = (boolean) call(isStop, manager, which) ? stop : !isNext ? unavailable : (boolean) call(isDoing, course) ? nextUnavailable : next;
			if (fill >>> 24 != 0)
			{
				to.object(object, new Outlines.Look().clickbox(line(fill), fill, scale, line(fill), fill));
			}
		}
	}

	@Override
	void moving(Layer to, float scale)
	{
		if (!((Optional<?>) call(getCourse, manager)).isPresent())
		{
			return;
		}
		final List<?> marks = (List<?>) call(getMarks, manager);
		for (int i = 0; i < marks.size(); i++)
		{
			final Tile tile = (Tile) marks.get(i);
			if (tile.getItemLayer() != null && tile.getLocalLocation().getWorldView() == to.view().getId())
			{
				final LocalPoint at = tile.getLocalLocation();
				to.area(tile.getPlane(), at.getX(), at.getY(), 1, line(mark), mark, scale, Layer.Style.WHOLE);
			}
		}
	}
}
