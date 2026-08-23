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

import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import dev.instanthorizons.compat.McCompat;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Statistical structures (Stage 6 / PLAN Stage 5 backlog item 5): distant
 * villages, ocean monuments, desert pyramids, jungle temples, pillager
 * outposts and woodland mansions at their seed-exact positions.
 *
 * <p><b>Positions are exact, not statistical.</b> Vanilla decides where a
 * structure goes with pure placement math (seed + structure-set salt +
 * spacing/separation), long before any chunk generates: this class queries the
 * level's own {@link ChunkGeneratorStructureState} through the real
 * {@code StructurePlacement.isStructureChunk} path, so spacing, salt,
 * triangular spread, frequency reduction (outposts) and exclusion zones
 * (outpost-near-village) all match real generation bit for bit. The only
 * approximation is the biome-eligibility gate: real generation checks the
 * biome at the structure start; we check OUR sampled biome at the placement
 * chunk's center (measured against ground truth in the Stage 6 verification).
 *
 * <p><b>Appearance is a template, not the real layout.</b> Each accepted
 * placement expands into a deterministic (position-hashed) cluster of
 * axis-aligned boxes in the biome-appropriate palette, height-snapped to our
 * sampled terrain, sized like the real thing: a village is 6-12 small
 * plank/sandstone boxes plus a path speckle, a monument a stepped prismarine
 * mass on the ocean floor, and so on. At 500+ blocks the silhouette and
 * palette are all that survive into an LOD; when the player travels there,
 * DH's normal refinement path replaces the template with the real structure.
 *
 * <p>Thread safety: all mutable state is confined to construction (level-load
 * thread). {@code ChunkGeneratorStructureState} queries for random-spread
 * placements are pure math over final fields (verified against the mapped
 * sources for every supported version family), so concurrent
 * {@code overlayFor} calls from DH's worldgen pool are safe and stateless,
 * matching the generator's contract.
 */
public final class StructureLayer
{
	/** structure kinds we render; buried/underground structures are out of scope by design */
	public enum Kind { VILLAGE, MONUMENT, DESERT_PYRAMID, JUNGLE_TEMPLE, OUTPOST, MANSION }

	/** surface-height callback (already HEIGHT_BIAS-corrected and rounded), section-independent */
	public interface SurfaceFn { int groundY(int blockX, int blockZ); }

	/** biome callback (our climate sampling), section-independent */
	public interface BiomeFn { Holder<Biome> biomeAt(int blockX, int blockY, int blockZ); }

	/** one axis-aligned template element; all coords absolute blocks, topY exclusive */
	private record Box(int minX, int maxX, int minZ, int maxZ, int bottomY, int topY,
			IDhApiBlockStateWrapper block, boolean toGround, boolean underwater) { }

	/** village path speckle disc (cap-block replacement, deterministic per column) */
	private record PathDisc(int centerX, int centerZ, int radius, IDhApiBlockStateWrapper cap) { }

	/** a non-overlapping vertical segment of structure blocks for one column */
	public record Run(int bottomY, int topY, IDhApiBlockStateWrapper block, boolean toGround, boolean underwater) { }

	/** per-column structure content: an optional cap replacement and/or vertical runs */
	public record ColumnStruct(IDhApiBlockStateWrapper capOverride, List<Run> runs) { }

	private record TrackedSet(Kind kind, Holder<StructureSet> holder,
			RandomSpreadStructurePlacement placement, int marginChunks) { }



	private final Logger logger;
	private final ChunkGeneratorStructureState state;
	private final long seed;
	private final List<TrackedSet> sets;

	// verification stats (close() summary + Stage 6 evidence)
	private final ConcurrentHashMap<Kind, AtomicLong> renderedByKind = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Kind, AtomicLong> rejectedByKind = new ConcurrentHashMap<>();
	/** packed (kind, chunk) -> already logged/counted; placements are deterministic so first result stands */
	private final ConcurrentHashMap<Long, Boolean> seenPlacements = new ConcurrentHashMap<>();

