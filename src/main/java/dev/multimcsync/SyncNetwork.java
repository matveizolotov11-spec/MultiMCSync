package dev.multimcsync;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;

import java.io.*;
import java.net.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.lwjgl.glfw.GLFW;

/** Synchronizes input and outgoing chat/commands between local Minecraft instances. */
public final class SyncNetwork {
    private static final int PORT = 39126;
    private static final int MAX_FOLLOWERS = 54; // 1 host + 54 followers = 55 game instances
    private static final byte STATE_FRAME = 0;
    private static final byte MESSAGE_FRAME = 1;
    private static final byte SCREEN_INPUT_FRAME = 2;
    private static final byte MOUSE_CLICK = 0;
    private static final byte MOUSE_RELEASE = 1;
    private static final byte MOUSE_DRAG = 2;
    private static final byte MOUSE_SCROLL = 3;
    private static final AtomicBoolean HOST = new AtomicBoolean(false);
    private static final AtomicBoolean FOLLOWER = new AtomicBoolean(false);
    private static final AtomicBoolean DISCOVERY_STARTED = new AtomicBoolean(false);
    private static volatile SyncState latest = new SyncState();
    private static volatile ServerSocket server;
    private static volatile Socket followerSocket;
    private static volatile boolean appliedOnClient;
    private static volatile boolean applyingRemoteInput;

