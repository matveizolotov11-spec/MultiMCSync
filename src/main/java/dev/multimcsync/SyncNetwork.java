package dev.multimcsync;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;

import java.io.*;
import java.net.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Synchronizes input between Minecraft instances on this computer only.
 * Start the host instance first with F6, then press F6 in each follower.
 */
public final class SyncNetwork {
    private static final int PORT = 39126;
    private static final AtomicBoolean HOST = new AtomicBoolean(false);
    private static final AtomicBoolean FOLLOWER = new AtomicBoolean(false);
    private static volatile SyncState latest = new SyncState();
    private static volatile ServerSocket server;
    private static volatile Socket followerSocket;
    private static volatile boolean appliedOnClient;

    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "MultiMCSync-Net");
        t.setDaemon(true);
        return t;
    });

    private SyncNetwork() {}

    public static boolean isHost() { return HOST.get(); }
    public static boolean isFollower() { return FOLLOWER.get(); }

    public static synchronized void toggleRole() {
        if (HOST.get() || FOLLOWER.get()) {
            stop();
            return;
        }

        // Follower instances connect to the host. If no host exists yet,
        // this instance becomes the host; therefore start the main window first.
        try {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress("127.0.0.1", PORT), 800);
            followerSocket = socket;
            FOLLOWER.set(true);
            IO.submit(() -> readFollower(socket));
        } catch (IOException noHost) {
            startHost();
        }
    }

    private static void startHost() {
        try {
            ServerSocket socket = new ServerSocket();
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 20);
            server = socket;
            HOST.set(true);
            IO.submit(() -> acceptLoop(socket));
        } catch (IOException ignored) {
            HOST.set(false);
        }
    }

    private static void acceptLoop(ServerSocket socket) {
        while (HOST.get() && !socket.isClosed()) {
            try {
                Socket peer = socket.accept();
                IO.submit(() -> writePeer(peer));
            } catch (IOException e) {
                break;
            }
        }
    }

    private static void writePeer(Socket peer) {
        try (peer; DataOutputStream out =
                 new DataOutputStream(new BufferedOutputStream(peer.getOutputStream()))) {
            while (HOST.get() && !peer.isClosed()) {
                SyncState state = latest;
                out.writeFloat(state.yaw);
                out.writeFloat(state.pitch);
                out.writeInt(state.keys.size());
                for (Map.Entry<String, Boolean> entry : state.keys.entrySet()) {
                    out.writeUTF(entry.getKey());
                    out.writeBoolean(entry.getValue());
                }
                out.flush();
                Thread.sleep(20);
            }
        } catch (Exception ignored) {
            // A follower closing its window is normal.
        }
    }

    private static void readFollower(Socket socket) {
        try (DataInputStream in =
                 new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
            while (FOLLOWER.get() && !socket.isClosed()) {
                SyncState state = new SyncState();
                state.yaw = in.readFloat();
                state.pitch = in.readFloat();
                int count = in.readInt();
                if (count < 0 || count > 64) throw new IOException("Invalid key count");
                for (int i = 0; i < count; i++) {
                    state.keys.put(in.readUTF(), in.readBoolean());
                }
                latest = state;
            }
        } catch (Exception ignored) {
            FOLLOWER.set(false);
        }
    }

    public static void publishLocalState(Minecraft client) {
        if (!HOST.get() || client.player == null) return;

        SyncState state = new SyncState();
        state.yaw = client.player.getYRot();
        state.pitch = client.player.getXRot();
        Options options = client.options;

        put(state, "forward", options.keyUp);
        put(state, "back", options.keyDown);
        put(state, "left", options.keyLeft);
        put(state, "right", options.keyRight);
        put(state, "jump", options.keyJump);
        put(state, "sneak", options.keyShift);
        put(state, "sprint", options.keySprint);
        put(state, "attack", options.keyAttack);
        put(state, "use", options.keyUse);
        put(state, "inventory", options.keyInventory);
        put(state, "drop", options.keyDrop);

        for (int i = 0; i < 9; i++) {
            put(state, "slot" + i, options.keyHotbarSlots[i]);
        }
        latest = state;
    }

    private static void put(SyncState state, String name, KeyMapping key) {
        state.keys.put(name, key.isDown());
    }

    /**
     * Called on the Minecraft client thread every tick. Held actions are
     * mirrored continuously; one-shot actions are emitted only on a rising edge.
     */
    public static void applyPendingState(Minecraft client) {
        if (!FOLLOWER.get() || client.player == null || client.options == null) {
            if (appliedOnClient && client.options != null) {
                releaseAll(client.options);
                appliedOnClient = false;
            }
            return;
        }

        SyncState state = latest;
        Options options = client.options;

        hold(options.keyUp, state, "forward");
        hold(options.keyDown, state, "back");
        hold(options.keyLeft, state, "left");
        hold(options.keyRight, state, "right");
        hold(options.keyJump, state, "jump");
        hold(options.keyShift, state, "sneak");
        hold(options.keySprint, state, "sprint");
        hold(options.keyAttack, state, "attack");
        hold(options.keyUse, state, "use");

        clickOnPress(options.keyInventory, state, "inventory");
        clickOnPress(options.keyDrop, state, "drop");
        for (int i = 0; i < 9; i++) {
            clickOnPress(options.keyHotbarSlots[i], state, "slot" + i);
        }

        client.player.setYRot(state.yaw);
        client.player.setXRot(state.pitch);
        appliedOnClient = true;
    }

    private static void hold(KeyMapping key, SyncState state, String name) {
        key.setDown(Boolean.TRUE.equals(state.keys.get(name)));
    }

    private static void clickOnPress(KeyMapping key, SyncState state, String name) {
        boolean down = Boolean.TRUE.equals(state.keys.get(name));
        boolean wasDown = Boolean.TRUE.equals(previousKeys.put(name, down));
        if (down && !wasDown) KeyMapping.click(KeyMappingHelper.getBoundKeyOf(key));
    }

    private static final Map<String, Boolean> previousKeys = new LinkedHashMap<>();

    private static void releaseAll(Options options) {
        options.keyUp.setDown(false);
        options.keyDown.setDown(false);
        options.keyLeft.setDown(false);
        options.keyRight.setDown(false);
        options.keyJump.setDown(false);
        options.keyShift.setDown(false);
        options.keySprint.setDown(false);
        options.keyAttack.setDown(false);
        options.keyUse.setDown(false);
        options.keyInventory.setDown(false);
        options.keyDrop.setDown(false);
        for (KeyMapping key : options.keyHotbarSlots) key.setDown(false);
        previousKeys.clear();
    }

    public static synchronized void stop() {
        HOST.set(false);
        FOLLOWER.set(false);
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        try { if (followerSocket != null) followerSocket.close(); } catch (IOException ignored) {}
        server = null;
        followerSocket = null;
        latest = new SyncState();
    }
}
