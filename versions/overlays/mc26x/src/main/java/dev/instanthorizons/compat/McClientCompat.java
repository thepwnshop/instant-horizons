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

import dev.instanthorizons.InstantHorizonsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Set;
import java.util.function.Consumer;

/**
 * Client-side Minecraft API shims for the MC 26.x family (dev-only screenshot
 * automation; nothing here runs for normal players). See McCompat for the
 * overlay mechanism.
 */
public final class McClientCompat
{
	private McClientCompat() { }

	// MC 26.2 gamerule ids (renamed from sendCommandFeedback/doDaylightCycle/doWeatherCycle)
	public static final String CMD_NO_FEEDBACK = "gamerule send_command_feedback false";
	public static final String CMD_FREEZE_TIME = "gamerule advance_time false";
	public static final String CMD_FREEZE_WEATHER = "gamerule advance_weather false";

	public static void teleport(MinecraftServer server, ServerPlayer player,
			double x, double y, double z, float yaw, float pitch)
	{
		player.teleportTo(server.overworld(), x, y, z, Set.of(), yaw, pitch, false);
	}

	/** named screenshot into the game dir (screenshots/ subfolder) */
	public static void grabScreenshot(Minecraft mc, String fileName, Consumer<Component> callback)
	{
		Screenshot.grab(mc.gameDirectory, fileName, mc.gameRenderer.mainRenderTarget(), 1, callback);
	}

	/** timestamped screenshot */
	public static void grabScreenshot(Minecraft mc, Consumer<Component> callback)
	{
		Screenshot.grab(mc.gameDirectory, mc.gameRenderer.mainRenderTarget(), callback);
	}

	public static long windowHandle(Minecraft mc) { return mc.getWindow().handle(); }

	/**
	 * Hide the whole HUD (chat included) for clean captures, same as pressing F1.
	 * MC 26.2 keeps the flag in {@code Hud.isHidden} with no public setter, so a
	 * reflective write is used (dev-run-only tooling, unobfuscated names); if that
	 * ever breaks, the startup chat (DH's GC and renderer warnings) is cleared
	 * instead so it cannot sit in the first ~10 s of frames.
	 */
	public static void hideHud(Minecraft mc)
	{
		try
		{
			java.lang.reflect.Field field = net.minecraft.client.gui.Hud.class.getDeclaredField("isHidden");
			field.setAccessible(true);
			field.setBoolean(mc.gui.hud, true);
			InstantHorizonsMod.LOGGER.info("[IH] auto-screenshot: HUD hidden for capture");
		}
		catch (Throwable t)
		{
			InstantHorizonsMod.LOGGER.warn("[IH] auto-screenshot: could not hide HUD (" + t + "), clearing chat instead");
			mc.gui.hud.getChat().clearMessages(true);
		}
	}
}