	/** optional placement CSV for the verification harness (-Dinstanthorizons.structureCsv=path) */
	private final PrintWriter csv;



	private StructureLayer(ServerLevel serverLevel, Logger logger, List<TrackedSet> sets, PrintWriter csv)
	{
		this.logger = logger;
		this.state = serverLevel.getChunkSource().getGeneratorState();
		this.seed = serverLevel.getSeed();
		this.sets = sets;
		this.csv = csv;
	}

	/**
	 * @return the layer, or {@code null} when no supported structure set could
	 *         be resolved (fail-soft: terrain generates without structures)
	 */
	public static StructureLayer create(ServerLevel serverLevel, Logger logger)
	{
		try
		{
			ChunkGeneratorStructureState state = serverLevel.getChunkSource().getGeneratorState();
			List<TrackedSet> sets = new ArrayList<>();
			for (Holder<StructureSet> holder : state.possibleStructureSets())
			{
				String path = holder.unwrapKey().map(McCompat::keyPath).orElse("");
				Kind kind = switch (path)
				{
					case "villages" -> Kind.VILLAGE;
					case "ocean_monuments" -> Kind.MONUMENT;
					case "desert_pyramids" -> Kind.DESERT_PYRAMID;
					case "jungle_temples" -> Kind.JUNGLE_TEMPLE;
					case "pillager_outposts" -> Kind.OUTPOST;
					case "woodland_mansions" -> Kind.MANSION;
					default -> null;
				};
				if (kind == null) { continue; }
				if (!(holder.value().placement() instanceof RandomSpreadStructurePlacement randomSpread))
				{
					logger.warn("[IH] structure set [" + path + "] uses a non-random-spread placement ["
							+ holder.value().placement().getClass().getSimpleName() + "]; skipping it");
					continue;
				}
				sets.add(new TrackedSet(kind, holder, randomSpread, marginChunks(kind)));
			}
			if (sets.isEmpty())
			{
				logger.warn("[IH] no supported structure sets found; distant structures disabled for this level");
				return null;
			}

			PrintWriter csv = null;
			String csvPath = System.getProperty("instanthorizons.structureCsv");
			if (csvPath != null)
			{
				csv = new PrintWriter(Files.newBufferedWriter(Path.of(csvPath), StandardCharsets.UTF_8));
				csv.println("kind,entry,chunkX,chunkZ,blockX,blockZ,status");
				csv.flush();
			}
			logger.info("[IH] structure layer ready: " + sets.size() + " tracked structure sets "
					+ sets.stream().map(s -> s.kind().name()).toList());
			return new StructureLayer(serverLevel, logger, List.copyOf(sets), csv);
		}
		catch (RuntimeException | IOException | LinkageError e)
		{
			logger.warn("[IH] structure layer unavailable (" + e + "); generating terrain without structures");
			return null;
		}
	}

	/** how far (chunks) a kind's template can reach beyond its placement chunk */
	private static int marginChunks(Kind kind)
	{
		return switch (kind)
		{
			case VILLAGE, MANSION -> 5;   // ~80-block village footprint / mansion + platform
			case MONUMENT -> 3;           // 58-block prismarine base
			default -> 2;                 // pyramid / temple / outpost
		};
	}



	//====================//
	// placement queries  //
	//====================//

