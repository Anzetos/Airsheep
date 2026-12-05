package com.airsheep.worldgen;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/** Keeps the existing feature ID for saved world settings and finishes station paths after vegetation. */
final class IslandShellFeature extends Feature<NoneFeatureConfiguration> {
    IslandShellFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        return StationGrading.finishPaths(context.level(), new ChunkPos(context.origin()));
    }
}
