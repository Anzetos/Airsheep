package com.airsheep.worldgen;

import java.util.Random;

import com.mojang.logging.LogUtils;
import com.mojang.math.OctahedralGroup;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.minecraft.network.chat.Component;

@Mod("island_test")
public final class IslandSpawn {
    private static final DeferredRegister<StructureType<?>> STRUCTURES =
        DeferredRegister.create(Registries.STRUCTURE_TYPE, "island_test");
    static final DeferredHolder<StructureType<?>, StructureType<StationVillage>> STATION_VILLAGE =
        STRUCTURES.register("station_village", () -> () -> StationVillage.CODEC);
    private static final ResourceKey<DimensionType> ISLAND_DIMENSION = ResourceKey.create(
        Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("island_test", "tall_overworld")
    );
    private static final int SEARCH_SPACING = 80;
    private static final int SEARCH_RINGS = 20;
    private static final int[] SAMPLE_OFFSETS = {4, 8, 12};

    public IslandSpawn(IEventBus modBus) {
        var features = DeferredRegister.create(Registries.FEATURE, "island_test");
        features.register("island_shell", () -> new IslandShellFeature());
        features.register("island_lake", () -> new IslandLakeFeature(true));
        features.register("natural_lake", () -> new IslandLakeFeature(false));
        features.register(modBus);
        STRUCTURES.register(modBus);
        var pieceTypes = DeferredRegister.create(Registries.STRUCTURE_PIECE, "island_test");
        StationLot.TYPE = pieceTypes.register("station_lot", () -> (StructurePieceType.ContextlessType) StationLot::new);
        StationGrading.TYPE = pieceTypes.register("station_grading", () -> (StructurePieceType.ContextlessType) StationGrading::new);
        pieceTypes.register(modBus);
        var densityTypes = DeferredRegister.create(Registries.DENSITY_FUNCTION_TYPE, "island_test");
        densityTypes.register("island_cells", IslandCells.CODEC::codec);
        densityTypes.register("vertical_shift", IslandVerticalShift.CODEC::codec);
        densityTypes.register("island_caves", IslandCaveDensity.CODEC::codec);
        densityTypes.register(modBus);
        var biomeSources = DeferredRegister.create(Registries.BIOME_SOURCE, "island_test");
        biomeSources.register("native_islands", () -> IslandBiomeSource.CODEC);
        biomeSources.register(modBus);
        modBus.addListener(IslandMapNetwork::register);
        modBus.addListener(IslandSpawn::warmRotations);
        NeoForge.EVENT_BUS.addListener(IslandSpawn::chooseSpawn);
        NeoForge.EVENT_BUS.addListener(StationIndex::onChunk);
        NeoForge.EVENT_BUS.addListener(IslandSpawn::registerMapCommand);
    }

    private static void warmRotations(FMLCommonSetupEvent event) {
        // Vanilla initializes each rotation's direction map on first use without synchronization.
        event.enqueueWork(() -> {
            for (var rotation : OctahedralGroup.values()) {
                rotation.rotate(Direction.NORTH);
            }
        });
    }

    private static void chooseSpawn(LevelEvent.CreateSpawnPosition event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !isIslandWorld(level)) {
            return;
        }

