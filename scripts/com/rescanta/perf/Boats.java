package com.rescanta.perf;

import java.awt.Polygon;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Scene;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;

/**
 * The boats of a recording. Each is a small map of its own that the GPU plugin draws moved and turned.
 *
 * boats.bin: for every frame the player is on one, 27 numbers: frame, id, how it is moved and turned (16 floats by columns), the camera
 * seen from the boat (3), lowest, own and highest floor shown, where it is on the main map (2) and its orientation (0 to 2047).
 * boat-NNN: the map of one, like map-NNN. shot-NNN/boats.txt and boats.bin: which were drawn, how, and which parts.
 * shot-NNN/tiles.txt: where RuneLite's own overlays would draw the tiles of the player's boat.
 */
@Slf4j
final class Boats
{
	private static final class Drawn
	{
		private int id, map;
		private float[] projection;
		private int[] numbers;
		private final List<int[]> zones = new ArrayList<>();
	}

	private final Client client;
	private final Path dir;
	private final Consumer<SceneRecorderPlugin.Write> writer;
	private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
	private final DataOutputStream every = new DataOutputStream(bytes);
	private int waiting;
	private final Map<String, Integer> saved = new HashMap<>();
	private final Map<Integer, Drawn> drawn = new java.util.LinkedHashMap<>();
	private final StringBuilder entities = new StringBuilder();
	private int before;
	private boolean broken;

	Boats(Client client, Path dir, Consumer<SceneRecorderPlugin.Write> writer)
	{
		this.client = client;
		this.dir = dir;
		this.writer = writer;
	}

	int maps()
	{
		return saved.size();
	}

	/** Nothing may get out of here: the game's drawing would stop. */
	void call(Object gpu, String name, Scene scene, int id, String who, GameObject object, boolean after, int frame, Path shot, IntSupplier position)
	{
		if (broken)
		{
			return;
		}
		try
		{
			final Object context = GpuInside.<Object[]>get(gpu, "subs")[scene.getWorldViewId()];
			if (context == null)
			{
				return;
			}
			if (name.equals("start") && after)
			{
				start(context, scene, frame, shot);
			}
			else if (shot != null && name.equals("zone") && after && drawn.containsKey(scene.getWorldViewId()))
			{
				final int[] row = SceneRecorderPlugin.drawn(context, id >> 8, id & 0xFF);
				if (row != null)
				{
					drawn.get(scene.getWorldViewId()).zones.add(row);
				}
			}
			else if (shot != null && name.equals("temp"))
			{
				final int at = position.getAsInt();
				if (!after)
				{
					before = at;
				}
				else if (at > before)
				{
					entities.append("on ").append(scene.getWorldViewId()).append(' ').append(before).append(' ').append(at).append(' ').append(object.getX()).append(' ')
						.append(object.getY()).append(' ').append(object.getPlane()).append(' ').append(who).append('\n');
				}
			}
		}
		catch (Throwable t)
		{
			broken = true;
			log.warn("no more boats in this recording", t);
		}
	}

	private WorldEntity entity(int id)
	{
		for (WorldEntity e : client.getTopLevelWorldView().worldEntities())
		{
			if (e.getWorldView() != null && e.getWorldView().getId() == id)
			{
				return e;
			}
		}
		return null;
	}

	private int mine()
	{
		final Player player = client.getLocalPlayer();
		return player == null || player.getWorldView() == null ? WorldView.TOPLEVEL : player.getWorldView().getId();
	}

	private void start(Object context, Scene scene, int frame, Path shot) throws IOException
	{
		final int id = scene.getWorldViewId();
		final boolean mine = id == mine();
		if (!mine && shot == null)
		{
			return;
		}
		final float[] projection = GpuInside.<float[]>get(context, "projection").clone();
		final WorldEntity entity = entity(id);
		final LocalPoint at = entity == null ? null : entity.getLocalLocation();
		final int[] numbers = {GpuInside.<Integer>get(context, "cameraX"), GpuInside.<Integer>get(context, "cameraY"), GpuInside.<Integer>get(context, "cameraZ"),
			GpuInside.<Integer>get(context, "minLevel"), GpuInside.<Integer>get(context, "level"), GpuInside.<Integer>get(context, "maxLevel"),
			at == null ? -1 : at.getX(), at == null ? -1 : at.getY(), entity == null ? -1 : entity.getOrientation(),
			scene.getOverrideHue(), scene.getOverrideSaturation(), scene.getOverrideLuminance(), scene.getOverrideAmount()};
		if (mine)
		{
			every.writeInt(frame);
			every.writeInt(id);
			for (float f : projection)
			{
				every.writeFloat(f);
			}
			for (int i = 0; i < 9; i++)
			{
				every.writeInt(numbers[i]);
			}
			if (++waiting == 256)
			{
				flush();
			}
		}
		if (shot != null)
		{
			final Drawn d = new Drawn();
			d.id = id;
			d.projection = projection;
			d.numbers = numbers;
			d.map = map(context, scene);
			drawn.put(id, d);
		}
	}

