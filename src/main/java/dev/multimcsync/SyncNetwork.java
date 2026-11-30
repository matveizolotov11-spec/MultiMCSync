package dev.multimcsync;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;

import java.io.*;
import java.net.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Synchronizes input and outgoing chat/commands between local Minecraft instances.
 */
public final class SyncNetwork {
    private static final int PORT = 39126;
    private static final byte STATE_FRAME = 0;
    private static final byte MESSAGE_FRAME = 1;
    private static final AtomicBoolean HOST = new AtomicBoolean(false);
    private static final AtomicBoolean FOLLOWER = new AtomicBoolean(false);
    private static volatile SyncState latest = new SyncState();
    private static volatile ServerSocket server;
    private static volatile Socket followerSocket;
    private static volatile boolean appliedOnClient;

    private static final CopyOnWriteArrayList<Peer> peers = new CopyOnWriteArrayList<>();
    private static final ConcurrentLinkedQueue<ForwardedMessage> incomingMessages = new ConcurrentLinkedQueue<>();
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
                Peer peer = new Peer(socket.accept());
                peers.add(peer);
                IO.submit(() -> writePeer(peer));
            } catch (IOException e) {
                break;
            }
        }
    }

    private static void writePeer(Peer peer) {
        try (peer.socket;
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(peer.socket.getOutputStream()))) {
            peer.out = out;
            while (HOST.get() && !peer.socket.isClosed()) {
                SyncState state = latest;
                synchronized (out) {
                    out.writeByte(STATE_FRAME);
                    out.writeFloat(state.yaw);
                    out.writeFloat(state.pitch);
                    out.writeInt(state.keys.size());
                    for (Map.Entry<String, Boolean> entry : state.keys.entrySet()) {
                        out.writeUTF(entry.getKey());
                        out.writeBoolean(entry.getValue());
                    }
                    ForwardedMessage message;
                    while ((message = peer.messages.poll()) != null) {
                        out.writeByte(MESSAGE_FRAME);
                        out.writeBoolean(message.command);
                        out.writeUTF(message.content);
                    }
                    out.flush();
                }
                Thread.sleep(20);
            }
        } catch (Exception ignored) {
            // A follower closing its window is normal.
        } finally {
            peers.remove(peer);
        }
    }

    private static void readFollower(Socket socket) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
            while (FOLLOWER.get() && !socket.isClosed()) {
                byte frame = in.readByte();
                if (frame == STATE_FRAME) {
                    SyncState state = new SyncState();
                    state.yaw = in.readFloat();
                    state.pitch = in.readFloat();
                    int count = in.readInt();
                    if (count < 0 || count > 64) throw new IOException("Invalid key count");
                    for (int i = 0; i < count; i++) {
                        state.keys.put(in.readUTF(), in.readBoolean());
                    }
                    latest = state;
                } else if (frame == MESSAGE_FRAME) {
                    boolean command = in.readBoolean();
                    String content = in.readUTF();
                    if (content.length() <= 256) incomingMessages.add(new ForwardedMessage(command, content));
                } else {
                    throw new IOException("Unknown frame type");
                }
            }
        } catch (Exception ignored) {
            FOLLOWER.set(false);
        }
    }

    /** Called by Fabric chat/command events in the host instance. */
    public static void publishMessage(boolean command, String content) {
        if (!HOST.get() || content == null || content.isBlank() || content.length() > 256) return;
        ForwardedMessage message = new ForwardedMessage(command, content);
        for (Peer peer : peers) peer.messages.add(message);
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

        for (int i = 0; i < 9; i++) put(state, "slot" + i, options.keyHotbarSlots[i]);
        latest = state;
    }

    private static void put(SyncState state, String name, KeyMapping key) {
        state.keys.put(name, key.isDown());
    }

    /** Must be called on the Minecraft client thread. */
    public static void applyPendingState(Minecraft client) {
        if (!FOLLOWER.get() || client.player == null || client.options == null) {
            if (appliedOnClient && client.options != null) {
                releaseAll(client.options);
                appliedOnClient = false;
            }
            return;
        }

        ForwardedMessage message;
        while ((message = incomingMessages.poll()) != null) {
            if (client.player.connection != null) {
                if (message.command) client.player.connection.sendCommand(message.content);
                else client.player.connection.sendChat(message.content);
            }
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
        for (int i = 0; i < 9; i++) clickOnPress(options.keyHotbarSlots[i], state, "slot" + i);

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
        for (Peer peer : peers) {
            try { peer.socket.close(); } catch (IOException ignored) {}
        }
        peers.clear();
        incomingMessages.clear();
        server = null;
        followerSocket = null;
        latest = new SyncState();
    }

    private static final class Peer {
        final Socket socket;
        final ConcurrentLinkedQueue<ForwardedMessage> messages = new ConcurrentLinkedQueue<>();
        volatile DataOutputStream out;
        Peer(Socket socket) { this.socket = socket; }
    }

    private record ForwardedMessage(boolean command, String content) {}
}
