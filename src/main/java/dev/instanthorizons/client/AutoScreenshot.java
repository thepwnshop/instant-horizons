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
package dev.instanthorizons.client;

import dev.instanthorizons.InstantHorizonsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.apache.logging.log4j.Logger;

import java.util.Set;

/**
 * Dev-only screenshot automation (task 1.4b), enabled with
 * {@code -Dinstanthorizons.autoScreenshot=<secs>}.
 *
 * <p>A daemon thread waits for the client to join a world (level + player
 * non-null), then after {@code <secs>} seconds captures a screenshot, takes
 * two more at +15 s intervals (letting DH LODs stream in between shots), and
 * quits the client. Captures run on the render thread via
 * {@link Minecraft#execute} and use the same
 * {@code Screenshot.grab(gameDir, mainRenderTarget, ...)} call as vanilla F2;
 * files land in the run directory's {@code screenshots/} folder.
 */
public final class AutoScreenshot
{
	private static final Logger LOGGER = InstantHorizonsMod.LOGGER;

	private static final int EXTRA_SHOTS = 2;
	private static final long EXTRA_SHOT_INTERVAL_MS = Long.getLong("instanthorizons.autoScreenshotIntervalMs", 15_000);

	private AutoScreenshot() { }

	public static void startIfEnabled()
	{
		String secsProperty = System.getProperty("instanthorizons.autoScreenshot");
		if (secsProperty == null) { return; }
		long firstShotDelayMs;
		try
		{
			firstShotDelayMs = (long) (Double.parseDouble(secsProperty) * 1000.0);
		}
		catch (NumberFormatException e)
		{
			LOGGER.error("[IH] bad -Dinstanthorizons.autoScreenshot value [" + secsProperty + "], expected seconds");
			return;
		}

		Thread thread = new Thread(() -> run(firstShotDelayMs), "InstantHorizons-AutoScreenshot");
		thread.setDaemon(true);
		thread.start();
		LOGGER.info("[IH] auto-screenshot armed: first capture " + (firstShotDelayMs / 1000.0) + "s after world join, "
				+ EXTRA_SHOTS + " more every " + (EXTRA_SHOT_INTERVAL_MS / 1000) + "s, then quit");
	}

	private static void run(long firstShotDelayMs)
	{
		try
		{
			// wait for the client instance, then for a joined world
			Minecraft mc;
			while ((mc = Minecraft.getInstance()) == null) { Thread.sleep(500); }
			while (mc.level == null || mc.player == null) { Thread.sleep(500); }
			LOGGER.info("[IH] auto-screenshot: world joined, waiting " + (firstShotDelayMs / 1000.0) + "s");

			// Optional vantage: -Dinstanthorizons.autoScreenshotVantage=x,y,z,yaw,pitch
			// puts the (singleplayer) player into spectator at a fixed pose so the
			// captures actually show the horizon instead of the spawn forest floor.
			String vantage = System.getProperty("instanthorizons.autoScreenshotVantage");
			if (vantage != null)
			{
				String[] parts = vantage.split(",");
				double x = Double.parseDouble(parts[0]);
				double y = Double.parseDouble(parts[1]);
				double z = Double.parseDouble(parts[2]);
				float yaw = Float.parseFloat(parts[3]);
				float pitch = Float.parseFloat(parts[4]);
				MinecraftServer server = mc.getSingleplayerServer();
				if (server != null)
				{
					server.execute(() -> {
						for (ServerPlayer player : server.getPlayerList().getPlayers())
						{
							player.setGameMode(GameType.SPECTATOR);
							player.teleportTo(server.overworld(), x, y, z, Set.of(), yaw, pitch, false);
						}
						LOGGER.info("[IH] auto-screenshot: vantage set to [" + vantage + "] (spectator)");
					});
				}
			}
			Thread.sleep(firstShotDelayMs);

			for (int shot = 0; shot <= EXTRA_SHOTS; shot++)
			{
				final int shotNumber = shot;
				final Minecraft mcFinal = mc;
				mcFinal.execute(() ->
						Screenshot.grab(
								mcFinal.gameDirectory,
								mcFinal.gameRenderer.mainRenderTarget(),
								component -> LOGGER.info("[IH] auto-screenshot #" + shotNumber + ": " + component.getString())));
				if (shot < EXTRA_SHOTS) { Thread.sleep(EXTRA_SHOT_INTERVAL_MS); }
			}

			// give the async png write a moment, then quit
			Thread.sleep(3_000);
			LOGGER.info("[IH] auto-screenshot: captures done, stopping the client");
			mc.execute(mc::stop);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
		}
		catch (Throwable t)
		{
			LOGGER.error("[IH] auto-screenshot failed", t);
		}
	}
}
