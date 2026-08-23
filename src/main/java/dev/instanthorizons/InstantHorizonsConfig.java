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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Minimal v0.1 config (Stage 3 task 3.4): plain JSON at
 * {@code config/instant-horizons.json}, parsed with the Gson that ships inside
 * Minecraft itself (no new dependencies), re-read on every level load so edits
 * apply on the next world (re)join without restarting the game. File-only for
 * v0.1 - no config screen.
 *
 * <p>Unknown fields are ignored; a missing file is created with the defaults;
 * a malformed file logs one error and the defaults are used (the user's file
 * is left untouched for them to fix).
 */
public final class InstantHorizonsConfig
{
	/**
	 * Master kill-switch. {@code false} = never register a DH world generator;
	 * Distant Horizons behaves exactly as if Instant Horizons were not
	 * installed.
	 */
	public boolean enabled = true;

	/**
	 * How far out (in chunks, Chebyshev distance from the nearest player - or
	 * the world spawn when nobody is online) Instant Horizons claims terrain.
	 * Sections beyond the cap are submitted as empty air instead of terrain.
	 * The default (512) matches the largest DH render distance the v0.1 demo
	 * targets.
	 */
	public int maxGenerationDistanceChunks = 512;

	/** Statistical vegetation (distant forest canopies). {@code false} = bare terrain. */
	public boolean vegetation = true;

	/**
	 * Distant structures (villages, ocean monuments, desert pyramids, jungle
	 * temples, pillager outposts, woodland mansions) rendered as statistical
	 * templates at their seed-exact positions. {@code false} = terrain only.
	 */
	public boolean structures = true;



	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final String FILE_NAME = "instant-horizons.json";

	/**
	 * Load {@code config/instant-horizons.json}, creating it with defaults on
	 * first run. Never throws: any I/O or parse problem logs one line and
	 * returns defaults.
	 */
	public static InstantHorizonsConfig load()
	{
		Path path = FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
		try
		{
			if (!Files.exists(path))
			{
				InstantHorizonsConfig defaults = new InstantHorizonsConfig();
				Files.createDirectories(path.getParent());
				Files.writeString(path, GSON.toJson(defaults) + System.lineSeparator());
				InstantHorizonsMod.LOGGER.info("[IH] wrote default config to [" + path + "]");
				return defaults;
			}

			InstantHorizonsConfig config = GSON.fromJson(Files.readString(path), InstantHorizonsConfig.class);
			if (config == null) // empty file
			{
				config = new InstantHorizonsConfig();
			}
			if (config.maxGenerationDistanceChunks < 1)
			{
				InstantHorizonsMod.LOGGER.warn("[IH] config maxGenerationDistanceChunks ["
						+ config.maxGenerationDistanceChunks + "] is below 1; clamping to 1");
				config.maxGenerationDistanceChunks = 1;
			}
			return config;
		}
		catch (IOException | RuntimeException e) // RuntimeException covers Gson's JsonSyntaxException
		{
			InstantHorizonsMod.LOGGER.error("[IH] could not read config [" + path
					+ "] (" + e.getMessage() + "); using defaults. The file was left untouched.");
			return new InstantHorizonsConfig();
		}
	}

	@Override
	public String toString()
	{
		return "enabled [" + this.enabled + "] maxGenerationDistanceChunks ["
				+ this.maxGenerationDistanceChunks + "] vegetation [" + this.vegetation
				+ "] structures [" + this.structures + "]";
	}
}
