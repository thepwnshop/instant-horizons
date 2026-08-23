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
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelLoadEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import dev.instanthorizons.compat.McCompat;
import net.fabricmc.api.ModInitializer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Entry point. Binds the Distant Horizons level-load event and registers an
 * {@link dev.instanthorizons.InstantHorizonsWorldGenerator} for each vanilla
 * overworld server level.
 *
 * <p>Registration is per level (Stage 0.4 spike): {@code DhApiLevelLoadEvent}
 * fires synchronously during level load, well inside the ~500 ms window before
 * DH picks a generator for the level's world gen queue. Levels we do not
 * register for (nether/end, client-side level wrappers) fall back to DH's own
 * BatchGenerator.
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

		LOGGER.info("[IH] initializing (DH API "
				+ DhApi.getApiMajorVersion() + "." + DhApi.getApiMinorVersion() + "." + DhApi.getApiPatchVersion()
				+ ", DH mod " + DhApi.getModVersion() + ")");

		DhApi.events.bind(DhApiLevelLoadEvent.class, new DhApiLevelLoadEvent()
		{
			@Override
			public void onLevelLoad(DhApiEventParam<EventParam> event)
			{
				String levelName = event.value.levelWrapper.getDhIdentifier();

				// Only the vanilla overworld, and only server-side level wrappers
				// (on an integrated server the event also fires for the client
				// level wrapper; world gen is driven by the server level).
				if (!(event.value.levelWrapper.getWrappedMcObject() instanceof ServerLevel serverLevel))
				{
					LOGGER.info("[IH] skipping non-server level [" + levelName + "]");
					return;
				}
				if (serverLevel.dimension() != Level.OVERWORLD)
				{
					LOGGER.info("[IH] skipping non-overworld level [" + levelName + "] (DH's own generator handles it)");
					return;
				}

				// task 3.4: config is re-read on every level load so edits
				// apply on the next world (re)join without a game restart
				InstantHorizonsConfig config = InstantHorizonsConfig.load();
				if (!config.enabled)
				{
					LOGGER.info("[IH] disabled in config/instant-horizons.json (enabled: false); NOT registering for level ["
							+ levelName + "] - Distant Horizons' own generator will handle it");
					return;
				}

				// task 3.3: stand down on non-vanilla worldgen rather than
				// paint terrain that would not match the real world
				String nonVanillaReason = VanillaWorldgenCheck.nonVanillaReason(serverLevel);
				if (nonVanillaReason != null)
				{
					LOGGER.info("[IH] standing down on level [" + levelName + "]: " + nonVanillaReason
							+ ". Distant Horizons' own generator will handle this world;"
							+ " Instant Horizons only accelerates vanilla overworld terrain (see README).");
					return;
				}

				InstantHorizonsWorldGenerator generator = new InstantHorizonsWorldGenerator(event.value.levelWrapper, serverLevel, config);
				DhApiResult<Void> result = DhApi.worldGenOverrides.registerWorldGeneratorOverride(event.value.levelWrapper, generator);
				if (result.success)
				{
					LOGGER.info("[IH] registered world generator override for level [" + levelName + "]"
							+ " (seed [" + serverLevel.getSeed() + "], seaLevel [" + McCompat.seaLevel(serverLevel) + "],"
							+ " y [" + McCompat.minY(serverLevel) + ".." + McCompat.maxYInclusive(serverLevel) + "],"
							+ " spawn [" + McCompat.spawnPos(serverLevel).getX() + "," + McCompat.spawnPos(serverLevel).getZ() + "],"
							+ " config " + config + ")");
				}
				else
				{
					LOGGER.error("[IH] FAILED to register world generator override for level [" + levelName + "]: " + result.message);
				}
			}
		});
	}
}