        Random random = new Random(level.getSeed() ^ 0x653B64D8A775D21FL);
        int anchorX = (random.nextInt(65) - 32) * 16;
        int anchorZ = (random.nextInt(65) - 32) * 16;
        for (IslandBand band : IslandBand.spawnOrder()) {
            BlockPos feet = findIsland(level, band, anchorX, anchorZ);
            if (feet != null) {
                level.setDefaultSpawnPos(feet, 0.0F);
                level.getGameRules().getRule(GameRules.RULE_SPAWN_RADIUS).set(0, level.getServer());
                event.setCanceled(true);
                LogUtils.getLogger().info("Island world spawn at {} ({})", feet, band.name());
                return;
            }
        }
        LogUtils.getLogger().warn("No safe island spawn found near {}, {}", anchorX, anchorZ);
    }

    private static BlockPos findIsland(ServerLevel level, IslandBand band, int anchorX, int anchorZ) {
        var randomState = level.getChunkSource().randomState();
        DensityFunction density = randomState.router().initialDensityWithoutJaggedness();
        BlockPos safeSingleBlock = null;
        for (int ring = 0; ring <= SEARCH_RINGS; ring++) {
            for (int dz = -ring; dz <= ring; dz++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    int x = anchorX + dx * SEARCH_SPACING;
                    int z = anchorZ + dz * SEARCH_SPACING;
                    if (density.compute(new DensityFunction.SinglePointContext(x + 8, band.terrainSampleY(), z + 8)) <= 0) {
                        continue;
                    }
                    level.getChunk(x >> 4, z >> 4);
                    for (int ox : SAMPLE_OFFSETS) {
                        for (int oz : SAMPLE_OFFSETS) {
                            BlockPos feet = surface(level, x + ox, z + oz);
                            if (IslandBand.at(feet.getY()) != band || !standable(level, feet)) {
                                continue;
                            }
                            if (hasSafeRim(level, feet)) {
                                return feet;
                            }
                            if (safeSingleBlock == null) {
                                safeSingleBlock = feet;
                            }
                        }
                    }
                }
            }
            if (safeSingleBlock != null && ring >= 4) {
                return safeSingleBlock;
            }
        }
        return safeSingleBlock;
    }

    static boolean isIslandWorld(Level level) {
        return level.dimension().equals(Level.OVERWORLD) && level.dimensionTypeRegistration().is(ISLAND_DIMENSION);
    }

    private static BlockPos surface(ServerLevel level, int x, int z) {
        return new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
    }

    private static boolean hasSafeRim(ServerLevel level, BlockPos feet) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (!standable(level, feet.offset(dx, 0, dz))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean standable(ServerLevel level, BlockPos feet) {
        BlockPos ground = feet.below();
        var floor = level.getBlockState(ground);
        return level.getBlockState(feet).isAir()
            && level.getBlockState(feet.above()).isAir()
            && floor.getFluidState().isEmpty()
            && !floor.is(Blocks.MAGMA_BLOCK)
            && !floor.is(Blocks.POWDER_SNOW)
            && floor.isFaceSturdy(level, ground, Direction.UP);
    }

    private static void registerMapCommand(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("islandmap")
            .requires(source -> source.hasPermission(2))
            .then(Commands.argument("target", BlockPosArgument.blockPos()).executes(context -> {
                var player = context.getSource().getPlayerOrException();
                ServerLevel level = player.serverLevel();
                BlockPos target = BlockPosArgument.getBlockPos(context, "target");
                if (!isIslandWorld(level) || !level.getWorldBorder().isWithinBounds(target)
                    || Math.abs((long) target.getX() - player.getBlockX()) > 16384
                    || Math.abs((long) target.getZ() - player.getBlockZ()) > 16384) {
                    player.sendSystemMessage(Component.translatable("message.island_test.no_safe_landing"));
                    return 0;
                }
                level.getChunk(target.getX() >> 4, target.getZ() >> 4);
                IslandBand band = IslandBand.at(target.getY());
                for (int radius = 0; radius <= 4; radius++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        for (int dx = -radius; dx <= radius; dx++) {
                            if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                                continue;
                            }
                            int x = target.getX() + dx;
                            int z = target.getZ() + dz;
                            if (!level.hasChunk(x >> 4, z >> 4)) {
                                continue;
                            }
                            BlockPos feet = surface(level, x, z);
                            if (IslandBand.at(feet.getY()) == band
                                && level.getWorldBorder().isWithinBounds(feet) && standable(level, feet)) {
                                player.resetFallDistance();
                                player.teleportTo(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
                                return 1;
                            }
                        }
                    }
                }
                player.sendSystemMessage(Component.translatable("message.island_test.no_safe_landing"));
                return 0;
            })));
    }
}
