package com.airsheep.skyislands;

import java.util.Locale;

import com.mojang.logging.LogUtils;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.registries.RegisterEvent;

@Mod(SkyIslands.ID)
public final class SkyIslands {
    static final String ID = "sky_islands";

    public SkyIslands(IEventBus modBus) {
        modBus.addListener(this::register);
        NeoForge.EVENT_BUS.addListener(this::spawn);
        NeoForge.EVENT_BUS.addListener(this::commands);
    }

    private void register(RegisterEvent event) {
        event.register(Registries.DENSITY_FUNCTION_TYPE, ResourceLocation.fromNamespaceAndPath(ID, "terrain"),
            IslandTerrain.CODEC::codec);
        event.register(Registries.BIOME_SOURCE, ResourceLocation.fromNamespaceAndPath(ID, "surface"),
            () -> IslandBiomes.CODEC);
        event.register(Registries.FEATURE, ResourceLocation.fromNamespaceAndPath(ID, "beach_pebbles"), BeachPebbles::new);
    }

    static IslandTerrain terrain(ServerLevel level) {
        return IslandTerrain.unwrap(level.getChunkSource().randomState().router().depth());
    }

    private void spawn(LevelEvent.CreateSpawnPosition event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        IslandTerrain terrain = terrain(level);
        if (terrain == null) return;
        BlockPos pos = findSpawn(terrain.layout());
        event.getSettings().setSpawn(pos, 0);
        event.setCanceled(true);
        LogUtils.getLogger().info("Sky islands spawn at {}", pos.toShortString());
    }

    private static BlockPos findSpawn(IslandLayout layout) {
        for (int distance = 0; distance <= 960; distance += 24) {
            for (int dz = -distance; dz <= distance; dz += 24) {
                for (int dx = -distance; dx <= distance; dx += 24) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != distance) continue;
                    var column = layout.column(dx, dz);
                    if (column.main() != null && column.plate().edge() >= 7) {
                        return new BlockPos(dx, (int) Math.ceil(column.main().top()) + 2, dz);
                    }
                }
            }
        }
        return new BlockPos(0, (int) Math.ceil(layout.column(0, 0).ground()) + 2, 0);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("skyislands").requires(source -> source.hasPermission(2))
            .then(Commands.literal("inspect")
                .executes(context -> inspect(context.getSource(), BlockPos.containing(context.getSource().getPosition())))
                .then(Commands.argument("position", BlockPosArgument.blockPos())
                    .executes(context -> inspect(context.getSource(), BlockPosArgument.getBlockPos(context, "position"))))));
    }

    private int inspect(net.minecraft.commands.CommandSourceStack source, BlockPos pos) {
        IslandTerrain terrain = terrain(source.getLevel());
        if (terrain == null) {
            source.sendFailure(Component.literal("This world does not use the Sky Islands preset."));
            return 0;
        }
        var column = terrain.layout().column(pos.getX(), pos.getZ());
        var plate = column.plate().plate();
        var main = column.main();
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
            "%s native=%s surface=%s plate=%s mean=%s fragment=%s base=%s main=%s satellites=%s ground=%.1f",
            pos.toShortString(), column.plate().nativeBiome(), column.surface(pos.getY()),
            plate == null ? "-" : Long.toUnsignedString(plate.id(), 16),
            plate == null ? "-" : String.format(Locale.ROOT, "%.1f", plate.mean()),
            main == null ? "-" : Long.toUnsignedString(column.fragment(), 16),
            main == null ? "-" : String.format(Locale.ROOT, "%.1f", column.base()),
            main == null ? "-" : String.format(Locale.ROOT, "%.1f..%.1f", main.bottom(), main.top()),
            column.satellites().stream().map(s -> String.format(Locale.ROOT, "%.1f..%.1f", s.bottom(), s.top())).toList(),
            column.ground())), false);
        return 1;
    }
}
