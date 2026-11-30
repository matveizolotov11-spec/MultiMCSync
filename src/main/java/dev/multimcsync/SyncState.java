package dev.multimcsync;

import java.util.LinkedHashMap;
import java.util.Map;

public final class SyncState {
    public float yaw;
    public float pitch;
    public final Map<String, Boolean> keys = new LinkedHashMap<>();

    public SyncState copy() {
        SyncState s = new SyncState();
        s.yaw = yaw;
        s.pitch = pitch;
        s.keys.putAll(keys);
        return s;
    }
}
