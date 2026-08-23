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

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBiomeWrapper;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;

import java.io.IOException;
import java.util.EnumMap;

/**
 * All DH block-state wrappers the generator emits (Stage 2), resolved once per
 * level via {@code DhApi.Delayed.wrapperFactory}. Individual optional blocks
 * (e.g. {@code pale_oak_leaves} on older versions) fall back to a close
 * substitute rather than failing the whole generator.
 */
public final class BlockPalette
{
	public final IDhApiBlockStateWrapper air;
	public final IDhApiBlockStateWrapper stone;
	public final IDhApiBlockStateWrapper water;
	public final IDhApiBlockStateWrapper grass;
	public final IDhApiBlockStateWrapper sand;
	public final IDhApiBlockStateWrapper redSand;
	public final IDhApiBlockStateWrapper sandstone;
	public final IDhApiBlockStateWrapper terracotta;
	public final IDhApiBlockStateWrapper gravel;
	public final IDhApiBlockStateWrapper snowLayer;
	public final IDhApiBlockStateWrapper snowBlock;
	public final IDhApiBlockStateWrapper ice;
	public final IDhApiBlockStateWrapper mycelium;
	public final IDhApiBlockStateWrapper mud;
	public final IDhApiBlockStateWrapper dirt;

	// statistical-structure templates (Stage 6): biome wood palettes, village
	// paths, prismarine monuments, cobblestone temples/outposts
	public final IDhApiBlockStateWrapper oakPlanks;
	public final IDhApiBlockStateWrapper sprucePlanks;
	public final IDhApiBlockStateWrapper acaciaPlanks;
	public final IDhApiBlockStateWrapper darkOakPlanks;
	public final IDhApiBlockStateWrapper cobblestone;
	public final IDhApiBlockStateWrapper mossyCobblestone;
	public final IDhApiBlockStateWrapper prismarine;
	public final IDhApiBlockStateWrapper prismarineBricks;
	public final IDhApiBlockStateWrapper dirtPath;

	/** default plains biome, used as the fallback when a biome wrapper fails to resolve */
	public final IDhApiBiomeWrapper plainsBiome;

	/**
	 * Badlands stripe palette (task 2.3 polish, iter02 of seed 121212121:
	 * a single-color band rendered as flat orange, real badlands are banded).
	 * Weighted roughly like vanilla's surface bands: orange dominant, with
	 * terracotta/brown/white/red/yellow accent layers.
	 */
	public final IDhApiBlockStateWrapper[] terracottaStripes;

	private final EnumMap<BiomeProfile.TreeType, IDhApiBlockStateWrapper> leavesByTree = new EnumMap<>(BiomeProfile.TreeType.class);
	private final EnumMap<BiomeProfile.TreeType, IDhApiBlockStateWrapper> logByTree = new EnumMap<>(BiomeProfile.TreeType.class);



