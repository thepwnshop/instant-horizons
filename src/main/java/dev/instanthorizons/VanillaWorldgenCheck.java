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

import dev.instanthorizons.compat.McCompat;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.Set;

/**
 * Non-vanilla worldgen detection (Stage 3 task 3.3): Instant Horizons only
 * knows how to reproduce terrain shaped by the vanilla overworld noise
 * pipeline, so anything else must make the mod stand down rather than paint a
 * horizon that will not match the real world.
 *
 * <p>Three checks, cheapest first:
 * <ol>
 * <li><b>Generator class</b> - must be exactly the vanilla
 *     {@link NoiseBasedChunkGenerator} (superflat, debug and modded generator
 *     types fail here).</li>
 * <li><b>Noise-settings key</b> - the generator's
 *     {@link NoiseGeneratorSettings} holder must be registered under a vanilla
 *     overworld key ({@code minecraft:overworld} / {@code large_biomes} /
 *     {@code amplified} - all three drive terrain through the same router our
 *     sampler reads, so all three are supported).</li>
 * <li><b>Density fingerprint</b> - worldgen datapacks (e.g. Terralith)
 *     typically KEEP the {@code minecraft:overworld} key and override the
 *     json behind it, so key equality proves nothing. Instead, a reference
 *     {@link RandomState} is built from the game's own built-in (code-side,
 *     datapack-independent) registries via {@link VanillaRegistries} with the
 *     level's seed, and {@code finalDensity} is evaluated at a fixed probe
 *     grid on both routers. Any mismatch means the effective density-function
 *     DAG differs from vanilla - regardless of which json file (noise
 *     settings, referenced density function, or noise parameters) a datapack
 *     modified.</li>
 * </ol>
 *
 * <p>The check is deliberately fail-closed: if it cannot be evaluated (e.g. a
 * future MC version moves {@code VanillaRegistries}), the mod stands down  - 
 * "no far terrain from us" is always safer than "wrong far terrain".
 */
public final class VanillaWorldgenCheck
{
	private static final Set<ResourceKey<NoiseGeneratorSettings>> VANILLA_OVERWORLD_KEYS = Set.of(
			NoiseGeneratorSettings.OVERWORLD,
			NoiseGeneratorSettings.LARGE_BIOMES,
			NoiseGeneratorSettings.AMPLIFIED);

	/** probe coordinates (blocks); spans far-field x/z and the full build height */
	private static final int[] PROBE_XZ = {-7907, -1013, 0, 997, 8191};
	private static final int[] PROBE_Y = {-60, -32, 0, 63, 128, 200, 316};

	/** finalDensity is deterministic double math - identical DAGs match bit-for-bit; this only absorbs benign float noise */
	private static final double TOLERANCE = 1.0e-6;

	private VanillaWorldgenCheck() { }

	/**
	 * @return {@code null} when the level's worldgen is vanilla (safe to
	 *         register), otherwise a human-readable reason to stand down
	 */
	public static String nonVanillaReason(ServerLevel level)
	{
		try
		{
			ChunkGenerator generator = level.getChunkSource().getGenerator();
			if (!generator.getClass().equals(NoiseBasedChunkGenerator.class))
			{
				return "chunk generator is [" + generator.getClass().getName() + "], not the vanilla noise generator";
			}

			ResourceKey<NoiseGeneratorSettings> settingsKey =
					((NoiseBasedChunkGenerator) generator).generatorSettings().unwrapKey().orElse(null);
			if (settingsKey == null)
			{
				return "noise settings are inlined (no registry key), so they cannot be vanilla's";
			}
			if (!VANILLA_OVERWORLD_KEYS.contains(settingsKey))
			{
				return "noise settings [" + McCompat.keyId(settingsKey) + "] are not a vanilla overworld preset";
			}

			// build the datapack-independent vanilla reference router for the
			// same preset + seed (VanillaRegistries is generated from code, so
			// datapack overrides never reach it), then fingerprint finalDensity
			HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
			NoiseGeneratorSettings vanillaSettings =
					vanilla.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(settingsKey).value();
			RandomState vanillaState = RandomState.create(
					vanillaSettings, vanilla.lookupOrThrow(Registries.NOISE), level.getSeed());
			DensityFunction expected = vanillaState.router().finalDensity();
			DensityFunction actual = level.getChunkSource().randomState().router().finalDensity();

			for (int x : PROBE_XZ)
			{
				for (int z : PROBE_XZ)
				{
					for (int y : PROBE_Y)
					{
						DensityFunction.SinglePointContext pos = new DensityFunction.SinglePointContext(x, y, z);
						double expectedDensity = expected.compute(pos);
						double actualDensity = actual.compute(pos);
						if (Math.abs(expectedDensity - actualDensity) > TOLERANCE
								|| Double.isNaN(actualDensity) != Double.isNaN(expectedDensity))
						{
							return "the level's density functions differ from vanilla [" + McCompat.keyId(settingsKey)
									+ "] (finalDensity at [" + x + "," + y + "," + z + "] is [" + actualDensity
									+ "], vanilla would be [" + expectedDensity + "]) - a worldgen datapack or mod is active";
						}
					}
				}
			}
			return null; // vanilla
		}
		catch (RuntimeException | LinkageError e)
		{
			// fail closed: unknown is treated as non-vanilla
			return "the vanilla-worldgen check itself failed [" + e + "]";
		}
	}
}
