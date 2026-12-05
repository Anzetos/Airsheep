package com.airsheep.worldgen;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = "island_test", value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
final class IslandMapClient {
    static void receive(IslandMapNetwork.Reply reply) {
        IslandChartCache.receive(reply);
    }

    static final KeyMapping OPEN = new KeyMapping("key.island_test.map", InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_M, "key.categories.island_test");

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(OPEN);
    }

    @EventBusSubscriber(modid = "island_test", value = Dist.CLIENT)
    static final class Input {
        @SubscribeEvent
        public static void tick(ClientTickEvent.Post event) {
            var game = Minecraft.getInstance();
            while (OPEN.consumeClick()) {
                if (game.screen == null && game.level != null && IslandSpawn.isIslandWorld(game.level)) {
                    game.setScreen(new IslandMapScreen());
                }
            }
        }
    }
}
