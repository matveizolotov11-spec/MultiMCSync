package dev.multimcsync;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.KeyMapping;

import java.io.*;
import java.net.*;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Localhost-only transport. F6 starts/stops the leader. Follower windows
 * connect to 127.0.0.1:39126 using the same F6 key.
 *
 * NOTE: this initial 26.2 port deliberately isolates the transport from
 * Minecraft input injection. See README for the remaining implementation work.
 */
public final class SyncNetwork {
    private static final int PORT = 39126;
    private static final AtomicBoolean HOST = new AtomicBoolean(false);
    private static final AtomicBoolean FOLLOWER = new AtomicBoolean(false);
    private static volatile SyncState latest = new SyncState();
    private static volatile ServerSocket server;
    private static volatile Socket followerSocket;
    private static volatile DataOutputStream followerOut;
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
            followerSocket = new Socket();
            followerSocket.connect(new InetSocketAddress("127.0.0.1", PORT), 800);
            followerOut = new DataOutputStream(new BufferedOutputStream(followerSocket.getOutputStream()));
            FOLLOWER.set(true);
            IO.submit(() -> readFollower(followerSocket));
        } catch (IOException noHost) {
            startHost();
        }
    }

    private static void startHost() {
        try {
            server = new ServerSocket(PORT, 20, InetAddress.getLoopbackAddress());
            HOST.set(true);
            IO.submit(() -> acceptLoop(server));
        } catch (IOException e) {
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
        try (peer; DataOutputStream out = new DataOutputStream(new BufferedOutputStream(peer.getOutputStream()))) {
            while (HOST.get() && !peer.isClosed()) {
                SyncState s = latest;
                out.writeFloat(s.yaw);
                out.writeFloat(s.pitch);
                out.writeInt(s.keys.size());
                for (Map.Entry<String, Boolean> entry : s.keys.entrySet()) {
                    out.writeUTF(entry.getKey());
                    out.writeBoolean(entry.getValue());
                }
                out.flush();
                Thread.sleep(20);
            }
        } catch (Exception ignored) {}
    }

    private static void readFollower(Socket socket) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
            while (FOLLOWER.get() && !socket.isClosed()) {
                SyncState s = new SyncState();
                s.yaw = in.readFloat();
                s.pitch = in.readFloat();
                int count = in.readInt();
                if (count < 0 || count > 64) throw new IOException("Invalid key count");
                for (int i = 0; i < count; i++) s.keys.put(in.readUTF(), in.readBoolean());
                latest = s;
            }
        } catch (Exception ignored) {
            FOLLOWER.set(false);
        }
    }

    public static void publishLocalState(Minecraft client) {
        if (!HOST.get() || client.player == null) return;
        SyncState s = new SyncState();
        s.yaw = client.player.getYRot();
        s.pitch = client.player.getXRot();
        Options o = client.options;
        put(s, "forward", o.keyUp);
        put(s, "back", o.keyDown);
        put(s, "left", o.keyLeft);
        put(s, "right", o.keyRight);
        put(s, "jump", o.keyJump);
        put(s, "sneak", o.keyShift);
        put(s, "sprint", o.keySprint);
        put(s, "attack", o.keyAttack);
        put(s, "use", o.keyUse);
        put(s, "inventory", o.keyInventory);
        put(s, "drop", o.keyDrop);
        for (int i = 0; i < 9; i++) put(s, "slot" + i, o.keyHotbarSlots[i]);
        latest = s;
    }

    private static void put(SyncState s, String name, KeyMapping key) {
        s.keys.put(name, key.isDown());
    }

    public static void applyPendingState(Minecraft client) {
        // Input injection is intentionally left disabled until 26.2's
        // KeyMapping API is verified against the exact game build.
        // This avoids silently leaving synthetic keys stuck after disconnect.
    }

    public static synchronized void stop() {
        HOST.set(false);
        FOLLOWER.set(false);
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        try { if (followerSocket != null) followerSocket.close(); } catch (IOException ignored) {}
        server = null;
        followerSocket = null;
        followerOut = null;
        latest = new SyncState();
    }
}