	/**
	 * All template boxes and path discs that may touch the given section, or
	 * {@code null} when no placement lands nearby (the overwhelmingly common
	 * case; the check is a handful of pure placement-math calls per set).
	 */
	public SectionOverlay overlayFor(
			int blockMinX, int blockMinZ, int sectionBlocks,
			SurfaceFn surface, BiomeFn biome, BlockPalette pal, int seaLevel)
	{
		int minChunkX = blockMinX >> 4;
		int minChunkZ = blockMinZ >> 4;
		int chunkSpan = sectionBlocks >> 4;

		List<Box> boxes = null;
		List<PathDisc> paths = null;
		for (TrackedSet set : this.sets)
		{
			int winMinX = minChunkX - set.marginChunks();
			int winMinZ = minChunkZ - set.marginChunks();
			int winMaxX = minChunkX + chunkSpan - 1 + set.marginChunks();
			int winMaxZ = minChunkZ + chunkSpan - 1 + set.marginChunks();
			int spacing = set.placement().spacing();
			for (int regionX = Math.floorDiv(winMinX, spacing); regionX <= Math.floorDiv(winMaxX, spacing); regionX++)
			{
				for (int regionZ = Math.floorDiv(winMinZ, spacing); regionZ <= Math.floorDiv(winMaxZ, spacing); regionZ++)
				{
					// getPotentialStructureChunk takes CHUNK coords and derives
					// the region itself; hand it the region's first chunk
					ChunkPos candidate = set.placement().getPotentialStructureChunk(
							this.seed, regionX * spacing, regionZ * spacing);
					// ChunkPos.x/z drifted between families (26.x record accessors
					// vs 1.2x.x fields); getMinBlockX/Z is stable on all of them
					int chunkX = candidate.getMinBlockX() >> 4;
					int chunkZ = candidate.getMinBlockZ() >> 4;
					if (chunkX < winMinX || chunkX > winMaxX || chunkZ < winMinZ || chunkZ > winMaxZ) { continue; }
					// the real placement test: spacing/salt/spread (already
					// satisfied by construction), frequency reduction, exclusion
					// zones - all pure math against the level's own state
					if (!set.placement().isStructureChunk(this.state, chunkX, chunkZ)) { continue; }

					int centerX = (chunkX << 4) + 8;
					int centerZ = (chunkZ << 4) + 8;
					int ground = surface.groundY(centerX, centerZ);
					Holder<Biome> biomeHolder = biome.biomeAt(centerX, Math.max(ground, seaLevel), centerZ);

					// biome-eligibility gate against OUR sampled biome: find the
					// first set entry whose structure accepts this biome (village
					// entries have disjoint biome sets, so this also picks the
					// correct village style)
					String entryPath = null;
					for (StructureSet.StructureSelectionEntry entry : set.holder().value().structures())
					{
						Structure structure = entry.structure().value();
						if (structure.biomes().contains(biomeHolder))
						{
							entryPath = entry.structure().unwrapKey().map(McCompat::keyPath).orElse("unknown");
							break;
						}
					}

					String status;
					if (entryPath == null)
					{
						status = "biome_rejected";
					}
					else if (set.kind() == Kind.MONUMENT && ground > seaLevel - 12)
					{
						// monuments need a deep floor; a biome-edge sample can say
						// deep ocean while our sampled floor is shallow - do not
						// let prismarine break the sea surface
						status = "too_shallow";
					}
					else
					{
						status = "rendered";
						if (boxes == null) { boxes = new ArrayList<>(); paths = new ArrayList<>(); }
						this.buildTemplate(set.kind(), entryPath, centerX, centerZ, ground,
								surface, pal, seaLevel, boxes, paths);
					}
					this.recordPlacement(set.kind(), entryPath, chunkX, chunkZ, centerX, centerZ, status);
				}
			}
		}
		if (boxes == null) { return null; }

		// keep only elements that can touch this section
		int blockMaxX = blockMinX + sectionBlocks;
		int blockMaxZ = blockMinZ + sectionBlocks;
		List<Box> kept = new ArrayList<>(boxes.size());
		for (Box box : boxes)
		{
			if (box.maxX() >= blockMinX && box.minX() < blockMaxX
					&& box.maxZ() >= blockMinZ && box.minZ() < blockMaxZ)
			{
				kept.add(box);
			}
		}
		List<PathDisc> keptPaths = new ArrayList<>(paths.size());
		for (PathDisc disc : paths)
		{
			if (disc.centerX() + disc.radius() >= blockMinX && disc.centerX() - disc.radius() < blockMaxX
					&& disc.centerZ() + disc.radius() >= blockMinZ && disc.centerZ() - disc.radius() < blockMaxZ)
			{
				keptPaths.add(disc);
			}
		}
		return (kept.isEmpty() && keptPaths.isEmpty()) ? null : new SectionOverlay(kept, keptPaths, this.seed);
	}

