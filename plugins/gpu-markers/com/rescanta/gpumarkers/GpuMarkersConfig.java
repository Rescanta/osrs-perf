package com.rescanta.gpumarkers;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;
import net.runelite.client.config.Units;

@ConfigGroup(GpuMarkersConfig.GROUP)
public interface GpuMarkersConfig extends Config
{
	String GROUP = "gpumarkers";

	@ConfigSection(
		name = "Plugins",
		description = "Whose marks the graphics card draws. Marks, colours and widths are set in those plugins",
		position = 0
	)
	String plugins = "plugins";

	@ConfigItem(
		keyName = "groundMarkers",
		name = "Ground Markers",
		description = "The marked tiles and their labels",
		position = 1,
		section = plugins
	)
	default boolean groundMarkers()
	{
		return true;
	}

	@ConfigItem(
		keyName = "tilePacks",
		name = "Tile Packs",
		description = "The tiles and labels of all packs",
		position = 2,
		section = plugins
	)
	default boolean tilePacks()
	{
		return true;
	}

	@ConfigItem(
		keyName = "lineMarkers",
		name = "Line Markers",
		description = "The lines of the plugin by Skretzo",
		position = 3,
		section = plugins
	)
	default boolean lineMarkers()
	{
		return true;
	}

	@ConfigItem(
		keyName = "radiusMarkers",
		name = "Radius Markers",
		description = "The squares on the ground of the plugin by Skretzo",
		position = 4,
		section = plugins
	)
	default boolean radiusMarkers()
	{
		return true;
	}

	@ConfigItem(
		keyName = "tileIndicators",
		name = "Tile Indicators",
		description = "Your tile, the one you walk to and the one under the mouse",
		position = 5,
		section = plugins
	)
	default boolean tileIndicators()
	{
		return true;
	}

	@ConfigItem(
		keyName = "npcHighlight",
		name = "Better NPC Highlight",
		description = "Everything it draws in the scene",
		position = 6,
		section = plugins
	)
	default boolean npcHighlight()
	{
		return true;
	}

	@ConfigItem(
		keyName = "larvae",
		name = "Demonic Larva Tracker",
		description = "Everything it draws in the scene",
		position = 7,
		section = plugins
	)
	default boolean larvae()
	{
		return true;
	}

	@ConfigItem(
		keyName = "objectMarkers",
		name = "Object Markers",
		description = "Hulls, outlines, clickboxes and tiles",
		position = 8,
		section = plugins
	)
	default boolean objectMarkers()
	{
		return true;
	}

	@ConfigItem(
		keyName = "agility",
		name = "Agility",
		description = "Obstacles, shortcuts, traps, marks of grace and the Sepulchre",
		position = 9,
		section = plugins
	)
	default boolean agility()
	{
		return true;
	}

	@ConfigItem(
		keyName = "rooftops",
		name = "Rooftop Agility Improved",
		description = "Obstacles and marks of grace",
		position = 10,
		section = plugins
	)
	default boolean rooftops()
	{
		return true;
	}

	@ConfigItem(
		keyName = "groundItems",
		name = "Ground Items",
		description = "Names and tiles. Its hotkey and its round timers work as before, drawn by the plugin",
		position = 11,
		section = plugins
	)
	default boolean groundItems()
	{
		return true;
	}

	@ConfigItem(
		keyName = "fishing",
		name = "Fishing",
		description = "Tiles and names of fishing spots. Pictures and timers stay with the plugin",
		position = 12,
		section = plugins
	)
	default boolean fishing()
	{
		return true;
	}

	@ConfigItem(
		keyName = "sailing",
		name = "Sailing",
		description = "Your boat's true tile, crystal extractor, sails, cargo, places to salvage, rapids, lightning and lost crates",
		position = 13,
		section = plugins
	)
	default boolean sailing()
	{
		return true;
	}

	@ConfigItem(
		keyName = "toa",
		name = "Tombs of Amascut",
		description = "Mirrors, beam timer and pickaxe at Het, the puzzles of Scabaras, baboons, Akkha's shadows, sarcophagi and swarms."
			+ " Numbers are in RuneLite's font, in the size set there. Panels stay with the plugin",
		position = 14,
		section = plugins
	)
	default boolean toa()
	{
		return true;
	}

	@ConfigItem(
		keyName = "questHelper",
		name = "Quest Helper",
		description = "What the current step of a quest highlights in the scene, with its arrow, pictures and lines. Panels, interfaces and the world map"
			+ " stay with the plugin, and so do a few quests that draw something special",
		position = 15,
		section = plugins
	)
	default boolean questHelper()
	{
		return true;
	}

	@ConfigItem(
		keyName = "shortestPath",
		name = "Shortest Path",
		description = "The route, its numbers and what to use on the way. The world map stays with the plugin, and so does the style with sprites",
		position = 16,
		section = plugins
	)
	default boolean shortestPath()
	{
		return true;
	}

	@ConfigItem(
		keyName = "belowCharacters",
		name = "Improved Tile Indicators",
		description = "Turns off its slow way to put marks below characters. Marks drawn here are below all characters",
		position = 17,
		section = plugins
	)
	default boolean belowCharacters()
	{
		return true;
	}

	@ConfigItem(
		keyName = "minimap",
		name = "Minimap too",
		description = "Also draws what these plugins show on the minimap. Whether they show it is still set in each of them",
		position = 18,
		section = plugins
	)
	default boolean minimap()
	{
		return true;
	}

