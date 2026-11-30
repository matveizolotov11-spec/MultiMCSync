package dev.multimcsync;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public final class MultiMCSyncClient implements ClientModInitializer {
    private static KeyMapping toggleKey;
    private static boolean enabled;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.multimcsync.toggle",
            GLFW.GLFW_KEY_F6,
            KeyMapping.Category.MISC
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.consumeClick()) {
                SyncNetwork.toggleRole();
                enabled = SyncNetwork.isHost() || SyncNetwork.isFollower();
                if (client.player != null) {
                    String role = SyncNetwork.isHost() ? "ВЕДУЩЕЕ ОКНО"
                        : SyncNetwork.isFollower() ? "ПОВТОРЯЮЩЕЕ ОКНО" : "ВЫКЛ";
                    client.player.displayClientMessage(
                        Component.literal("MultiMCSync: " + role),
                        true
                    );
                }
            }

            if (client.player == null || client.level == null) return;

            if (SyncNetwork.isHost()) {
                SyncNetwork.publishLocalState(client);
            } else if (SyncNetwork.isFollower()) {
                SyncNetwork.applyPendingState(client);
            }
        });
    }

    static boolean isEnabled() {
        return enabled;
    }
}
