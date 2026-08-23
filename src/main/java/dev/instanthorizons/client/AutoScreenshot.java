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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Dev-only screenshot automation (Stage 1 task 1.4b, extended for the Stage 2
 * visual eval harness), enabled with {@code -Dinstanthorizons.autoScreenshot=<secs>}.
 *
 * <p><b>Script mode (Stage 2):</b> {@code -Dinstanthorizons.autoScreenshotScript=<file>}
 * points at a text file with one vantage per line:
 * <pre>  label x y z yaw pitch [night]</pre>
 * (blank lines and {@code #} comments ignored). After world join the player is
 * put in spectator, the GUI is hidden, time is locked to noon and weather to
 * clear; then for each vantage the player is teleported, the configured settle
 * time passes (first vantage: the {@code autoScreenshot} value, so the LODs can
 * stream in from the database; later vantages:
 * {@code -Dinstanthorizons.autoScreenshotSettleSecs}, default 12), one
 * screenshot named {@code <label>.png} is captured, and after the last vantage
 * the client quits. A {@code night} flag sets time to midnight for that
 * vantage (and back to noon after).
 *
 * <p><b>Legacy mode (Stage 1):</b> without a script file the old behavior is
 * kept: optional single {@code autoScreenshotVantage=x,y,z,yaw,pitch}, three
 * timestamped captures {@code autoScreenshotIntervalMs} apart, then quit.
 */
public final class AutoScreenshot
{
	private static final Logger LOGGER = InstantHorizonsMod.LOGGER;

	private static final int LEGACY_EXTRA_SHOTS = 2;
	private static final long LEGACY_EXTRA_SHOT_INTERVAL_MS = Long.getLong("instanthorizons.autoScreenshotIntervalMs", 15_000);

	private record Vantage(String label, double x, double y, double z, float yaw, float pitch, boolean night) { }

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

		String scriptPath = System.getProperty("instanthorizons.autoScreenshotScript");
		Runnable job = (scriptPath != null)
				? () -> runScript(firstShotDelayMs, scriptPath)
				: () -> runLegacy(firstShotDelayMs);
		Thread thread = new Thread(job, "InstantHorizons-AutoScreenshot");
		thread.setDaemon(true);
		thread.start();
		LOGGER.info("[IH] auto-screenshot armed"
				+ (scriptPath != null ? " (script mode: " + scriptPath + ")" : " (legacy mode)")
				+ ", first settle " + (firstShotDelayMs / 1000.0) + "s");
	}



	//=============//
	// script mode //
	//=============//

	private static void runScript(long firstSettleMs, String scriptPath)
	{
		try
		{
			List<Vantage> vantages = parseScript(Path.of(scriptPath));
			if (vantages.isEmpty())
			{
				LOGGER.error("[IH] auto-screenshot: script [" + scriptPath + "] contains no vantages; quitting client");
				quit(Minecraft.getInstance());
				return;
			}

			long settleMs = Long.getLong("instanthorizons.autoScreenshotSettleSecs", 12) * 1000L;

			Minecraft mc = waitForWorldJoin();
			forceCaptureSize(mc);
			hideHud(mc);
			MinecraftServer server = mc.getSingleplayerServer();
			if (server == null)
			{
				LOGGER.error("[IH] auto-screenshot: no integrated server (script mode needs singleplayer); quitting");
				quit(mc);
				return;
			}

			// deterministic conditions: spectator (minimal HUD), locked noon,
			// clear weather, no command-feedback chat toasts in the captures
			runServer(server, () -> {
				for (ServerPlayer player : server.getPlayerList().getPlayers())
				{
					player.setGameMode(GameType.SPECTATOR);
				}
				// MC 26.2 gamerule ids (renamed from sendCommandFeedback/doDaylightCycle/doWeatherCycle)
				command(server, "gamerule send_command_feedback false");
				command(server, "gamerule advance_time false");
				command(server, "gamerule advance_weather false");
				command(server, "weather clear");
				command(server, "time set noon");
			});

			boolean lastWasNight = false;
			for (int i = 0; i < vantages.size(); i++)
			{
				Vantage v = vantages.get(i);
				boolean timeChanged = (v.night != lastWasNight);
				lastWasNight = v.night;
				runServer(server, () -> {
					if (timeChanged) { command(server, v.night ? "time set midnight" : "time set noon"); }
					for (ServerPlayer player : server.getPlayerList().getPlayers())
					{
						player.teleportTo(server.overworld(), v.x, v.y, v.z, Set.of(), v.yaw, v.pitch, false);
					}
				});
				LOGGER.info("[IH] auto-screenshot: vantage [" + v.label + "] at ["
						+ v.x + "," + v.y + "," + v.z + "] yaw [" + v.yaw + "] pitch [" + v.pitch + "]"
						+ (v.night ? " (night)" : ""));

				Thread.sleep(i == 0 ? firstSettleMs : settleMs);

				final String fileName = v.label + ".png";
				CountDownLatch latch = new CountDownLatch(1);
				mc.execute(() ->
						Screenshot.grab(
								mc.gameDirectory,
								fileName,
								mc.gameRenderer.mainRenderTarget(),
								1,
								component -> {
									LOGGER.info("[IH] auto-screenshot: " + component.getString());
									latch.countDown();
								}));
				if (!latch.await(30, TimeUnit.SECONDS))
				{
					LOGGER.error("[IH] auto-screenshot: capture [" + v.label + "] never completed");
				}
			}

			// give the async png writes a moment, then quit
			Thread.sleep(3_000);
			LOGGER.info("[IH] auto-screenshot: " + vantages.size() + " captures done, stopping the client");
			quit(mc);
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
		}
		catch (Throwable t)
		{
			LOGGER.error("[IH] auto-screenshot failed", t);
			try { quit(Minecraft.getInstance()); } catch (Throwable ignored) { }
		}
	}

	/**
	 * Optional {@code -Dinstanthorizons.captureSize=<width>x<height>}: force the
	 * client window (and therefore the screenshot framebuffer) to an exact size.
	 * Needed because the headless ssh session's virtual desktop is ~1024x768 and
	 * Windows clamps decorated resizable windows to roughly that (the
	 * SM_CXMAXTRACK / SM_CYMAXTRACK limit), which capped earlier captures at
	 * 1028x749. Borderless fixed-size windows are exempt from the clamp, so the
	 * frame is stripped before the resize.
	 */
	private static void forceCaptureSize(Minecraft mc) throws InterruptedException
	{
		String size = System.getProperty("instanthorizons.captureSize");
		if (size == null) { return; }
		final int width;
		final int height;
		try
		{
			String[] parts = size.toLowerCase().split("x");
			width = Integer.parseInt(parts[0].trim());
			height = Integer.parseInt(parts[1].trim());
		}
		catch (Exception e)
		{
			LOGGER.error("[IH] bad -Dinstanthorizons.captureSize value [" + size + "], expected <width>x<height>");
			return;
		}

		CountDownLatch latch = new CountDownLatch(1);
		mc.execute(() -> {
			long handle = mc.getWindow().handle();
			org.lwjgl.glfw.GLFW.glfwSetWindowAttrib(handle, org.lwjgl.glfw.GLFW.GLFW_DECORATED, org.lwjgl.glfw.GLFW.GLFW_FALSE);
			org.lwjgl.glfw.GLFW.glfwSetWindowAttrib(handle, org.lwjgl.glfw.GLFW.GLFW_RESIZABLE, org.lwjgl.glfw.GLFW.GLFW_FALSE);
			org.lwjgl.glfw.GLFW.glfwSetWindowPos(handle, 0, 0);
			org.lwjgl.glfw.GLFW.glfwSetWindowSize(handle, width, height);
			latch.countDown();
		});
		latch.await(15, TimeUnit.SECONDS);
		Thread.sleep(1_000);
		LOGGER.info("[IH] auto-screenshot: capture size requested [" + width + "x" + height
				+ "], framebuffer now [" + mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight() + "]");
	}

	/**
	 * Hide the whole HUD (chat included) for clean captures, same as pressing F1.
	 * MC 26.2 keeps the flag in {@code Hud.isHidden} with no public setter, so a
	 * reflective write is used (dev-run-only tooling, unobfuscated names); if that
	 * ever breaks, the startup chat (DH's GC and renderer warnings) is cleared
	 * instead so it cannot sit in the first ~10 s of frames.
	 */
	private static void hideHud(Minecraft mc)
	{
		mc.execute(() -> {
			try
			{
				java.lang.reflect.Field field = net.minecraft.client.gui.Hud.class.getDeclaredField("isHidden");
				field.setAccessible(true);
				field.setBoolean(mc.gui.hud, true);
				LOGGER.info("[IH] auto-screenshot: HUD hidden for capture");
			}
			catch (Throwable t)
			{
				LOGGER.warn("[IH] auto-screenshot: could not hide HUD (" + t + "), clearing chat instead");
				mc.gui.hud.getChat().clearMessages(true);
			}
		});
	}

	private static List<Vantage> parseScript(Path path) throws Exception
	{
		List<Vantage> vantages = new ArrayList<>();
		for (String line : Files.readAllLines(path))
		{
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) { continue; }
			String[] p = trimmed.split("\\s+");
			if (p.length < 6)
			{
				LOGGER.error("[IH] auto-screenshot: bad vantage line [" + line + "], expected: label x y z yaw pitch [night]");
				continue;
			}
			vantages.add(new Vantage(
					p[0],
					Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]),
					Float.parseFloat(p[4]), Float.parseFloat(p[5]),
					p.length > 6 && p[6].equalsIgnoreCase("night")));
		}
		return vantages;
	}

	/** run on the server thread and wait for completion (teleports/commands must land before the settle sleep starts) */
	private static void runServer(MinecraftServer server, Runnable task) throws InterruptedException
	{
		CountDownLatch latch = new CountDownLatch(1);
		server.execute(() -> {
			try { task.run(); }
			finally { latch.countDown(); }
		});
		latch.await(15, TimeUnit.SECONDS);
	}

	private static void command(MinecraftServer server, String cmd)
	{
		server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), cmd);
	}

	private static Minecraft waitForWorldJoin() throws InterruptedException
	{
		Minecraft mc;
		while ((mc = Minecraft.getInstance()) == null) { Thread.sleep(500); }
		while (mc.level == null || mc.player == null) { Thread.sleep(500); }
		LOGGER.info("[IH] auto-screenshot: world joined");
		return mc;
	}

	private static void quit(Minecraft mc)
	{
		if (mc != null) { mc.execute(mc::stop); }
	}



	//====================//
	// legacy Stage1 mode //
	//====================//

	private static void runLegacy(long firstShotDelayMs)
	{
		try
		{
			Minecraft mc = waitForWorldJoin();
			LOGGER.info("[IH] auto-screenshot: waiting " + (firstShotDelayMs / 1000.0) + "s");

			// Optional vantage: -Dinstanthorizons.autoScreenshotVantage=x,y,z,yaw,pitch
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

			for (int shot = 0; shot <= LEGACY_EXTRA_SHOTS; shot++)
			{
				final int shotNumber = shot;
				final Minecraft mcFinal = mc;
				mcFinal.execute(() ->
						Screenshot.grab(
								mcFinal.gameDirectory,
								mcFinal.gameRenderer.mainRenderTarget(),
								component -> LOGGER.info("[IH] auto-screenshot #" + shotNumber + ": " + component.getString())));
				if (shot < LEGACY_EXTRA_SHOTS) { Thread.sleep(LEGACY_EXTRA_SHOT_INTERVAL_MS); }
			}

			Thread.sleep(3_000);
			LOGGER.info("[IH] auto-screenshot: captures done, stopping the client");
			quit(mc);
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