	private void recordPlacement(Kind kind, String entryPath, int chunkX, int chunkZ, int blockX, int blockZ, String status)
	{
		long key = ((long) kind.ordinal() << 60) ^ (((long) chunkX & 0x3FFFFFFFL) << 30) ^ ((long) chunkZ & 0x3FFFFFFFL);
		if (this.seenPlacements.putIfAbsent(key, Boolean.TRUE) != null) { return; }
		(("rendered".equals(status)) ? this.renderedByKind : this.rejectedByKind)
				.computeIfAbsent(kind, k -> new AtomicLong()).incrementAndGet();
		if (this.csv != null)
		{
			synchronized (this.csv)
			{
				this.csv.println(kind.name() + "," + (entryPath == null ? "-" : entryPath) + ","
						+ chunkX + "," + chunkZ + "," + blockX + "," + blockZ + "," + status);
				this.csv.flush();
			}
		}
	}

	/** one line for the generator's close() summary */
	public String statsLine()
	{
		return "structuresRendered " + statMap(this.renderedByKind) + " structuresRejected " + statMap(this.rejectedByKind);
	}

	private static String statMap(ConcurrentHashMap<Kind, AtomicLong> map)
	{
		StringBuilder sb = new StringBuilder("{");
		for (Kind kind : Kind.values())
		{
			AtomicLong count = map.get(kind);
			if (count == null) { continue; }
			if (sb.length() > 1) { sb.append(", "); }
			sb.append(kind.name()).append('=').append(count.get());
		}
		return sb.append('}').toString();
	}



	//====================//
	// templates          //
	//====================//

	/** deterministic per-placement hash; independent of section, stride and generation order */
	private static long placementHash(long seed, Kind kind, int chunkX, int chunkZ)
	{
		long h = seed ^ (0x5DEECE66DL * (kind.ordinal() + 1))
				^ (chunkX * 0x9E3779B97F4A7C15L) ^ (chunkZ * 0xC2B2AE3D27D4EB4FL);
		h ^= h >>> 30; h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27; h *= 0x94D049BB133111EBL;
		h ^= h >>> 31;
		return h;
	}

	private static long mix(long h, int i)
	{
		long m = h ^ ((i + 1) * 0xD6E8FEB86659FD93L);
		m ^= m >>> 32; m *= 0xD6E8FEB86659FD93L;
		m ^= m >>> 32;
		return m;
	}