	@ConfigItem(
		keyName = "wholeMinimap",
		name = "Sharp minimap",
		description = "The graphics card draws the whole minimap, in the resolution of the screen, in fixed and resizable modes",
		position = 19
	)
	default boolean wholeMinimap()
	{
		return true;
	}

	@ConfigItem(
		keyName = "minimapSteps",
		name = "Classic minimap movement",
		description = "The sharp minimap moves in steps of a quarter of a tile, as the game's own does, instead of smoothly",
		position = 20
	)
	default boolean minimapSteps()
	{
		return false;
	}

	@Range(min = 25, max = 400)
	@Units(Units.PERCENT)
	@ConfigItem(
		keyName = "width",
		name = "Line width",
		description = "Times the width set in each plugin, in pixels of the screen: at 100% a 1.5 there is 1.5 pixels here."
			+ " Without GPU Markers, Stretched Mode enlarges the lines too",
		position = 21
	)
	default int width()
	{
		return 100;
	}

	@Range(min = 50, max = 300)
	@Units(Units.PERCENT)
	@ConfigItem(
		keyName = "labelSize",
		name = "Label size",
		description = "100% is as large as RuneLite draws them",
		position = 22
	)
	default int labelSize()
	{
		return 100;
	}

	@Range(min = 5, max = 104)
	@Units(" tiles")
	@ConfigItem(
		keyName = "distance",
		name = "Distance",
		description = "How far from you marks are drawn. The whole map costs next to nothing. RuneLite itself stops at 32",
		position = 23
	)
	default int distance()
	{
		return 104;
	}

	enum TileStyle
	{
		REGULAR("Regular"),
		DASHED("Dashed"),
		CORNERS("Corners");

		private final String label;

		TileStyle(String label)
		{
			this.label = label;
		}

		@Override
		public String toString()
		{
			return label;
		}
	}

	@ConfigSection(
		name = "Tile indicators",
		description = "Line styles for RuneLite's Tile Indicators (hovered, destination and current tile)",
		position = 1,
		closedByDefault = true
	)
	String tileIndicatorStyles = "tileIndicatorStyles";

	@ConfigItem(
		keyName = "hoveredTileStyle",
		name = "Hovered tile style",
		description = "Line style for the tile under the mouse",
		position = 0,
		section = tileIndicatorStyles
	)
	default TileStyle hoveredTileStyle()
	{
		return TileStyle.REGULAR;
	}

	@ConfigItem(
		keyName = "destinationTileStyle",
		name = "Destination tile style",
		description = "Line style for the destination tile",
		position = 1,
		section = tileIndicatorStyles
	)
	default TileStyle destinationTileStyle()
	{
		return TileStyle.REGULAR;
	}

	@ConfigItem(
		keyName = "currentTileStyle",
		name = "Current tile style",
		description = "Line style for your true tile",
		position = 2,
		section = tileIndicatorStyles
	)
	default TileStyle currentTileStyle()
	{
		return TileStyle.REGULAR;
	}

	@Range(min = 2, max = 12)
	@ConfigItem(
		keyName = "tileIndicatorCornerSize",
		name = "Corner size",
		description = "How short each corner is (1 / size of a tile side): 5 matches Corner Tile Indicators, 7 matches Better NPC Highlight",
		position = 3,
		section = tileIndicatorStyles
	)
	default int tileIndicatorCornerSize()
	{
		return 5;
	}

	enum MinimapFrame
	{
		VANILLA("Vanilla"),
		MINIMAL("Minimal"),
		NONE("None");

		private final String label;

		MinimapFrame(String label)
		{
			this.label = label;
		}

		@Override
		public String toString()
		{
			return label;
		}
	}

	@ConfigSection(
		name = "Detached minimap",
		description = "Movable minimap owned by GPU Markers, independent of the orbs",
		position = 2,
		closedByDefault = true
	)
	String detachedMinimapSection = "detachedMinimapSection";

	@ConfigItem(
		keyName = "detachedMinimap",
		name = "Detach minimap",
		description = "Draws a movable minimap on its own, separate from the orbs. Turn off Compact Orbs' Show Minimap to use its 1x4 / 2x2 / 4x1 orb layouts without its minimap. Not in fixed mode",
		position = 0,
		section = detachedMinimapSection
	)
	default boolean detachedMinimap()
	{
		return false;
	}

	@ConfigItem(
		keyName = "detachedMinimapFrame",
		name = "Frame",
		description = "Border around the detached minimap",
		position = 1,
		section = detachedMinimapSection
	)
	default MinimapFrame detachedMinimapFrame()
	{
		return MinimapFrame.VANILLA;
	}

	@ConfigItem(
		keyName = "detachedMinimapCompass",
		name = "Show compass",
		description = "Shows the clickable compass (Look North/East/South/West) on the detached minimap",
		position = 2,
		section = detachedMinimapSection
	)
	default boolean detachedMinimapCompass()
	{
		return true;
	}

	@ConfigItem(
		keyName = "detachedMinimapLogout",
		name = "Show logout X",
		description = "Shows the logout button on the detached minimap",
		position = 3,
		section = detachedMinimapSection
	)
	default boolean detachedMinimapLogout()
	{
		return true;
	}

	@ConfigItem(
		keyName = "fastCharacters",
		name = "Faster players and NPCs",
		description = "Prepares players and NPCs for the graphics card in less than half the time. They look exactly the same",
		position = 30
	)
	default boolean fastCharacters()
	{
		return true;
	}
}
