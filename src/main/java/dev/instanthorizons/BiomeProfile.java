/*
 *    This file is part of Instant Horizons,
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2026 Drew
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package dev.instanthorizons;

/**
 * Per-biome LOD appearance rules (Stage 2 tasks 2.3/2.4): what block caps dry
 * land, what covers the sea/river floor, whether a snow layer sits on top,
 * whether standing water freezes, and the statistical canopy parameters.
 *
 * <p>These are deliberately coarse approximations of the vanilla surface
 * rules: at &ge;500 blocks a LOD column's color is all that survives, so the
 * goal is the right block <i>palette</i> per biome, not block-exact surfaces.
 * Unknown/modded biome keys fall back to a plains-like profile.
 */
public record BiomeProfile(
		Cap cap,
		Floor floor,
		Band band,
		boolean snowLayer,
		boolean frozenWater,
		Trees trees)
{
	public enum Cap { GRASS, SAND, RED_SAND, TERRACOTTA, SNOW_BLOCK, STONE, GRAVEL, MYCELIUM, MUD }

	/** underwater floor material; DEPTH_SAND_GRAVEL = sand where shallow (&lt;=12 blocks), gravel below */
	public enum Floor { SAND, GRAVEL, DEPTH_SAND_GRAVEL, STONE, DIRT, MUD }

	/** sub-surface body band directly below the cap (badlands terracotta walls, desert sandstone) */
	public enum Band { NONE, SANDSTONE, TERRACOTTA }

	public enum TreeType { OAK, BIRCH, SPRUCE, JUNGLE, ACACIA, DARK_OAK, CHERRY, MANGROVE, PALE_OAK }

	/**
	 * Statistical canopy (task 2.4): {@code density} is the probability that a
	 * 4x4-block cell hosts one tree (vanilla forest ~10 trees/chunk ~= 0.6),
	 * heights are total tree height above ground, {@code canopyRadius} is in
	 * blocks around the trunk column.
	 */
	public record Trees(TreeType type, double density, int minHeight, int maxHeight, int canopyRadius) { }



	//==================//
	// per-biome tables //
	//==================//

	private static final Trees NONE = null;
	private static final Trees FOREST_OAK = new Trees(TreeType.OAK, 0.55, 5, 8, 2);
	private static final Trees SPARSE_OAK = new Trees(TreeType.OAK, 0.02, 5, 8, 2);

	private static BiomeProfile land(Cap cap, Trees trees)
	{
		return new BiomeProfile(cap, Floor.DEPTH_SAND_GRAVEL, Band.NONE, false, false, trees);
	}
	private static BiomeProfile ocean(Floor floor, boolean frozen)
	{
		return new BiomeProfile(Cap.SAND, floor, Band.NONE, false, frozen, NONE);
	}

	private static final BiomeProfile DEFAULT = land(Cap.GRASS, NONE);

	/**
	 * @param path the biome id's path, e.g. {@code "dark_forest"} for
	 *             {@code minecraft:dark_forest}
	 */
	public static BiomeProfile forBiomeKey(String path)
	{
		return switch (path)
		{
			// --- oceans + rivers ---
			case "ocean", "deep_ocean" -> ocean(Floor.DEPTH_SAND_GRAVEL, false);
			case "warm_ocean", "lukewarm_ocean", "deep_lukewarm_ocean" -> ocean(Floor.SAND, false);
			case "cold_ocean", "deep_cold_ocean" -> ocean(Floor.GRAVEL, false);
			case "frozen_ocean", "deep_frozen_ocean" -> ocean(Floor.GRAVEL, true);
			case "river" -> new BiomeProfile(Cap.GRASS, Floor.SAND, Band.NONE, false, false, NONE);
			case "frozen_river" -> new BiomeProfile(Cap.GRASS, Floor.GRAVEL, Band.NONE, true, true, NONE);

			// --- shores ---
			case "beach" -> new BiomeProfile(Cap.SAND, Floor.SAND, Band.NONE, false, false, NONE);
			case "snowy_beach" -> new BiomeProfile(Cap.SAND, Floor.SAND, Band.NONE, true, true, NONE);
			case "stony_shore" -> new BiomeProfile(Cap.STONE, Floor.STONE, Band.NONE, false, false, NONE);

			// --- deserts + badlands ---
			case "desert" -> new BiomeProfile(Cap.SAND, Floor.SAND, Band.SANDSTONE, false, false, NONE);
			case "badlands", "eroded_badlands" ->
					new BiomeProfile(Cap.RED_SAND, Floor.SAND, Band.TERRACOTTA, false, false, NONE);
			case "wooded_badlands" ->
					new BiomeProfile(Cap.TERRACOTTA, Floor.SAND, Band.TERRACOTTA, false, false,
							new Trees(TreeType.OAK, 0.15, 5, 7, 2));

			// --- snowy flats + mountains ---
			case "snowy_plains" -> new BiomeProfile(Cap.GRASS, Floor.DEPTH_SAND_GRAVEL, Band.NONE, true, true,
					new Trees(TreeType.SPRUCE, 0.01, 6, 10, 1));
			case "ice_spikes" -> new BiomeProfile(Cap.SNOW_BLOCK, Floor.GRAVEL, Band.NONE, false, true, NONE);
			case "grove" -> new BiomeProfile(Cap.SNOW_BLOCK, Floor.GRAVEL, Band.NONE, false, true,
					new Trees(TreeType.SPRUCE, 0.30, 7, 12, 1));
			case "snowy_slopes" -> new BiomeProfile(Cap.SNOW_BLOCK, Floor.GRAVEL, Band.NONE, false, true, NONE);
			case "frozen_peaks", "jagged_peaks" ->
					new BiomeProfile(Cap.SNOW_BLOCK, Floor.GRAVEL, Band.NONE, false, true, NONE);
			case "stony_peaks" -> land(Cap.STONE, NONE);

			// --- windswept hills ---
			case "windswept_hills" -> land(Cap.GRASS, new Trees(TreeType.SPRUCE, 0.04, 6, 10, 1));
			case "windswept_gravelly_hills" -> land(Cap.GRAVEL, new Trees(TreeType.SPRUCE, 0.03, 6, 10, 1));
			case "windswept_forest" -> land(Cap.GRASS, new Trees(TreeType.SPRUCE, 0.22, 6, 11, 1));
			case "windswept_savanna" -> land(Cap.GRASS, new Trees(TreeType.ACACIA, 0.04, 5, 7, 2));

			// --- temperate ---
			case "plains" -> land(Cap.GRASS, SPARSE_OAK);
			case "sunflower_plains" -> land(Cap.GRASS, SPARSE_OAK);
			case "meadow" -> land(Cap.GRASS, new Trees(TreeType.OAK, 0.01, 6, 9, 2));
			case "forest" -> land(Cap.GRASS, FOREST_OAK);
			case "flower_forest" -> land(Cap.GRASS, new Trees(TreeType.OAK, 0.30, 5, 8, 2));
			case "birch_forest" -> land(Cap.GRASS, new Trees(TreeType.BIRCH, 0.55, 6, 9, 2));
			case "old_growth_birch_forest" -> land(Cap.GRASS, new Trees(TreeType.BIRCH, 0.60, 8, 12, 2));
			case "dark_forest" -> land(Cap.GRASS, new Trees(TreeType.DARK_OAK, 0.90, 6, 9, 2));
			case "pale_garden" -> land(Cap.GRASS, new Trees(TreeType.PALE_OAK, 0.90, 6, 9, 2));
			case "cherry_grove" -> land(Cap.GRASS, new Trees(TreeType.CHERRY, 0.30, 7, 10, 2));

			// --- taigas ---
			case "taiga" -> land(Cap.GRASS, new Trees(TreeType.SPRUCE, 0.50, 8, 13, 1));
			case "snowy_taiga" -> new BiomeProfile(Cap.GRASS, Floor.GRAVEL, Band.NONE, true, true,
					new Trees(TreeType.SPRUCE, 0.40, 8, 13, 1));
			case "old_growth_pine_taiga", "old_growth_spruce_taiga" ->
					land(Cap.GRASS, new Trees(TreeType.SPRUCE, 0.60, 12, 20, 2));

			// --- hot + wet ---
			case "savanna", "savanna_plateau" -> land(Cap.GRASS, new Trees(TreeType.ACACIA, 0.06, 5, 7, 2));
			case "jungle" -> land(Cap.GRASS, new Trees(TreeType.JUNGLE, 0.85, 12, 24, 2));
			case "bamboo_jungle" -> land(Cap.GRASS, new Trees(TreeType.JUNGLE, 0.70, 10, 16, 1));
			case "sparse_jungle" -> land(Cap.GRASS, new Trees(TreeType.JUNGLE, 0.30, 9, 14, 2));
			case "swamp" -> new BiomeProfile(Cap.GRASS, Floor.DIRT, Band.NONE, false, false,
					new Trees(TreeType.OAK, 0.25, 5, 7, 2));
			case "mangrove_swamp" -> new BiomeProfile(Cap.MUD, Floor.MUD, Band.NONE, false, false,
					new Trees(TreeType.MANGROVE, 0.60, 8, 13, 2));

			// --- oddballs ---
			case "mushroom_fields" -> new BiomeProfile(Cap.MYCELIUM, Floor.DEPTH_SAND_GRAVEL, Band.NONE, false, false, NONE);

			// cave biomes can only surface through sampling artifacts; unknown = modded
			default -> DEFAULT;
		};
	}
}