	private void buildTemplate(
			Kind kind, String entryPath, int centerX, int centerZ, int ground,
			SurfaceFn surface, BlockPalette pal, int seaLevel,
			List<Box> boxes, List<PathDisc> paths)
	{
		long h = placementHash(this.seed, kind, centerX >> 4, centerZ >> 4);
		switch (kind)
		{
			case VILLAGE ->
			{
				// 6-12 small houses scattered in a ~70-block radius, each
				// height-snapped to its own sampled ground; biome wood palette
				IDhApiBlockStateWrapper wall = switch (entryPath)
				{
					case "village_desert" -> pal.sandstone;
					case "village_savanna" -> pal.acaciaPlanks;
					case "village_snowy", "village_taiga" -> pal.sprucePlanks;
					default -> pal.oakPlanks;
				};
				IDhApiBlockStateWrapper pathCap = "village_desert".equals(entryPath) ? pal.sandstone : pal.dirtPath;
				int houses = 6 + (int) ((h >>> 3) % 7);
				for (int i = 0; i < houses; i++)
				{
					long hi = mix(h, i);
					double angle = ((hi & 0xFFFF) / 65536.0) * (Math.PI * 2);
					// scatter kept inside ~52 blocks of the start: matches real
					// village piece footprints (fringe houses past the real
					// bbox read as detached buildings and scored as false
					// positives in the first struct_compare pass)
					double dist = 8 + (((hi >>> 16) & 0xFFFF) / 65536.0) * 44;
					int houseX = centerX + (int) Math.round(Math.cos(angle) * dist);
					int houseZ = centerZ + (int) Math.round(Math.sin(angle) * dist);
					int size = 5 + (int) ((hi >>> 32) % 5);
					int height = 4 + (int) ((hi >>> 40) % 3);
					int houseGround = surface.groundY(houseX, houseZ);
					// up to 2 blocks of water is a stilt house (vanilla river
					// villages do this); deeper is open water, skip
					if (houseGround < seaLevel - 2) { continue; }
					int half = size / 2;
					boxes.add(new Box(houseX - half, houseX + half, houseZ - half, houseZ + half,
							houseGround + 1, houseGround + 1 + height, wall, true, false));
				}
				paths.add(new PathDisc(centerX, centerZ, 52, pathCap));
			}
			case MONUMENT ->
			{
				// stepped prismarine mass on the ocean floor, top kept below the
				// sea surface (depth comes from our sampled floor)
				int[] halves = {29, 22, 15, 8, 4};
				int[] rises = {4, 9, 14, 19, 23};
				for (int i = 0; i < halves.length; i++)
				{
					IDhApiBlockStateWrapper block = (i >= 3) ? pal.prismarineBricks : pal.prismarine;
					int top = Math.min(ground + rises[i], seaLevel - 2);
					boxes.add(new Box(centerX - halves[i], centerX + halves[i], centerZ - halves[i], centerZ + halves[i],
							ground + 1, top, block, true, true));
				}
			}
			case DESERT_PYRAMID ->
			{
				// 21x21 stepped sandstone pyramid plus the four corner towers
				int[] halves = {10, 8, 6, 4, 2};
				int[] rises = {3, 6, 8, 10, 12};
				for (int i = 0; i < halves.length; i++)
				{
					boxes.add(new Box(centerX - halves[i], centerX + halves[i], centerZ - halves[i], centerZ + halves[i],
							ground + 1, ground + rises[i], pal.sandstone, true, false));
				}
				for (int cornerX = -1; cornerX <= 1; cornerX += 2)
				{
					for (int cornerZ = -1; cornerZ <= 1; cornerZ += 2)
					{
						int towerX = centerX + (cornerX * 8);
						int towerZ = centerZ + (cornerZ * 8);
						boxes.add(new Box(towerX - 1, towerX + 1, towerZ - 1, towerZ + 1,
								ground + 1, ground + 13, pal.sandstone, true, false));
					}
				}
			}
			case JUNGLE_TEMPLE ->
			{
				// mossy cobblestone box with a smaller cobblestone upper floor
				boxes.add(new Box(centerX - 6, centerX + 6, centerZ - 7, centerZ + 7,
						ground + 1, ground + 6, pal.mossyCobblestone, true, false));
				boxes.add(new Box(centerX - 4, centerX + 4, centerZ - 5, centerZ + 5,
						ground + 6, ground + 10, pal.cobblestone, false, false));
			}
			case OUTPOST ->
			{
				// tall narrow watchtower: cobblestone base, dark-oak shaft,
				// overhanging top platform
				boxes.add(new Box(centerX - 4, centerX + 4, centerZ - 4, centerZ + 4,
						ground + 1, ground + 4, pal.cobblestone, true, false));
				boxes.add(new Box(centerX - 3, centerX + 3, centerZ - 3, centerZ + 3,
						ground + 4, ground + 16, pal.darkOakPlanks, false, false));
				boxes.add(new Box(centerX - 5, centerX + 5, centerZ - 5, centerZ + 5,
						ground + 16, ground + 20, pal.darkOakPlanks, false, false));
			}
			case MANSION ->
			{
				// large dark-oak mass on a cobblestone platform; orientation from
				// the placement hash
				boolean rotated = (h & 1) != 0;
				int halfX = rotated ? 16 : 24;
				int halfZ = rotated ? 24 : 16;
				boxes.add(new Box(centerX - halfX - 4, centerX + halfX + 4, centerZ - halfZ - 4, centerZ + halfZ + 4,
						ground + 1, ground + 2, pal.cobblestone, true, false));
				boxes.add(new Box(centerX - halfX, centerX + halfX, centerZ - halfZ, centerZ + halfZ,
						ground + 2, ground + 21, pal.darkOakPlanks, true, false));
			}
		}
	}



