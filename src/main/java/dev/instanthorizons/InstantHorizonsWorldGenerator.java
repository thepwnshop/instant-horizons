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
import com.seibel.distanthorizons.api.enums.EDhApiDetailLevel;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGeneratorReturnType;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBiomeWrapper;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.override.worldGenerator.IDhApiWorldGenerator;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Generator core (tasks 1.2 + 1.3): for each requested 64x64-data-column
 * section, samples the vanilla noise router's {@code finalDensity} on a coarse
 * stride grid (top-down vertical scan refined by bisection — the method proven
 * by the phase0 stride experiment), bilinearly interpolates surface heights to
 * every column, and emits [stone body, grass/sand top, water fill to sea
 * level, lit air above] through DH's pooled {@code API_DATA_SOURCES} path.
 *
 * <p>The stride is chosen per section from the Chebyshev distance to the
 * nearest player (see {@link #STRIDE_DISTANCE_TABLE}); the speed win lives in
 * the stride, not the detail level (DH always requests data detail 0 for
 * near-field sections, so a coarse-only generator is not an option — Stage 0.4
 * finding).
 *
 * <p>Thread safety: DH calls {@link #generateLod} concurrently from its world
 * gen thread pool (16 threads observed). This class is stateless per call
 * except for lazily-resolved shared wrappers and atomic counters. The shared
 * {@link DensityFunction} is evaluated concurrently, which matches how vanilla
 * itself uses the {@code RandomState} router (climate sampling runs on many
 * worldgen worker threads); the router functions are stateless at compute
 * time.
 */
public class InstantHorizonsWorldGenerator implements IDhApiWorldGenerator
{
	private static final Logger LOGGER = InstantHorizonsMod.LOGGER;

	/** vertical scan step in blocks; the air->solid crossing is refined by bisection (phase0-proven) */
	private static final int VERTICAL_STEP = 8;

	/**
	 * Distance-adaptive stride table (task 1.3, REVISED per Stage 0.4).
	 * <p>
	 * Distance metric: Chebyshev distance in blocks from the section's center
	 * to the nearest online player; when no players are online (e.g. a
	 * headless {@code /dh pregen}), the world spawn point is the reference.
	 * The distance is re-evaluated on every {@code generateLod} call
	 * (stateless — nothing is cached across calls).
	 * <pre>
	 *   distance <= 1024 blocks -> stride  4
	 *   distance <= 2048 blocks -> stride  8
	 *   distance <= 4096 blocks -> stride 16
	 *   beyond                  -> stride 32
	 * </pre>
	 * Strides must be powers of two so the 64-column section divides evenly.
	 * Phase0 accuracy envelope for reference: stride 8 reproduced terrain with
	 * land-only median abs error ~1 block (p90 ~3) vs SURFACE ground truth.
	 */
	/** task 1.2 generator core v0 samples at a fixed stride; task 1.3 sets this to 0 to enable the distance table */
	private static final int FIXED_STRIDE_V0 = 8;

	private static final int[][] STRIDE_DISTANCE_TABLE = {
			{1024, 4},
			{2048, 8},
			{4096, 16},
			{Integer.MAX_VALUE, 32},
	};

	private final IDhApiLevelWrapper levelWrapper;
	private final ServerLevel serverLevel;
	private final DensityFunction finalDensity;

	private final int minY;          // inclusive lowest block Y (e.g. -64)
	private final int maxY;          // inclusive highest block Y (e.g. 319)
	private final int seaLevel;      // e.g. 63 (water surface occupies [minY..seaLevel-1] where terrain is lower)
	/**
	 * top of the emitted air column, relative to minY. DH's level wrappers
	 * report maxHeight=384 for a vanilla overworld and treat it as an absolute
	 * top, giving a relative top of 448; the Stage 0.4 spike emitted exactly
	 * that (with DH's api validation enabled) and DH accepted + rendered it,
	 * so we mirror the convention.
	 */
	private final int airTopRelativeY;

	// stats for the close() summary + verification evidence
	private final AtomicLong generateCallCount = new AtomicLong();
	private final AtomicLong densityEvalCount = new AtomicLong();
	private final AtomicLong sampledColumnCount = new AtomicLong();
	private final AtomicLong busyNanos = new AtomicLong();
	private final ConcurrentHashMap<Integer, AtomicLong> callsByStride = new ConcurrentHashMap<>();

	// lazily created on the first generateLod call (wrapperFactory is a
	// DhApi.Delayed member; generation always runs after DH init)
	private volatile Wrappers wrappers;

	private record Wrappers(
			IDhApiBiomeWrapper biome,
			IDhApiBlockStateWrapper stone,
			IDhApiBlockStateWrapper grass,
			IDhApiBlockStateWrapper sand,
			IDhApiBlockStateWrapper water,
			IDhApiBlockStateWrapper air) { }



	public InstantHorizonsWorldGenerator(IDhApiLevelWrapper levelWrapper, ServerLevel serverLevel)
	{
		this.levelWrapper = levelWrapper;
		this.serverLevel = serverLevel;
		this.finalDensity = serverLevel.getChunkSource().randomState().router().finalDensity();
		this.minY = serverLevel.getMinY();
		this.maxY = serverLevel.getMaxY();
		this.seaLevel = serverLevel.getSeaLevel();
		this.airTopRelativeY = this.levelWrapper.getMaxHeight() - this.levelWrapper.getMinHeight();
	}



	//============//
	// parameters //
	//============//

	/** MUST be 0: DH's request paths always submit detail-0 requests for near-field sections (Stage 0.4). */
	@Override
	public byte getSmallestDataDetailLevel() { return EDhApiDetailLevel.BLOCK.detailLevel; }
	@Override
	public byte getLargestDataDetailLevel() { return (byte) (EDhApiDetailLevel.BLOCK.detailLevel + 12); }

	@Override
	public EDhApiWorldGeneratorReturnType getReturnType() { return EDhApiWorldGeneratorReturnType.API_DATA_SOURCES; }

	/** default off for honest timing; enable with -Dinstanthorizons.apiValidation=true during bring-up */
	@Override
	public boolean runApiValidation() { return Boolean.getBoolean("instanthorizons.apiValidation"); }



	//============//
	// generation //
	//============//

	@Override
	public CompletableFuture<Void> generateLod(
			int chunkPosMinX, int chunkPosMinZ,
			int lodPosX, int lodPosZ, byte detailLevel,
			IDhApiFullDataSource pooledFullDataSource,
			EDhApiDistantGeneratorMode generatorMode,
			ExecutorService worldGeneratorThreadPool,
			Consumer<IDhApiFullDataSource> resultConsumer)
	{
		return CompletableFuture.runAsync(
				() -> this.generateInternal(chunkPosMinX, chunkPosMinZ, detailLevel, pooledFullDataSource, resultConsumer),
				worldGeneratorThreadPool);
	}

	private void generateInternal(
			int chunkPosMinX, int chunkPosMinZ, byte detailLevel,
			IDhApiFullDataSource dataSource,
			Consumer<IDhApiFullDataSource> resultConsumer)
	{
		long startNanos = System.nanoTime();
		Wrappers w = this.resolveWrappers();

		int width = dataSource.getWidthInDataColumns();       // observed: always 64
		int columnBlockWidth = 1 << detailLevel;              // blocks per data column at this detail
		int blockMinX = chunkPosMinX * 16;
		int blockMinZ = chunkPosMinZ * 16;
		int sectionBlockWidth = width * columnBlockWidth;

		// ---- task 1.3: pick the stride from the distance to the nearest player ----
		int stride = this.strideForSection(blockMinX + sectionBlockWidth / 2, blockMinZ + sectionBlockWidth / 2);

		// stride in data-column units; at coarse detail levels never sample finer than one column
		int strideCols = Math.max(1, stride / columnBlockWidth);
		int gridPoints = width / strideCols + 1;              // sample both edges so interpolation never extrapolates

		// ---- stride sampling: surface height per grid point ----
		double[] grid = new double[gridPoints * gridPoints];
		long evalsBefore = this.densityEvalCount.get();       // approximate under concurrency; totals stay exact
		for (int j = 0; j < gridPoints; j++)
		{
			int z = blockMinZ + (j * strideCols * columnBlockWidth);
			for (int i = 0; i < gridPoints; i++)
			{
				int x = blockMinX + (i * strideCols * columnBlockWidth);
				grid[(j * gridPoints) + i] = this.estimateSurface(x, z);
			}
		}
		this.sampledColumnCount.addAndGet((long) gridPoints * gridPoints);

		// ---- fill all width x width columns by bilinear interpolation ----
		int seaRel = this.seaLevel - this.minY;               // first relative Y ABOVE the topmost water block
		ArrayList<DhApiTerrainDataPoint> dataPoints = new ArrayList<>(4);
		for (int x = 0; x < width; x++)
		{
			for (int z = 0; z < width; z++)
			{
				double h = bilinear(grid, gridPoints, (double) x / strideCols, (double) z / strideCols);
				int surfaceY = (int) Math.round(h);
				if (surfaceY < this.minY) { surfaceY = this.minY; }
				if (surfaceY > this.maxY) { surfaceY = this.maxY; }
				int surfaceRel = surfaceY - this.minY;

				dataPoints.clear();
				// stone body below the surface block
				if (surfaceRel > 0)
				{
					dataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, 0, surfaceRel, w.stone, w.biome));
				}
				if (surfaceY < this.seaLevel)
				{
					// submerged: sand cap + water up to sea level
					dataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, surfaceRel, surfaceRel + 1, w.sand, w.biome));
					if (surfaceRel + 1 < seaRel)
					{
						dataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, surfaceRel + 1, seaRel, w.water, w.biome));
					}
					dataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, seaRel, this.airTopRelativeY, w.air, w.biome));
				}
				else
				{
					// dry land: grass cap
					dataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, surfaceRel, surfaceRel + 1, w.grass, w.biome));
					if (surfaceRel + 1 < this.airTopRelativeY)
					{
						dataPoints.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, surfaceRel + 1, this.airTopRelativeY, w.air, w.biome));
					}
				}

				dataSource.setApiDataPointColumn(x, z, dataPoints);
			}
		}

		// DH 3.2.0-b ignores the consumer for API_DATA_SOURCES (it reads the
		// pooled object directly when the future completes); called anyway to
		// match the documented contract.
		resultConsumer.accept(dataSource);

		long callNumber = this.generateCallCount.incrementAndGet();
		this.busyNanos.addAndGet(System.nanoTime() - startNanos);
		this.callsByStride.computeIfAbsent(stride, k -> new AtomicLong()).incrementAndGet();
		if (callNumber == 1 || callNumber % 2000 == 0)
		{
			LOGGER.info("[IH] generateLod #" + callNumber
					+ " blockMin [" + blockMinX + "," + blockMinZ + "] detail [" + detailLevel + "]"
					+ " stride [" + stride + "] gridPoints [" + gridPoints + "x" + gridPoints + "]"
					+ " densityEvalsSoFar [" + (this.densityEvalCount.get() - evalsBefore) + " this call approx, " + this.densityEvalCount.get() + " total]");
		}
	}



	//==================//
	// stride selection //
	//==================//

	/**
	 * Stride in blocks for a section centered at the given block position, per
	 * {@link #STRIDE_DISTANCE_TABLE}. Reference point: nearest online player,
	 * else world spawn.
	 */
	private int strideForSection(int centerBlockX, int centerBlockZ)
	{
		if (FIXED_STRIDE_V0 > 0) { return FIXED_STRIDE_V0; } // task 1.2 core: fixed stride 8; task 1.3 removes this
		long dist = this.chebyshevDistanceToNearestPlayer(centerBlockX, centerBlockZ);
		for (int[] entry : STRIDE_DISTANCE_TABLE)
		{
			if (dist <= entry[0]) { return entry[1]; }
		}
		return STRIDE_DISTANCE_TABLE[STRIDE_DISTANCE_TABLE.length - 1][1];
	}

	private long chebyshevDistanceToNearestPlayer(int blockX, int blockZ)
	{
		long best = Long.MAX_VALUE;
		try
		{
			List<ServerPlayer> players = this.serverLevel.players();
			for (int i = 0; i < players.size(); i++)
			{
				ServerPlayer player = players.get(i);
				long d = Math.max(Math.abs(blockX - (long) player.getBlockX()), Math.abs(blockZ - (long) player.getBlockZ()));
				if (d < best) { best = d; }
			}
		}
		catch (RuntimeException ignored)
		{
			// the player list is mutated on the server thread; on a rare
			// concurrent modification just fall back to the spawn point
			best = Long.MAX_VALUE;
		}
		if (best == Long.MAX_VALUE)
		{
			BlockPos spawn = this.serverLevel.getRespawnData().pos(); // world spawn (MC 26.2 name)
			best = Math.max(Math.abs(blockX - (long) spawn.getX()), Math.abs(blockZ - (long) spawn.getZ()));
		}
		return best;
	}



	//====================//
	// density sampling   //
	//====================//

	/**
	 * Top-down scan of finalDensity at {@link #VERTICAL_STEP}-block steps; the
	 * highest air(<=0) -> solid(>0) transition is refined by bisection to
	 * 1-block precision. Returns the estimated highest solid block Y, or minY
	 * if the column never goes solid. (Copied from the phase0 harness, which
	 * measured ~36 density evals per column, ~75-95k evals/sec/thread.)
	 */
	private double estimateSurface(int x, int z)
	{
		int prevY = this.maxY;
		double prevD = this.sample(x, prevY, z);
		if (prevD > 0)
		{
			return this.maxY; // solid at world top
		}
		int y = this.maxY - VERTICAL_STEP;
		while (true)
		{
			if (y < this.minY) { y = this.minY; }
			double d = this.sample(x, y, z);
			if (d > 0)
			{
				// bisect in (y solid, prevY air]
				int lo = y, hi = prevY;
				while (hi - lo > 1)
				{
					int mid = (lo + hi) >> 1;
					if (this.sample(x, mid, z) > 0) { lo = mid; } else { hi = mid; }
				}
				return lo;
			}
			if (y == this.minY)
			{
				return this.minY; // never solid (deep ocean / void)
			}
			prevY = y;
			y -= VERTICAL_STEP;
		}
	}

	private double sample(int x, int y, int z)
	{
		this.densityEvalCount.incrementAndGet();
		return this.finalDensity.compute(new DensityFunction.SinglePointContext(x, y, z));
	}

	/** Bilinear interpolation of the stride grid at grid-space coords (u, v). */
	private static double bilinear(double[] grid, int gridPoints, double u, double v)
	{
		int i0 = Math.min((int) u, gridPoints - 1);
		int j0 = Math.min((int) v, gridPoints - 1);
		int i1 = Math.min(i0 + 1, gridPoints - 1);
		int j1 = Math.min(j0 + 1, gridPoints - 1);
		double fu = u - i0;
		double fv = v - j0;
		double a = (grid[(j0 * gridPoints) + i0] * (1 - fu)) + (grid[(j0 * gridPoints) + i1] * fu);
		double b = (grid[(j1 * gridPoints) + i0] * (1 - fu)) + (grid[(j1 * gridPoints) + i1] * fu);
		return (a * (1 - fv)) + (b * fv);
	}



	//==========//
	// wrappers //
	//==========//

	private Wrappers resolveWrappers()
	{
		Wrappers w = this.wrappers;
		if (w != null) { return w; }
		synchronized (this)
		{
			if (this.wrappers != null) { return this.wrappers; }
			try
			{
				this.wrappers = new Wrappers(
						DhApi.Delayed.wrapperFactory.getBiomeWrapper("minecraft:plains", this.levelWrapper),
						DhApi.Delayed.wrapperFactory.getDefaultBlockStateWrapper("minecraft:stone", this.levelWrapper),
						DhApi.Delayed.wrapperFactory.getDefaultBlockStateWrapper("minecraft:grass_block", this.levelWrapper),
						DhApi.Delayed.wrapperFactory.getDefaultBlockStateWrapper("minecraft:sand", this.levelWrapper),
						DhApi.Delayed.wrapperFactory.getDefaultBlockStateWrapper("minecraft:water", this.levelWrapper),
						DhApi.Delayed.wrapperFactory.getAirBlockStateWrapper());
				LOGGER.info("[IH] resolved block/biome wrappers via DhApi.Delayed.wrapperFactory");
			}
			catch (IOException e)
			{
				throw new RuntimeException("[IH] failed to resolve block/biome wrappers: " + e.getMessage(), e);
			}
			return this.wrappers;
		}
	}



	//========//
	// events //
	//========//

	@Override
	public void preGeneratorTaskStart() { /* stateless; nothing to clean up */ }

	@Override
	public void close()
	{
		LOGGER.info("[IH] generator closing. calls [" + this.generateCallCount.get() + "]"
				+ " sampledGridColumns [" + this.sampledColumnCount.get() + "]"
				+ " densityEvals [" + this.densityEvalCount.get() + "]"
				+ " busySeconds(sum over threads) [" + String.format("%.1f", this.busyNanos.get() / 1.0e9) + "]"
				+ " callsByStride " + this.callsByStride);
	}
}
