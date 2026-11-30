package dev.multimcsync;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public final class MultiMCSyncClient implements ClientModInitializer {
    private static KeyMapping toggleKey;

    @Override
    public void onInitializeClient() {
        ClientSendMessageEvents.CHAT.register(message -> SyncNetwork.publishMessage(false, message));
        ClientSendMessageEvents.COMMAND.register(command -> SyncNetwork.publishMessage(true, command));
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.multimcsync.toggle",
            GLFW.GLFW_KEY_F6,
            KeyMapping.Category.MISC
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.consumeClick()) {
                SyncNetwork.toggleRole();
                if (client.player != null) {
                    String role = SyncNetwork.isHost() ? "ВЕДУЩЕЕ ОКНО"
                        : SyncNetwork.isFollower() ? "ПОВТОРЯЮЩЕЕ ОКНО" : "ВЫКЛ";
                    client.gui.hud.setOverlayMessage(
                        Component.literal("MultiMCSync: " + role),
                        true
                    );
                }
            }

            if (client.player == null || client.level == null) {
                SyncNetwork.applyPendingState(client);
                return;
            }

            if (SyncNetwork.isHost()) {
                SyncNetwork.publishLocalState(client);
            }
            SyncNetwork.applyPendingState(client);
        });
    }
}
