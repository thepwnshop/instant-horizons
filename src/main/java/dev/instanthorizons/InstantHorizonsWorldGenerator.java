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
import dev.instanthorizons.compat.McCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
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
 * stride grid (top-down vertical scan refined by bisection - the method proven
 * by the phase0 stride experiment), samples the climate router's biome on a
 * finer companion grid, bilinearly interpolates surface heights to every
 * column, and emits [stone body, per-biome band/cap/snow (see
 * {@link BiomeProfile}), water fill to sea level, lit air above] through DH's
 * pooled {@code API_DATA_SOURCES} path, tagged with the real per-column biome
 * so DH's client tinting colors the far field correctly.
 *
 * <p>The stride is chosen per section from the Chebyshev distance to the
 * nearest player (see {@link #STRIDE_DISTANCE_TABLE}); the speed win lives in
 * the stride, not the detail level (DH always requests data detail 0 for
 * near-field sections, so a coarse-only generator is not an option - Stage 0.4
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
	 * (stateless - nothing is cached across calls).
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
	private static final int[][] STRIDE_DISTANCE_TABLE = {
			{1024, 4},
			{2048, 8},
			{4096, 16},
			{Integer.MAX_VALUE, 32},
	};

	/**
	 * Biome sampling grid spacing in blocks (task 2.2). Sampled independently
	 * of (and finer than) the height stride because one climate sample costs
	 * roughly half a density eval while a height column costs ~36 of them
	 * (phase0 color pass: biome sampling added 1.4% at stride 8) - so an
	 * 8-block biome grid keeps forest/desert/ocean boundaries reasonably crisp
	 * even in far stride-32 sections at negligible cost.
	 */
	private static final int BIOME_STRIDE_BLOCKS = 8;

	/**
	 * Constant surface offset added to every interpolated height (task 2.3).
	 * finalDensity carries no surface rules, which leaves the zero-crossing a
	 * systematic ~0.66 blocks below the real surface: phase0 measured mean
	 * signed error -0.62, the Stage 1 in-database check -0.66 over 594k
	 * columns. Adding it back centers the signed error on ~0.
	 */
	private static final double HEIGHT_BIAS = 0.66;

	/**
	 * Land steeper than this (blocks of rise per block, from the interpolated
	 * height field's local gradient) reads as exposed rock: the biome cap is
	 * replaced with stone (grass-family caps). Near-vertical only - LOD cliff
	 * FACES already render stone from the body datapoints, and iter02 showed
	 * a lower threshold (1.6) paints ordinary hills with gray terraces that
	 * the truth side keeps grassy.
	 */
	private static final double STEEP_SLOPE = 3.0;

	/** thickness in blocks of the badlands-terracotta / desert-sandstone body band below the cap */
	private static final int BAND_DEPTH = 14;

	/**
	 * Statistical vegetation (task 2.4): the world is tiled into
	 * {@code TREE_CELL}-block cells; a position+seed hash decides per cell
	 * whether it hosts a tree (P = the biome's canopy density), where in the
	 * cell the trunk stands, and how tall it grows. Deterministic: the same
	 * cell always produces the same tree regardless of stride, section
	 * boundaries or generation order, so neighboring sections agree.
	 */
	private static final int TREE_CELL = 4;
	/** no trees above this block Y (approximate vanilla alpine treeline) */
	private static final int TREELINE_Y = 150;
	/** no trees where the terrain is steeper than this (blocks per block) */
	private static final double TREE_MAX_SLOPE = 1.2;

	/** per-column canopy contribution, resolved from the 3x3 neighboring tree cells */
	private record Veg(int bottomRel, int topRel, boolean trunk,
			IDhApiBlockStateWrapper leaves, IDhApiBlockStateWrapper log) { }

	private final IDhApiLevelWrapper levelWrapper;
	private final ServerLevel serverLevel;
	private final InstantHorizonsConfig config;
	/** {@code maxGenerationDistanceChunks} in blocks (task 3.4); sections farther than this are submitted as empty air */
	private final long maxClaimDistanceBlocks;
	private final DensityFunction finalDensity;
	private final BiomeSource biomeSource;
	private final Climate.Sampler climateSampler;
	/**
	 * Statistical structures (Stage 6): seed-exact placements from the level's
	 * own structure-placement calculators, rendered as templates. Null when
	 * disabled in config or unavailable (fail-soft).
	 */
	private final StructureLayer structureLayer;

	private final int minY;          // inclusive lowest block Y (e.g. -64)
	private final int maxY;          // inclusive highest block Y (e.g. 319)
	private final int seaLevel;      // e.g. 63 (water surface occupies [minY..seaLevel-1] where terrain is lower)
	private final long worldSeed;    // salts the deterministic tree-cell hash (task 2.4)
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
	private final AtomicLong biomeSampleCount = new AtomicLong();
	private final AtomicLong treeCount = new AtomicLong();
	private final AtomicLong sampledColumnCount = new AtomicLong();
	private final AtomicLong busyNanos = new AtomicLong();
	private final AtomicLong beyondCapCount = new AtomicLong();
	private final ConcurrentHashMap<Integer, AtomicLong> callsByStride = new ConcurrentHashMap<>();

	/**
	 * Holder&lt;Biome&gt; -&gt; DH biome wrapper + LOD appearance profile
	 * (tasks 2.2/2.3). DH's client-side tinting (grass/foliage/water color)
	 * keys off the stored biome, so emitting the real biome id per column is
	 * what makes forests green, deserts tan and badlands orange without any
	 * color code on our side; the profile drives the emitted block palette.
	 * The overworld has &lt;100 biomes; identity-keyed cache, hit rate ~100%.
	 */
	private final ConcurrentHashMap<Holder<Biome>, BiomeEntry> biomeCache = new ConcurrentHashMap<>();

	private record BiomeEntry(IDhApiBiomeWrapper wrapper, BiomeProfile profile, Biome biome) { }

	// lazily created on the first generateLod call (wrapperFactory is a
	// DhApi.Delayed member; generation always runs after DH init)
	private volatile BlockPalette palette;
	/** badlands stripe color per level-relative Y (aligned across columns like vanilla's bands) */
	private volatile IDhApiBlockStateWrapper[] stripeByRelY;



	public InstantHorizonsWorldGenerator(IDhApiLevelWrapper levelWrapper, ServerLevel serverLevel, InstantHorizonsConfig config)
	{
		this.levelWrapper = levelWrapper;
		this.serverLevel = serverLevel;
		this.config = config;
		this.maxClaimDistanceBlocks = config.maxGenerationDistanceChunks * 16L;
		this.finalDensity = serverLevel.getChunkSource().randomState().router().finalDensity();
		this.biomeSource = serverLevel.getChunkSource().getGenerator().getBiomeSource();
		this.climateSampler = serverLevel.getChunkSource().randomState().sampler();
		this.minY = McCompat.minY(serverLevel);
		this.maxY = McCompat.maxYInclusive(serverLevel);
		this.seaLevel = McCompat.seaLevel(serverLevel);
		this.worldSeed = serverLevel.getSeed();
		this.airTopRelativeY = this.levelWrapper.getMaxHeight() - this.levelWrapper.getMinHeight();
		this.structureLayer = config.structures ? StructureLayer.create(serverLevel, LOGGER) : null;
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
		BlockPalette pal = this.resolvePalette();

		int width = dataSource.getWidthInDataColumns();       // observed: always 64
		int columnBlockWidth = 1 << detailLevel;              // blocks per data column at this detail
		int blockMinX = chunkPosMinX * 16;
		int blockMinZ = chunkPosMinZ * 16;
		int sectionBlockWidth = width * columnBlockWidth;

		// ---- task 3.4: distance cap - beyond maxGenerationDistanceChunks we
		// claim nothing. DH's queue contract does not let a generator decline a
		// section (Stage 0.4), and the pooled data source may carry another
		// section's columns, so beyond-cap sections are explicitly filled with
		// lit air (renders as nothing).
		long playerDistance = this.chebyshevDistanceToNearestPlayer(
				blockMinX + sectionBlockWidth / 2, blockMinZ + sectionBlockWidth / 2);
		if (playerDistance > this.maxClaimDistanceBlocks)
		{
			BlockPalette capPal = this.resolvePalette();
			ArrayList<DhApiTerrainDataPoint> airColumn = new ArrayList<>(1);
			airColumn.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, 0, this.airTopRelativeY, capPal.air, capPal.plainsBiome));
			for (int x = 0; x < width; x++)
			{
				for (int z = 0; z < width; z++)
				{
					dataSource.setApiDataPointColumn(x, z, airColumn);
				}
			}
			resultConsumer.accept(dataSource);
			if (this.beyondCapCount.getAndIncrement() == 0)
			{
				LOGGER.info("[IH] section at blockMin [" + blockMinX + "," + blockMinZ + "] is [" + playerDistance
						+ "] blocks out, beyond maxGenerationDistanceChunks [" + this.config.maxGenerationDistanceChunks
						+ "]; submitting empty air (this is logged once)");
			}
			this.generateCallCount.incrementAndGet();
			this.busyNanos.addAndGet(System.nanoTime() - startNanos);
			return;
		}

		// ---- task 1.3: pick the stride from the distance to the nearest player ----
		int stride = strideForDistance(playerDistance);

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

		// ---- task 2.2: biome grid (independent, finer stride - see BIOME_STRIDE_BLOCKS) ----
		int bStrideCols = Math.max(1, Math.min(stride, BIOME_STRIDE_BLOCKS) / columnBlockWidth);
		int bGridPoints = width / bStrideCols + 1;
		BiomeEntry[] biomeGrid = new BiomeEntry[bGridPoints * bGridPoints];
		for (int j = 0; j < bGridPoints; j++)
		{
			int z = blockMinZ + (j * bStrideCols * columnBlockWidth);
			for (int i = 0; i < bGridPoints; i++)
			{
				int x = blockMinX + (i * bStrideCols * columnBlockWidth);
				// biome is sampled AT the estimated surface height so mountain
				// biomes (grove/peaks) resolve correctly in 3D biome space  - 
				// but never below sea level: water tint must come from the
				// biome at the sea surface (sampling at ocean-floor depth hits
				// cave/wrong biomes and mis-colors the water, seen in iter01)
				double h = bilinear(grid, gridPoints,
						(double) (i * bStrideCols) / strideCols, (double) (j * bStrideCols) / strideCols);
				int sampleY = (int) Math.max(h, this.seaLevel);
				Holder<Biome> biomeHolder = this.biomeSource.getNoiseBiome(
						QuartPos.fromBlock(x), QuartPos.fromBlock(sampleY), QuartPos.fromBlock(z), this.climateSampler);
				biomeGrid[(j * bGridPoints) + i] = this.resolveBiomeEntry(biomeHolder, pal);
			}
		}
		this.biomeSampleCount.addAndGet((long) bGridPoints * bGridPoints);

		// ---- task 2.4: deterministic tree cells (section + 1-cell ring) ----
		// (task 3.4: `vegetation: false` in the config skips them entirely)
		TreeCells trees = (this.config.vegetation && columnBlockWidth <= TREE_CELL)
				? this.computeTreeCells(pal, grid, gridPoints, strideCols, columnBlockWidth,
						blockMinX, blockMinZ, width, biomeGrid, bGridPoints, bStrideCols)
				: null;

		// ---- statistical structures (Stage 6): seed-exact placements queried
		// from the level's own placement calculators; the query is a handful of
		// pure math calls per section and only sections that actually contain a
		// placement pay for template columns. Elements are height-snapped via
		// estimateSurface directly (section-independent, so neighboring
		// sections agree on every element).
		StructureLayer.SectionOverlay structures = (this.structureLayer != null && columnBlockWidth <= TREE_CELL)
				? this.structureLayer.overlayFor(blockMinX, blockMinZ, sectionBlockWidth,
						(x, z) -> (int) Math.round(this.estimateSurface(x, z) + HEIGHT_BIAS),
						(x, y, z) -> this.biomeSource.getNoiseBiome(
								QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), this.climateSampler),
						pal, this.seaLevel)
				: null;

		// ---- fill all width x width columns by bilinear interpolation ----
		int seaRel = this.seaLevel - this.minY;               // first relative Y ABOVE the topmost water block
		ArrayList<DhApiTerrainDataPoint> dataPoints = new ArrayList<>(8);
		for (int x = 0; x < width; x++)
		{
			for (int z = 0; z < width; z++)
			{
				// task 2.3: model the constant surface-rule offset (HEIGHT_BIAS)
				double h = bilinear(grid, gridPoints, (double) x / strideCols, (double) z / strideCols) + HEIGHT_BIAS;
				// nearest biome grid point
				int bi = Math.min((x + (bStrideCols / 2)) / bStrideCols, bGridPoints - 1);
				int bj = Math.min((z + (bStrideCols / 2)) / bStrideCols, bGridPoints - 1);
				BiomeEntry biomeEntry = biomeGrid[(bj * bGridPoints) + bi];
				int surfaceY = (int) Math.round(h);
				if (surfaceY < this.minY) { surfaceY = this.minY; }
				if (surfaceY > this.maxY) { surfaceY = this.maxY; }

				// local slope (blocks per block) from the interpolated height field
				double slope = this.slopeAt(grid, gridPoints, strideCols, columnBlockWidth, x, z, width);

				int wx = blockMinX + (x * columnBlockWidth);
				int wz = blockMinZ + (z * columnBlockWidth);
				StructureLayer.ColumnStruct struct = (structures == null) ? null : structures.at(wx, wz);
				// structure runs replace vegetation in their columns (a house
				// footprint clears its trees, like real generation does)
				Veg veg = (trees == null || (struct != null && struct.runs() != null)) ? null : trees.vegAt(wx, wz);

				dataPoints.clear();
				this.emitColumn(dataPoints, pal, biomeEntry, surfaceY, seaRel, slope, veg, struct, wx, wz);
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
	 * Stride in blocks for a section at the given Chebyshev distance (blocks)
	 * from the nearest online player (else world spawn), per
	 * {@link #STRIDE_DISTANCE_TABLE}.
	 */
	private static int strideForDistance(long dist)
	{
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
			BlockPos spawn = McCompat.spawnPos(this.serverLevel); // world spawn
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



	//==================//
	// column emission  //
	//==================//

	/**
	 * Emit one column's datapoints, bottom to top (task 2.3): stone body,
	 * optional badlands/desert body band, per-biome cap (stone on steep
	 * slopes), optional snow layer, water fill to sea level below the sea
	 * surface, lit air above.
	 *
	 * <p>NOTE: the cap/water/air datapoints carry skyLight 15 - DH shades LOD
	 * surfaces from the datapoint's own stored light, so a dark cap renders as
	 * black terrain (verified in-game in Stage 1; DH's own test generator
	 * lights its solid column the same way).
	 */
	private void emitColumn(
			ArrayList<DhApiTerrainDataPoint> out, BlockPalette pal, BiomeEntry biomeEntry,
			int surfaceY, int seaRel, double slope, Veg veg, StructureLayer.ColumnStruct struct, int wx, int wz)
	{
		IDhApiBiomeWrapper biome = biomeEntry.wrapper();
		BiomeProfile profile = biomeEntry.profile();
		int surfaceRel = surfaceY - this.minY;
		List<StructureLayer.Run> structRuns = (struct == null) ? null : struct.runs();

		if (surfaceY < this.seaLevel)
		{
			// submerged: biome floor material + water up to sea level.
			// task 2.5: the floor's sky light falls off with depth like
			// water-attenuated vanilla lighting - a fully-lit floor shines
			// through DH's transparent water and turned the deep ocean
			// purple-gray in iter02; dark deep floors read as deep blue.
			int depth = this.seaLevel - surfaceY;
			int floorLight = Math.max(0, 15 - depth);
			if (surfaceRel > 0)
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, 0, surfaceRel, pal.stone, biome));
			}
			out.add(DhApiTerrainDataPoint.create((byte) 0, 0, floorLight, surfaceRel, surfaceRel + 1, pal.floor(profile.floor(), depth), biome));

			// Stage 6: structure mass in a submerged column - a monument sits
			// fully below the surface (water continues above its top), while a
			// stilt house in shallow water breaches the surface. Gaps below an
			// element fill with water up to the sea surface, then air.
			if (structRuns != null)
			{
				int cursor = surfaceRel + 1;
				for (StructureLayer.Run run : structRuns)
				{
					int topRel = Math.min(run.topY() - this.minY, this.airTopRelativeY);
					if (topRel <= cursor) { continue; }
					int bottomRel = run.bottomY() - this.minY;
					if (run.toGround() || bottomRel < cursor) { bottomRel = cursor; }
					if (bottomRel > cursor)
					{
						int waterTop = Math.min(bottomRel, seaRel);
						if (waterTop > cursor)
						{
							out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, cursor, waterTop, pal.water, biome));
						}
						if (bottomRel > waterTop)
						{
							out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, waterTop, bottomRel, pal.air, biome));
						}
					}
					// depth-based light falloff for fully submerged tops (same
					// as the ocean floor); full light once the element breaches
					int light = (topRel >= seaRel) ? 15 : Math.max(0, 15 - (seaRel - topRel));
					out.add(DhApiTerrainDataPoint.create((byte) 0, 0, light, bottomRel, topRel, run.block(), biome));
					cursor = topRel;
				}
				if (cursor < seaRel)
				{
					out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, cursor, seaRel, pal.water, biome));
					cursor = seaRel;
				}
				if (cursor < this.airTopRelativeY)
				{
					out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, cursor, this.airTopRelativeY, pal.air, biome));
				}
				return;
			}

			// task 2.5: frozen biomes cap the sea with ice - but only where
			// vanilla's own per-position freeze test agrees (frozen oceans use
			// a temperature-modifier noise that leaves large swathes liquid;
			// iter03's uniform ice painted whole biomes solid pale blue)
			boolean ice = profile.frozenWater() && pal.ice != null
					&& McCompat.coldEnoughToSnow(biomeEntry.biome(), new BlockPos(wx, this.seaLevel, wz), this.seaLevel);
			int waterTop = ice ? seaRel - 1 : seaRel;
			if (surfaceRel + 1 < waterTop)
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, surfaceRel + 1, waterTop, pal.water, biome));
			}
			if (ice && waterTop >= surfaceRel + 1)
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, waterTop, seaRel, pal.ice, biome));
			}
			out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, seaRel, this.airTopRelativeY, pal.air, biome));
			return;
		}

		// dry land
		boolean steep = slope > STEEP_SLOPE;
		IDhApiBlockStateWrapper cap = (steep && capBecomesStoneWhenSteep(profile.cap()))
				? pal.stone : pal.cap(profile.cap());

		int bandBottom = Math.max(0, surfaceRel - BAND_DEPTH);
		if (profile.band() == BiomeProfile.Band.TERRACOTTA && bandBottom < surfaceRel)
		{
			// badlands: banded terracotta walls + striped surface (flat
			// single-color orange read wrong in the s121212121 iter01 sheet);
			// stripes are keyed to absolute Y so they align across columns
			IDhApiBlockStateWrapper[] stripes = this.stripeByRelY;
			if (bandBottom > 0)
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, 0, bandBottom, pal.stone, biome));
			}
			int start = bandBottom;
			while (start < surfaceRel)
			{
				IDhApiBlockStateWrapper stripe = stripes[start];
				int end = start + 1;
				while (end < surfaceRel && stripes[end] == stripe) { end++; }
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, start, end, stripe, biome));
				start = end;
			}
			// vanilla badlands: red sand floors the low ground, banded
			// terracotta everywhere above
			cap = (profile.cap() == BiomeProfile.Cap.RED_SAND && surfaceY < 76)
					? pal.redSand : stripes[Math.min(surfaceRel, stripes.length - 1)];
		}
		else if (profile.band() == BiomeProfile.Band.SANDSTONE && bandBottom < surfaceRel)
		{
			if (bandBottom > 0)
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, 0, bandBottom, pal.stone, biome));
			}
			out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, bandBottom, surfaceRel, pal.sandstone, biome));
		}
		else if (surfaceRel > 0)
		{
			out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 0, 0, surfaceRel, pal.stone, biome));
		}
		// Stage 6: village path speckle replaces the cap block
		if (struct != null && struct.capOverride() != null)
		{
			cap = struct.capOverride();
		}
		out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, surfaceRel, surfaceRel + 1, cap, biome));

		int airBottom = surfaceRel + 1;

		// Stage 6: structure template runs (houses, pyramids, towers...) sit on
		// the cap; toGround runs stretch down to the local surface so elements
		// snapped to their own center's height never float on uneven terrain
		if (structRuns != null)
		{
			int cursor = airBottom;
			for (StructureLayer.Run run : structRuns)
			{
				int topRel = Math.min(run.topY() - this.minY, this.airTopRelativeY);
				if (topRel <= cursor) { continue; }
				int bottomRel = run.bottomY() - this.minY;
				if (run.toGround() || bottomRel < cursor) { bottomRel = cursor; }
				if (bottomRel > cursor)
				{
					out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, cursor, bottomRel, pal.air, biome));
				}
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, bottomRel, topRel, run.block(), biome));
				cursor = topRel;
			}
			if (cursor < this.airTopRelativeY)
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, cursor, this.airTopRelativeY, pal.air, biome));
			}
			return;
		}
		if (profile.snowLayer() && !steep && pal.snowLayer != null)
		{
			out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, airBottom, airBottom + 1, pal.snowLayer, biome));
			airBottom++;
		}

		// task 2.4: canopy (leaf run, with the trunk column's log filling the gap under it)
		if (veg != null && veg.topRel() > airBottom + 1)
		{
			int leafBottom = Math.max(veg.bottomRel(), airBottom);
			int leafTop = Math.min(veg.topRel(), this.airTopRelativeY);
			if (leafBottom > airBottom)
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, veg.trunk() ? 6 : 12,
						airBottom, leafBottom, veg.trunk() ? veg.log() : pal.air, biome));
			}
			out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, leafBottom, leafTop, veg.leaves(), biome));
			airBottom = leafTop;

			// vanilla settles snow ON TOP of canopies in cold biomes; bare
			// green treetops made snowy taiga read dark from above where
			// truth's is white (s555444333 iter01 topdown). Same per-position
			// freeze test as sea ice, evaluated at the canopy's altitude.
			if ((profile.snowLayer() || profile.frozenWater()) && pal.snowLayer != null
					&& airBottom < this.airTopRelativeY
					&& McCompat.coldEnoughToSnow(biomeEntry.biome(),
							new BlockPos(wx, airBottom + this.minY, wz), this.seaLevel))
			{
				out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, airBottom, airBottom + 1, pal.snowLayer, biome));
				airBottom++;
			}
		}

		if (airBottom < this.airTopRelativeY)
		{
			out.add(DhApiTerrainDataPoint.create((byte) 0, 0, 15, airBottom, this.airTopRelativeY, pal.air, biome));
		}
	}

	//====================//
	// vegetation (2.4)   //
	//====================//

	/** precomputed tree data for every TREE_CELL-block cell touching a section (+1-cell ring) */
	private final class TreeCells
	{
		final int cellMinX, cellMinZ, cellsX, cellsZ;
		final int[] trunkX, trunkZ;         // world block coords of the trunk column
		final int[] leafBottomRel, topRelExcl; // canopy interval, level-relative, top exclusive
		final int[] radius;
		final IDhApiBlockStateWrapper[] leaves, logs; // leaves[idx] == null -> no tree in cell

		TreeCells(int cellMinX, int cellMinZ, int cellsX, int cellsZ)
		{
			this.cellMinX = cellMinX;
			this.cellMinZ = cellMinZ;
			this.cellsX = cellsX;
			this.cellsZ = cellsZ;
			int n = cellsX * cellsZ;
			this.trunkX = new int[n];
			this.trunkZ = new int[n];
			this.leafBottomRel = new int[n];
			this.topRelExcl = new int[n];
			this.radius = new int[n];
			this.leaves = new IDhApiBlockStateWrapper[n];
			this.logs = new IDhApiBlockStateWrapper[n];
		}

		/** canopy contribution for the column at world (wx, wz), or null */
		Veg vegAt(int wx, int wz)
		{
			int ci = Math.floorDiv(wx, TREE_CELL) - this.cellMinX;
			int cj = Math.floorDiv(wz, TREE_CELL) - this.cellMinZ;
			int bottom = Integer.MAX_VALUE, top = Integer.MIN_VALUE;
			boolean trunk = false;
			IDhApiBlockStateWrapper leafBlock = null, logBlock = null;
			for (int j = Math.max(cj - 1, 0); j <= Math.min(cj + 1, this.cellsZ - 1); j++)
			{
				for (int i = Math.max(ci - 1, 0); i <= Math.min(ci + 1, this.cellsX - 1); i++)
				{
					int idx = (j * this.cellsX) + i;
					if (this.leaves[idx] == null) { continue; }
					int d = Math.max(Math.abs(wx - this.trunkX[idx]), Math.abs(wz - this.trunkZ[idx]));
					if (d > this.radius[idx]) { continue; }
					// taper: the canopy's outermost ring sits one block lower
					int t = this.topRelExcl[idx] - ((d == this.radius[idx] && d > 0) ? 1 : 0);
					if (t > top) { top = t; }
					if (this.leafBottomRel[idx] < bottom) { bottom = this.leafBottomRel[idx]; }
					if (d == 0) { trunk = true; }
					if (leafBlock == null)
					{
						leafBlock = this.leaves[idx];
						logBlock = this.logs[idx];
					}
				}
			}
			return (leafBlock == null) ? null : new Veg(bottom, top, trunk, leafBlock, logBlock);
		}
	}

	/**
	 * Roll the deterministic tree dice for every cell overlapping this section
	 * (+1 ring so canopies crossing section borders agree from both sides).
	 * A cell hosts a tree when hash01 &lt; the cell biome's canopy density and
	 * the ground there is dry, below the treeline and not too steep.
	 */
	private TreeCells computeTreeCells(
			BlockPalette pal, double[] grid, int gridPoints, int strideCols, int columnBlockWidth,
			int blockMinX, int blockMinZ, int width,
			BiomeEntry[] biomeGrid, int bGridPoints, int bStrideCols)
	{
		int sectionBlocks = width * columnBlockWidth;      // blockMin is chunk-aligned -> cell-aligned
		TreeCells cells = new TreeCells(
				Math.floorDiv(blockMinX, TREE_CELL) - 1, Math.floorDiv(blockMinZ, TREE_CELL) - 1,
				(sectionBlocks / TREE_CELL) + 2, (sectionBlocks / TREE_CELL) + 2);

		long placed = 0;
		for (int cj = 0; cj < cells.cellsZ; cj++)
		{
			for (int ci = 0; ci < cells.cellsX; ci++)
			{
				int cellBlockX = (cells.cellMinX + ci) * TREE_CELL;
				int cellBlockZ = (cells.cellMinZ + cj) * TREE_CELL;

				// biome at the cell (nearest biome-grid point, clamped into this section)
				int colX = clamp((cellBlockX + (TREE_CELL / 2) - blockMinX) / columnBlockWidth, 0, width - 1);
				int colZ = clamp((cellBlockZ + (TREE_CELL / 2) - blockMinZ) / columnBlockWidth, 0, width - 1);
				int bi = Math.min((colX + (bStrideCols / 2)) / bStrideCols, bGridPoints - 1);
				int bj = Math.min((colZ + (bStrideCols / 2)) / bStrideCols, bGridPoints - 1);
				BiomeProfile.Trees t = biomeGrid[(bj * bGridPoints) + bi].profile().trees();
				if (t == null) { continue; }

				long hash = cellHash(this.worldSeed, cells.cellMinX + ci, cells.cellMinZ + cj);
				if (((hash >>> 11) & 0xFFFFFF) >= (long) (t.density() * 0x1000000)) { continue; }

				int trunkX = cellBlockX + (int) (hash & 3);
				int trunkZ = cellBlockZ + (int) ((hash >>> 2) & 3);
				double u = clampD((trunkX - blockMinX) / (double) columnBlockWidth, 0, width - 1) / strideCols;
				double v = clampD((trunkZ - blockMinZ) / (double) columnBlockWidth, 0, width - 1) / strideCols;
				int groundY = (int) Math.round(bilinear(grid, gridPoints, u, v) + HEIGHT_BIAS);
				if (groundY < this.seaLevel || groundY > TREELINE_Y) { continue; }
				int tcolX = clamp((trunkX - blockMinX) / columnBlockWidth, 0, width - 1);
				int tcolZ = clamp((trunkZ - blockMinZ) / columnBlockWidth, 0, width - 1);
				if (this.slopeAt(grid, gridPoints, strideCols, columnBlockWidth, tcolX, tcolZ, width) > TREE_MAX_SLOPE) { continue; }

				int height = t.minHeight() + (int) ((hash >>> 40) % (t.maxHeight() - t.minHeight() + 1));
				int topRelExcl = Math.min((groundY + height - this.minY) + 1, this.airTopRelativeY);
				int canopyDepth = switch (t.type())
				{
					case SPRUCE -> Math.max(height - 3, 3);
					case ACACIA -> 2;
					case JUNGLE -> 5;
					default -> 4;
				};

				int idx = (cj * cells.cellsX) + ci;
				cells.trunkX[idx] = trunkX;
				cells.trunkZ[idx] = trunkZ;
				cells.topRelExcl[idx] = topRelExcl;
				cells.leafBottomRel[idx] = Math.max(topRelExcl - canopyDepth, (groundY - this.minY) + 2);
				cells.radius[idx] = t.canopyRadius();
				cells.leaves[idx] = pal.leaves(t.type());
				cells.logs[idx] = pal.log(t.type());
				placed++;
			}
		}
		this.treeCount.addAndGet(placed);
		return cells;
	}

	/**
	 * Badlands stripe color for every level-relative Y: layers 1-3 blocks
	 * thick, weighted like vanilla's bands (orange dominant; terracotta,
	 * brown, white, red, yellow accents), deterministic per world seed.
	 */
	private IDhApiBlockStateWrapper[] buildTerracottaStripes(BlockPalette pal)
	{
		int n = (this.maxY - this.minY) + 2;
		IDhApiBlockStateWrapper[] stripes = new IDhApiBlockStateWrapper[n];
		int rel = 0;
		for (int layer = 0; rel < n; layer++)
		{
			long h = cellHash(this.worldSeed, 0xBAD1A9D5, layer);
			int roll = (int) ((h >>> 8) % 100);
			IDhApiBlockStateWrapper color =
					roll < 55 ? pal.terracottaStripes[0]   // orange
					: roll < 75 ? pal.terracottaStripes[5] // plain terracotta
					: roll < 85 ? pal.terracottaStripes[2] // brown
					: roll < 92 ? pal.terracottaStripes[1] // white
					: roll < 97 ? pal.terracottaStripes[3] // red
					: pal.terracottaStripes[4];            // yellow
			int thickness = 1 + (int) (h % 3);
			for (int k = 0; k < thickness && rel < n; k++) { stripes[rel++] = color; }
		}
		return stripes;
	}

	/** splitmix64-style position hash; stable for a given world seed */
	private static long cellHash(long seed, int cellX, int cellZ)
	{
		long h = seed ^ (cellX * 0x9E3779B97F4A7C15L) ^ (cellZ * 0xC2B2AE3D27D4EB4FL);
		h ^= h >>> 30; h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27; h *= 0x94D049BB133111EBL;
		h ^= h >>> 31;
		return h;
	}

	private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
	private static double clampD(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

	/** grass-family caps read as exposed rock on cliffs; sand/terracotta caps keep their color (dunes, badlands walls) */
	private static boolean capBecomesStoneWhenSteep(BiomeProfile.Cap cap)
	{
		return switch (cap)
		{
			case GRASS, MYCELIUM, MUD, SNOW_BLOCK, GRAVEL -> true;
			case SAND, RED_SAND, TERRACOTTA, STONE -> false;
		};
	}

	/**
	 * Local slope (blocks of rise per horizontal block) at a column, from
	 * central differences of the bilinearly interpolated height field. Inside
	 * a stride cell this equals the cell's gradient - coarse but sufficient to
	 * classify cliff faces at LOD scale.
	 */
	private double slopeAt(double[] grid, int gridPoints, int strideCols, int columnBlockWidth, int x, int z, int width)
	{
		int x0 = Math.max(x - 1, 0), x1 = Math.min(x + 1, width - 1);
		int z0 = Math.max(z - 1, 0), z1 = Math.min(z + 1, width - 1);
		double dx = Math.abs(
				bilinear(grid, gridPoints, (double) x1 / strideCols, (double) z / strideCols)
						- bilinear(grid, gridPoints, (double) x0 / strideCols, (double) z / strideCols))
				/ ((x1 - x0) * columnBlockWidth);
		double dz = Math.abs(
				bilinear(grid, gridPoints, (double) x / strideCols, (double) z1 / strideCols)
						- bilinear(grid, gridPoints, (double) x / strideCols, (double) z0 / strideCols))
				/ ((z1 - z0) * columnBlockWidth);
		return Math.max(dx, dz);
	}



	//==========//
	// wrappers //
	//==========//

	/**
	 * Real biome id -> DH biome wrapper (via the wrapper factory's
	 * {@code Object[]} overload - takes the {@code Holder<Biome>} directly, no
	 * string round-trip) + our per-biome appearance profile. Falls back to a
	 * plains wrapper / default profile on any resolution failure.
	 */
	private BiomeEntry resolveBiomeEntry(Holder<Biome> biomeHolder, BlockPalette pal)
	{
		BiomeEntry cached = this.biomeCache.get(biomeHolder);
		if (cached != null) { return cached; }
		return this.biomeCache.computeIfAbsent(biomeHolder, holder -> {
			IDhApiBiomeWrapper wrapper;
			try
			{
				wrapper = DhApi.Delayed.wrapperFactory.getBiomeWrapper(new Object[]{holder}, this.levelWrapper);
			}
			catch (RuntimeException e)
			{
				LOGGER.warn("[IH] failed to wrap biome [" + holder + "], falling back to plains: " + e.getMessage());
				wrapper = pal.plainsBiome;
			}
			String path = holder.unwrapKey().map(McCompat::keyPath).orElse("plains");
			BiomeProfile profile = BiomeProfile.forBiomeKey(path);
			LOGGER.info("[IH] biome [" + path + "] -> " + profile);
			return new BiomeEntry(wrapper, profile, holder.value());
		});
	}

	private BlockPalette resolvePalette()
	{
		BlockPalette pal = this.palette;
		if (pal != null) { return pal; }
		synchronized (this)
		{
			if (this.palette == null)
			{
				try
				{
					BlockPalette newPalette = new BlockPalette(this.levelWrapper);
					this.stripeByRelY = this.buildTerracottaStripes(newPalette);
					this.palette = newPalette;
					LOGGER.info("[IH] resolved block palette via DhApi.Delayed.wrapperFactory");
				}
				catch (IOException e)
				{
					throw new RuntimeException("[IH] failed to resolve block palette: " + e.getMessage(), e);
				}
			}
			return this.palette;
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
				+ " biomeSamples [" + this.biomeSampleCount.get() + "]"
				+ " distinctBiomes [" + this.biomeCache.size() + "]"
				+ " treesPlaced [" + this.treeCount.get() + "]"
				+ " busySeconds(sum over threads) [" + String.format("%.1f", this.busyNanos.get() / 1.0e9) + "]"
				+ " sectionsBeyondDistanceCap [" + this.beyondCapCount.get() + "]"
				+ " callsByStride " + this.callsByStride
				+ ((this.structureLayer == null) ? "" : " " + this.structureLayer.statsLine()));
	}
}
