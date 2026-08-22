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

import net.fabricmc.api.ModInitializer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Entry point. Binds the Distant Horizons level-load event and registers an
 * {@link dev.instanthorizons.InstantHorizonsWorldGenerator} for each vanilla
 * overworld server level.
 */
public class InstantHorizonsMod implements ModInitializer
{
	public static final Logger LOGGER = LogManager.getLogger("instant-horizons");

	@Override
	public void onInitialize()
	{
		if (Boolean.getBoolean("instanthorizons.disable"))
		{
			LOGGER.info("[IH] disabled via -Dinstanthorizons.disable=true; NOT registering any world generator override (control run)");
			return;
		}
		LOGGER.info("[IH] initializing");
	}
}