	/** Saves its map if it is new or was built again. */
	private int map(Object context, Scene scene)
	{
		final Object[][] zones = GpuInside.get(context, "zones");
		final StringBuilder key = new StringBuilder().append(System.identityHashCode(scene));
		for (Object[] row : zones)
		{
			for (Object zone : row)
			{
				final boolean ready = GpuInside.get(zone, "initialized");
				key.append(' ').append(System.identityHashCode(zone)).append(ready);
			}
		}
		final Integer had = saved.get(key.toString());
		if (had != null)
		{
			return had;
		}
		final int number = saved.size();
		saved.put(key.toString(), number);

		final List<int[]> rows = new ArrayList<>(), data = new ArrayList<>();
		SceneRecorderPlugin.zones(zones, rows, data);
		final int[][][] heights = SceneRecorderPlugin.deep(scene.getTileHeights());
		final byte[][][] settings = SceneRecorderPlugin.deep(scene.getExtendedTileSettings());
		final WorldView wv = client.getWorldView(scene.getWorldViewId());
		final String meta = "id " + scene.getWorldViewId() + "\nbase " + scene.getBaseX() + " " + scene.getBaseY() + "\ninstance " + scene.isInstance()
			+ "\nzones " + zones.length + " " + zones[0].length + (wv == null ? "" : "\nsize " + wv.getSizeX() + " " + wv.getSizeY() + "\nplane " + wv.getPlane()) + "\n";
		writer.accept(() ->
		{
			final Path to = Files.createDirectories(dir.resolve(String.format("boat-%03d", number)));
			Files.writeString(to.resolve("meta.txt"), meta);
			SceneRecorderPlugin.zones(to.resolve("zones.bin"), rows, data);
			SceneRecorderPlugin.ground(to.resolve("ground.bin"), heights, settings, null);
		});
		return number;
	}

	/** At the end of a frame with pictures. */
	void finish(Path shot)
	{
		if (broken || drawn.isEmpty())
		{
			drawn.clear();
			entities.setLength(0);
			return;
		}
		try
		{
			final List<Drawn> all = new ArrayList<>(drawn.values());
			final StringBuilder text = new StringBuilder("mine ").append(mine()).append('\n');
			for (Drawn d : all)
			{
				text.append("boat ").append(d.id).append(" map ").append(d.map).append(" projection");
				for (float f : d.projection)
				{
					text.append(' ').append(f);
				}
				text.append(" camera, floors, place, orientation, tint");
				for (int i : d.numbers)
				{
					text.append(' ').append(i);
				}
				text.append('\n');
			}
			text.append(entities);
			final String boats = text.toString(), tiles = tiles();
			writer.accept(() ->
			{
				Files.createDirectories(shot);
				Files.writeString(shot.resolve("boats.txt"), boats);
				Files.writeString(shot.resolve("tiles.txt"), tiles);
				try (DataOutputStream o = SceneRecorderPlugin.open(shot.resolve("boats.bin")))
				{
					o.writeInt(all.size());
					for (Drawn d : all)
					{
						o.writeInt(d.id);
						o.writeInt(d.map);
						o.writeInt(d.zones.size());
						for (int[] z : d.zones)
						{
							SceneRecorderPlugin.ints(o, z);
						}
					}
				}
			});
		}
		catch (Throwable t)
		{
			broken = true;
			log.warn("no more boats in this recording", t);
		}
		drawn.clear();
		entities.setLength(0);
	}

	/** x, y, floor and the corners on the screen of every tile of the player's boat. */
	private String tiles()
	{
		final StringBuilder s = new StringBuilder();
		final WorldView wv = client.getWorldView(mine());
		if (wv == null || wv.isTopLevel())
		{
			return "";
		}
		for (int x = 0; x < wv.getSizeX(); x++)
		{
			for (int y = 0; y < wv.getSizeY(); y++)
			{
				final Polygon p = Perspective.getCanvasTilePoly(client, LocalPoint.fromScene(x, y, wv));
				if (p != null)
				{
					s.append(x).append(' ').append(y).append(' ').append(wv.getPlane());
					for (int i = 0; i < p.npoints; i++)
					{
						s.append(' ').append(p.xpoints[i]).append(' ').append(p.ypoints[i]);
					}
					s.append('\n');
				}
			}
		}
		return s.toString();
	}

	void flush()
	{
		final byte[] b = bytes.toByteArray();
		bytes.reset();
		waiting = 0;
		if (b.length > 0)
		{
			writer.accept(() -> Files.write(dir.resolve("boats.bin"), b, StandardOpenOption.CREATE, StandardOpenOption.APPEND));
		}
	}
}