	public BlockPalette(IDhApiLevelWrapper levelWrapper) throws IOException
	{
		this.air = DhApi.Delayed.wrapperFactory.getAirBlockStateWrapper();
		this.stone = require(levelWrapper, "minecraft:stone");
		this.water = require(levelWrapper, "minecraft:water");
		this.grass = require(levelWrapper, "minecraft:grass_block");
		this.sand = require(levelWrapper, "minecraft:sand");
		this.redSand = optional(levelWrapper, "minecraft:red_sand", this.sand);
		this.sandstone = optional(levelWrapper, "minecraft:sandstone", this.sand);
		this.terracotta = optional(levelWrapper, "minecraft:terracotta", this.stone);
		this.gravel = optional(levelWrapper, "minecraft:gravel", this.stone);
		this.snowLayer = optional(levelWrapper, "minecraft:snow", null);   // null = skip snow layers if unresolvable
		this.snowBlock = optional(levelWrapper, "minecraft:snow_block", this.stone);
		this.ice = optional(levelWrapper, "minecraft:ice", null);          // null = skip ice caps if unresolvable
		this.mycelium = optional(levelWrapper, "minecraft:mycelium", this.grass);
		this.dirt = optional(levelWrapper, "minecraft:dirt", this.stone);
		this.mud = optional(levelWrapper, "minecraft:mud", this.dirt);
		this.plainsBiome = DhApi.Delayed.wrapperFactory.getBiomeWrapper("minecraft:plains", levelWrapper);

		this.oakPlanks = optional(levelWrapper, "minecraft:oak_planks", this.stone);
		this.sprucePlanks = optional(levelWrapper, "minecraft:spruce_planks", this.oakPlanks);
		this.acaciaPlanks = optional(levelWrapper, "minecraft:acacia_planks", this.oakPlanks);
		this.darkOakPlanks = optional(levelWrapper, "minecraft:dark_oak_planks", this.oakPlanks);
		this.cobblestone = optional(levelWrapper, "minecraft:cobblestone", this.stone);
		this.mossyCobblestone = optional(levelWrapper, "minecraft:mossy_cobblestone", this.cobblestone);
		this.prismarine = optional(levelWrapper, "minecraft:prismarine", this.stone);
		this.prismarineBricks = optional(levelWrapper, "minecraft:prismarine_bricks", this.prismarine);
		this.dirtPath = optional(levelWrapper, "minecraft:dirt_path", this.dirt);

		IDhApiBlockStateWrapper orangeTerracotta = optional(levelWrapper, "minecraft:orange_terracotta", this.terracotta);
		this.terracottaStripes = new IDhApiBlockStateWrapper[]{
				orangeTerracotta,
				optional(levelWrapper, "minecraft:white_terracotta", this.terracotta),
				optional(levelWrapper, "minecraft:brown_terracotta", this.terracotta),
				optional(levelWrapper, "minecraft:red_terracotta", this.terracotta),
				optional(levelWrapper, "minecraft:yellow_terracotta", orangeTerracotta),
				this.terracotta,
		};

		String[][] treeBlocks = {
				{"OAK", "minecraft:oak_leaves", "minecraft:oak_log"},
				{"BIRCH", "minecraft:birch_leaves", "minecraft:birch_log"},
				{"SPRUCE", "minecraft:spruce_leaves", "minecraft:spruce_log"},
				{"JUNGLE", "minecraft:jungle_leaves", "minecraft:jungle_log"},
				{"ACACIA", "minecraft:acacia_leaves", "minecraft:acacia_log"},
				{"DARK_OAK", "minecraft:dark_oak_leaves", "minecraft:dark_oak_log"},
				{"CHERRY", "minecraft:cherry_leaves", "minecraft:cherry_log"},
				{"MANGROVE", "minecraft:mangrove_leaves", "minecraft:mangrove_log"},
				{"PALE_OAK", "minecraft:pale_oak_leaves", "minecraft:pale_oak_log"},
		};
		IDhApiBlockStateWrapper fallbackLeaves = require(levelWrapper, "minecraft:oak_leaves");
		IDhApiBlockStateWrapper fallbackLog = require(levelWrapper, "minecraft:oak_log");
		for (String[] row : treeBlocks)
		{
			BiomeProfile.TreeType type = BiomeProfile.TreeType.valueOf(row[0]);
			this.leavesByTree.put(type, optional(levelWrapper, row[1], fallbackLeaves));
			this.logByTree.put(type, optional(levelWrapper, row[2], fallbackLog));
		}
	}

	private static IDhApiBlockStateWrapper require(IDhApiLevelWrapper levelWrapper, String id) throws IOException
	{
		return DhApi.Delayed.wrapperFactory.getDefaultBlockStateWrapper(id, levelWrapper);
	}

	private static IDhApiBlockStateWrapper optional(IDhApiLevelWrapper levelWrapper, String id, IDhApiBlockStateWrapper fallback)
	{
		try
		{
			return DhApi.Delayed.wrapperFactory.getDefaultBlockStateWrapper(id, levelWrapper);
		}
		catch (IOException | RuntimeException e)
		{
			InstantHorizonsMod.LOGGER.warn("[IH] block [" + id + "] unresolvable ("
					+ e.getMessage() + "); using fallback " + fallback);
			return fallback;
		}
	}



	public IDhApiBlockStateWrapper cap(BiomeProfile.Cap cap)
	{
		return switch (cap)
		{
			case GRASS -> this.grass;
			case SAND -> this.sand;
			case RED_SAND -> this.redSand;
			case TERRACOTTA -> this.terracotta;
			case SNOW_BLOCK -> this.snowBlock;
			case STONE -> this.stone;
			case GRAVEL -> this.gravel;
			case MYCELIUM -> this.mycelium;
			case MUD -> this.mud;
		};
	}

	/** @param depth water depth in blocks (sea level - floor), for DEPTH_SAND_GRAVEL */
	public IDhApiBlockStateWrapper floor(BiomeProfile.Floor floor, int depth)
	{
		return switch (floor)
		{
			case SAND -> this.sand;
			case GRAVEL -> this.gravel;
			// vanilla temperate ocean floors stay sandy well past snorkeling
			// depth; gravel only takes over in the deep-ocean basin (iter02:
			// a 12-block threshold put bright gravel under most of the ocean)
			case DEPTH_SAND_GRAVEL -> (depth <= 24) ? this.sand : this.gravel;
			case STONE -> this.stone;
			case DIRT -> this.dirt;
			case MUD -> this.mud;
		};
	}

	public IDhApiBlockStateWrapper band(BiomeProfile.Band band)
	{
		return switch (band)
		{
			case NONE -> null;
			case SANDSTONE -> this.sandstone;
			case TERRACOTTA -> this.terracotta;
		};
	}

	public IDhApiBlockStateWrapper leaves(BiomeProfile.TreeType type) { return this.leavesByTree.get(type); }
	public IDhApiBlockStateWrapper log(BiomeProfile.TreeType type) { return this.logByTree.get(type); }
}
