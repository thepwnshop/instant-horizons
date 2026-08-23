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
 * Client-side Minecraft API shims for the MC 1.21.11 (mojmap) family (dev-only
 * screenshot automation; nothing here runs for normal players). client-side identical to the
 * 1.21.9 family (downscale int on the named grab, Window.handle()).
 */
public final class McClientCompat
{
	private McClientCompat() { }

	// classic gamerule ids
	public static final String CMD_NO_FEEDBACK = "gamerule sendCommandFeedback false";
	public static final String CMD_FREEZE_TIME = "gamerule doDaylightCycle false";
	public static final String CMD_FREEZE_WEATHER = "gamerule doWeatherCycle false";

	public static void teleport(MinecraftServer server, ServerPlayer player,
			double x, double y, double z, float yaw, float pitch)
	{
		player.teleportTo(server.overworld(), x, y, z, Set.of(), yaw, pitch, false);
	}

	/** named screenshot into the game dir (screenshots/ subfolder) */
	public static void grabScreenshot(Minecraft mc, String fileName, Consumer<Component> callback)
	{
		Screenshot.grab(mc.gameDirectory, fileName, mc.getMainRenderTarget(), 1, callback);
	}

	/** timestamped screenshot */
	public static void grabScreenshot(Minecraft mc, Consumer<Component> callback)
	{
		Screenshot.grab(mc.gameDirectory, mc.getMainRenderTarget(), callback);
	}

	public static long windowHandle(Minecraft mc) { return mc.getWindow().handle(); }

	/** hide the whole HUD for clean captures; the F1 flag is a public option field */
	public static void hideHud(Minecraft mc)
	{
		mc.options.hideGui = true;
		InstantHorizonsMod.LOGGER.info("[IH] auto-screenshot: HUD hidden for capture");
	}
}