    private static final CopyOnWriteArrayList<Peer> peers = new CopyOnWriteArrayList<>();
    private static final ConcurrentLinkedQueue<ForwardedMessage> incomingMessages = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<ScreenInput> incomingScreenInputs = new ConcurrentLinkedQueue<>();
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "MultiMCSync-Net");
        t.setDaemon(true);
        return t;
    });

    private SyncNetwork() {}

    public static boolean isHost() { return HOST.get(); }
    public static boolean isFollower() { return FOLLOWER.get(); }
    public static int followerCount() { return peers.size(); }
    public static boolean isApplyingRemoteInput() { return applyingRemoteInput; }

    /** Starts background discovery in every game instance. Followers join automatically once a host appears. */
    public static void startAutoDiscovery() {
        if (!DISCOVERY_STARTED.compareAndSet(false, true)) return;
        IO.submit(() -> {
            while (true) {
                if (!HOST.get() && !FOLLOWER.get()) {
                    Socket socket = new Socket();
                    try {
                        socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 350);
                        socket.setTcpNoDelay(true);
                        if (!HOST.get() && FOLLOWER.compareAndSet(false, true)) {
                            followerSocket = socket;
                            IO.submit(() -> readFollower(socket));
                        } else {
                            socket.close();
                        }
                    } catch (IOException ignored) {
                        try { socket.close(); } catch (IOException ignoredAgain) {}
                    }
                }
                try { Thread.sleep(500); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });
    }

    /** F6 is used only in the chosen leader window. Followers join without pressing F6. */
    public static synchronized void toggleRole() {
        if (HOST.get()) {
            stop();
            return;
        }
        if (FOLLOWER.get()) return;
        startHost();
    }

    private static void startHost() {
        try {
            ServerSocket socket = new ServerSocket();
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), MAX_FOLLOWERS);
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
                Socket accepted = socket.accept();
                accepted.setTcpNoDelay(true);
                if (peers.size() >= MAX_FOLLOWERS) {
                    accepted.close();
                    continue;
                }
                Peer peer = new Peer(accepted);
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
            while (HOST.get() && !peer.socket.isClosed()) {
                SyncState state = latest;
                synchronized (out) {
                    out.writeByte(STATE_FRAME);
                    out.writeFloat(state.yaw);
                    out.writeFloat(state.pitch);
                    out.writeInt(state.selectedSlot);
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
                    ScreenInput input;
                    while ((input = peer.screenInputs.poll()) != null) {
                        out.writeByte(SCREEN_INPUT_FRAME);
                        out.writeUTF(input.screenClass);
                        out.writeUTF(input.title);
                        out.writeInt(input.slotCount);
                        out.writeByte(input.action);
                        out.writeDouble(input.x);
                        out.writeDouble(input.y);
                        out.writeInt(input.button);
                        out.writeInt(input.modifiers);
                        out.writeDouble(input.dx);
                        out.writeDouble(input.dy);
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
                    state.selectedSlot = Math.max(0, Math.min(8, in.readInt()));
                    int count = in.readInt();
                    if (count < 0 || count > 64) throw new IOException("Invalid key count");
                    for (int i = 0; i < count; i++) state.keys.put(in.readUTF(), in.readBoolean());
                    latest = state;
                } else if (frame == MESSAGE_FRAME) {
                    boolean command = in.readBoolean();
                    String content = in.readUTF();
                    if (content.length() <= 256) incomingMessages.add(new ForwardedMessage(command, content));
                } else if (frame == SCREEN_INPUT_FRAME) {
                    String screenClass = in.readUTF();
                    String title = in.readUTF();
                    int slotCount = in.readInt();
                    byte action = in.readByte();
                    double x = in.readDouble();
                    double y = in.readDouble();
                    int button = in.readInt();
                    int modifiers = in.readInt();
                    double dx = in.readDouble();
                    double dy = in.readDouble();
                    if (action >= MOUSE_CLICK && action <= MOUSE_SCROLL
                        && Double.isFinite(x) && Double.isFinite(y)
                        && Math.abs(x) <= 2 && Math.abs(y) <= 2
                        && Double.isFinite(dx) && Double.isFinite(dy)) {
                        if (screenClass.length() <= 256 && title.length() <= 256 && slotCount >= 0 && slotCount <= 512
                            && incomingScreenInputs.size() < 256) {
                            incomingScreenInputs.add(new ScreenInput(screenClass, title, slotCount,
                                action, x, y, button, modifiers, dx, dy, System.nanoTime()));
                        }
                    }
                } else {
                    throw new IOException("Unknown frame type");
                }
            }
        } catch (Exception ignored) {
            // Discovery loop reconnects this instance automatically.
        } finally {
            FOLLOWER.set(false);
            if (followerSocket == socket) followerSocket = null;
        }
    }

    /** Forward a processed container-screen mouse event using normalized GUI coordinates. */
    public static void publishScreenInput(byte action, Screen screen, double x, double y,
                                          int button, int modifiers, double dx, double dy) {
        Minecraft client = Minecraft.getInstance();
        if (!HOST.get() || !(screen instanceof AbstractContainerScreen<?>)
            || screen.width <= 0 || screen.height <= 0 || client.player == null) return;
        int slotCount = client.player.containerMenu.slots.size();
        ScreenInput input = new ScreenInput(screen.getClass().getName(), screen.getTitle().getString(),
            slotCount, action, x / screen.width, y / screen.height, button, modifiers,
            dx / screen.width, dy / screen.height, System.nanoTime());
        for (Peer peer : peers) peer.screenInputs.add(input);
    }

    /** Called by Fabric chat/command events in the host instance. */
    public static void publishMessage(boolean command, String content) {
        if (!HOST.get() || content == null || content.isBlank() || content.length() > 256) return;
        ForwardedMessage message = new ForwardedMessage(command, content);
        for (Peer peer : peers) peer.messages.add(message);
    }

    public static void publishLocalState(Minecraft client) {
        if (!HOST.get() || client.player == null) return;
        // Release mirrored controls whenever this host window is not focused.
        boolean focused = GLFW.glfwGetWindowAttrib(GLFW.glfwGetCurrentContext(), GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
        SyncState state = new SyncState();
        state.yaw = client.player.getYRot();
        state.pitch = client.player.getXRot();
        state.selectedSlot = client.player.getInventory().getSelectedSlot();
        Options options = client.options;

        if (!focused) {
            latest = state;
            return;
        }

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
        put(state, "pick", options.keyPickItem);
        for (int i = 0; i < 9; i++) put(state, "slot" + i, options.keyHotbarSlots[i]);
        latest = state;
    }

    private static void put(SyncState state, String name, KeyMapping key) {
        state.keys.put(name, key.isDown());
    }

    /** Must be called on the Minecraft client thread. */
    public static void applyPendingState(Minecraft client) {
        boolean focused = GLFW.glfwGetWindowAttrib(GLFW.glfwGetCurrentContext(), GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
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

        applyPendingScreenInputs(client);
        SyncState state = latest;
        Options options = client.options;
        hold(options.keyUp, state, "forward");
        hold(options.keyDown, state, "back");
        hold(options.keyLeft, state, "left");
        hold(options.keyRight, state, "right");
        hold(options.keyJump, state, "jump");
        hold(options.keyShift, state, "sneak");
        hold(options.keySprint, state, "sprint");
        // Vanilla starts an attack from KeyMapping's click counter, not only
        // from isDown(). Mirror the rising edge as a click and keep the key held
        // so continuous mining/attacking continues on the follower.
        clickOnPress(options.keyAttack, state, "attack");
        hold(options.keyAttack, state, "attack");
        hold(options.keyUse, state, "use");
        clickOnPress(options.keyInventory, state, "inventory");
        clickOnPress(options.keyDrop, state, "drop");
        clickOnPress(options.keyPickItem, state, "pick");
        for (int i = 0; i < 9; i++) clickOnPress(options.keyHotbarSlots[i], state, "slot" + i);

        // Camera angles and selected hotbar slot are authoritative from the leader.
        client.player.setYRot(state.yaw);
        client.player.setXRot(state.pitch);
        client.player.getInventory().setSelectedSlot(state.selectedSlot);
        appliedOnClient = true;
    }

    private static void applyPendingScreenInputs(Minecraft client) {
        Screen screen = client.gui.screen();
        if (!(screen instanceof AbstractContainerScreen<?>) || client.player == null) return;
        int localSlotCount = client.player.containerMenu.slots.size();
        String localClass = screen.getClass().getName();
        String localTitle = screen.getTitle().getString();
        ScreenInput input;
        applyingRemoteInput = true;
        try {
            while ((input = incomingScreenInputs.peek()) != null) {
                // Do not replay a click into a different menu. Custom server menus can
                // open at different times on each instance; wait briefly for a match.
                if (System.nanoTime() - input.receivedAtNanos > TimeUnit.SECONDS.toNanos(2)) {
                    incomingScreenInputs.poll();
                    continue;
                }
                if (!input.screenClass.equals(localClass) || !input.title.equals(localTitle)
                    || input.slotCount != localSlotCount) return;
                incomingScreenInputs.poll();
                double x = input.x * screen.width;
                double y = input.y * screen.height;
                MouseButtonEvent event = new MouseButtonEvent(x, y,
                    new MouseButtonInfo(input.button, input.modifiers));
                switch (input.action) {
                    case MOUSE_CLICK -> screen.mouseClicked(event, false);
                    case MOUSE_RELEASE -> screen.mouseReleased(event);
                    case MOUSE_DRAG -> screen.mouseDragged(event,
                        input.dx * screen.width, input.dy * screen.height);
                    case MOUSE_SCROLL -> screen.mouseScrolled(x, y, input.dx, input.dy);
                    default -> { }
                }
            }
        } finally {
            applyingRemoteInput = false;
        }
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
        options.keyPickItem.setDown(false);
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
        incomingScreenInputs.clear();
        server = null;
        followerSocket = null;
        latest = new SyncState();
    }

    private static final class Peer {
        final Socket socket;
        final ConcurrentLinkedQueue<ForwardedMessage> messages = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<ScreenInput> screenInputs = new ConcurrentLinkedQueue<>();
        Peer(Socket socket) { this.socket = socket; }
    }

    private record ForwardedMessage(boolean command, String content) {}
    private record ScreenInput(String screenClass, String title, int slotCount, byte action,
                               double x, double y, int button, int modifiers, double dx, double dy,
                               long receivedAtNanos) {}
}
