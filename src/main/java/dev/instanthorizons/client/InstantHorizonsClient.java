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

import net.fabricmc.api.ClientModInitializer;

/**
 * Client entry point. Only hosts the dev-only automated screenshot capture
 * (enabled with {@code -Dinstanthorizons.autoScreenshot=<secs>}); the mod
 * itself is fully server-side (or integrated-server-side in singleplayer).
 */
public class InstantHorizonsClient implements ClientModInitializer
{
	@Override
	public void onInitializeClient()
	{
		// screenshot automation is added in task 1.4
	}
}
