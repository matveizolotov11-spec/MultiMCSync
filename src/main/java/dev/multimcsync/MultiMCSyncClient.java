package dev.multimcsync;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public final class MultiMCSyncClient implements ClientModInitializer {
    private static KeyMapping toggleKey;

    @Override
    public void onInitializeClient() {
        SyncNetwork.startAutoDiscovery();

        // Mirror actual GUI input only for container screens (chests, barrels, shulkers, etc.).
        ScreenEvents.BEFORE_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            // Followers must not accept local GUI input. Remote events are explicitly allowed
            // while SyncNetwork replays the leader's click/drag/scroll.
            ScreenMouseEvents.allowMouseClick(screen).register((s, event) ->
                !SyncNetwork.isFollower() || SyncNetwork.isApplyingRemoteInput());
            ScreenMouseEvents.allowMouseRelease(screen).register((s, event) ->
                !SyncNetwork.isFollower() || SyncNetwork.isApplyingRemoteInput());
            ScreenMouseEvents.allowMouseDrag(screen).register((s, event, dx, dy) ->
                !SyncNetwork.isFollower() || SyncNetwork.isApplyingRemoteInput());
            ScreenMouseEvents.allowMouseScroll(screen).register((s, x, y, dx, dy) ->
                !SyncNetwork.isFollower() || SyncNetwork.isApplyingRemoteInput());
            ScreenKeyboardEvents.allowKeyPress(screen).register((s, event) ->
                !SyncNetwork.isFollower() || SyncNetwork.isApplyingRemoteInput());
            ScreenKeyboardEvents.allowKeyRelease(screen).register((s, event) ->
                !SyncNetwork.isFollower() || SyncNetwork.isApplyingRemoteInput());
            ScreenKeyboardEvents.allowCharType(screen).register((s, event) ->
                !SyncNetwork.isFollower() || SyncNetwork.isApplyingRemoteInput());

            if (!(screen instanceof AbstractContainerScreen<?>)) return;
            ScreenMouseEvents.afterMouseClick(screen).register((s, event, consumed) -> {
                SyncNetwork.publishScreenInput((byte) 0, s, event.x(), event.y(),
                    event.button(), event.modifiers(), 0, 0);
                return false;
            });
            ScreenMouseEvents.afterMouseRelease(screen).register((s, event, consumed) -> {
                SyncNetwork.publishScreenInput((byte) 1, s, event.x(), event.y(),
                    event.button(), event.modifiers(), 0, 0);
                return false;
            });
            ScreenMouseEvents.afterMouseDrag(screen).register((s, event, dx, dy, consumed) -> {
                SyncNetwork.publishScreenInput((byte) 2, s, event.x(), event.y(),
                    event.button(), event.modifiers(), dx, dy);
                return false;
            });
            ScreenMouseEvents.afterMouseScroll(screen).register((s, x, y, dx, dy, consumed) -> {
                SyncNetwork.publishScreenInput((byte) 3, s, x, y, 0, 0, dx, dy);
                return false;
            });
        });
        ClientSendMessageEvents.CHAT.register(message -> SyncNetwork.publishMessage(false, message));
        ClientSendMessageEvents.COMMAND.register(command -> SyncNetwork.publishMessage(true, command));
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.multimcsync.toggle",
            GLFW.GLFW_KEY_F6,
            KeyMapping.Category.MISC
        ));

        // Apply the leader's controls at the start of the tick, before vanilla
        // calculates movement and processes the player's actions.
        ClientTickEvents.START_CLIENT_TICK.register(SyncNetwork::applyPendingState);

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.consumeClick()) {
                SyncNetwork.toggleRole();
                if (client.player != null) {
                    String role = SyncNetwork.isHost() ? "ГЛАВНОЕ ОКНО"
                        : SyncNetwork.isFollower() ? "ПОДКЛЮЧЕНО К ГЛАВНОМУ" : "ПОИСК ГЛАВНОГО";
                    client.gui.hud.setOverlayMessage(Component.literal("MultiMCSync: " + role), true);
                }
            }

            if (client.player != null && client.level != null && SyncNetwork.isHost()) {
                SyncNetwork.publishLocalState(client);
            }
        });
    }
}
