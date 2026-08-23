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
package dev.instanthorizons.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;

/**
 * Server-side Minecraft API shims for the MC 1.21.9/1.21.10 (mojmap) family:
 * on top of the 1.21.2+ family, 1.21.9 moved the world spawn behind
 * getRespawnData() (like 26.x); ResourceKey still says location().
 * See the mc26x overlay for the mechanism description.
 */
public final class McCompat
{
	private McCompat() { }

	/** inclusive lowest block Y (vanilla overworld: -64) */
	public static int minY(ServerLevel level) { return level.getMinY(); }

	/** inclusive highest block Y (vanilla overworld: 319; 1.21.2+ getMaxY is inclusive) */
	public static int maxYInclusive(ServerLevel level) { return level.getMaxY(); }

	public static int seaLevel(ServerLevel level) { return level.getSeaLevel(); }

	public static BlockPos spawnPos(ServerLevel level) { return level.getRespawnData().pos(); }

	/** registry id path, e.g. "dark_forest" */
	public static String keyPath(ResourceKey<?> key) { return key.location().getPath(); }

	/** full registry id string, e.g. "minecraft:overworld" (for log messages) */
	public static String keyId(ResourceKey<?> key) { return key.location().toString(); }

	/** per-position snow/ice test (1.21.2+ threads the sea level through explicitly) */
	public static boolean coldEnoughToSnow(Biome biome, BlockPos pos, int seaLevel)
	{
		return biome.coldEnoughToSnow(pos, seaLevel);
	}
}