	//====================//
	// per-section overlay//
	//====================//

	/** all structure elements near one section; {@link #at} resolves a column */
	public static final class SectionOverlay
	{
		private final List<Box> boxes;
		private final List<PathDisc> paths;
		private final long seed;

		private SectionOverlay(List<Box> boxes, List<PathDisc> paths, long seed)
		{
			this.boxes = boxes;
			this.paths = paths;
			this.seed = seed;
		}

		/**
		 * Structure content for the column at world (wx, wz), or {@code null}.
		 * Returns runs as sorted, non-overlapping segments (bottom to top);
		 * stacked boxes resolve by later-starting segments sitting on top.
		 */
		public ColumnStruct at(int wx, int wz)
		{
			List<Run> runs = null;
			// collect matching boxes sorted by (bottomY, topY) via insertion
			// (box counts are tiny: a village column matches at most 2-3 boxes)
			Box[] hits = null;
			int hitCount = 0;
			for (int i = 0; i < this.boxes.size(); i++)
			{
				Box box = this.boxes.get(i);
				if (wx < box.minX() || wx > box.maxX() || wz < box.minZ() || wz > box.maxZ()) { continue; }
				if (hits == null) { hits = new Box[4]; }
				if (hitCount == hits.length)
				{
					Box[] grown = new Box[hits.length * 2];
					System.arraycopy(hits, 0, grown, 0, hits.length);
					hits = grown;
				}
				hits[hitCount++] = box;
			}
			if (hitCount > 0)
			{
				// insertion sort by bottomY then topY
				for (int i = 1; i < hitCount; i++)
				{
					Box key = hits[i];
					int j = i - 1;
					while (j >= 0 && (hits[j].bottomY() > key.bottomY()
							|| (hits[j].bottomY() == key.bottomY() && hits[j].topY() > key.topY())))
					{
						hits[j + 1] = hits[j];
						j--;
					}
					hits[j + 1] = key;
				}
				runs = new ArrayList<>(hitCount);
				int cursor = Integer.MIN_VALUE;
				for (int i = 0; i < hitCount; i++)
				{
					Box box = hits[i];
					int bottom = Math.max(box.bottomY(), cursor);
					if (box.topY() <= bottom) { continue; }
					runs.add(new Run(bottom, box.topY(), box.block(),
							box.toGround() && bottom == box.bottomY(), box.underwater()));
					cursor = box.topY();
				}
			}

			IDhApiBlockStateWrapper capOverride = null;
			if (runs == null)
			{
				for (int i = 0; i < this.paths.size(); i++)
				{
					PathDisc disc = this.paths.get(i);
					int dx = wx - disc.centerX();
					int dz = wz - disc.centerZ();
					if ((dx * dx) + (dz * dz) > disc.radius() * disc.radius()) { continue; }
					// deterministic ~10% speckle, denser toward the village center
					long h = mix(this.seed ^ 0x9A7DE5B1L, (wx * 40503) ^ wz);
					double p = 0.16 - (0.10 * Math.sqrt((dx * dx) + (dz * dz)) / disc.radius());
					if (((h >>> 8) & 0xFFFFFF) < (long) (p * 0x1000000))
					{
						capOverride = disc.cap();
						break;
					}
				}
			}

			return (runs == null && capOverride == null) ? null : new ColumnStruct(capOverride, runs);
		}
	}
}
