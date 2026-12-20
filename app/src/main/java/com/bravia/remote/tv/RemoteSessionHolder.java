package com.bravia.remote.tv;

import com.bravia.remote.proto.RemoteKeyCode;

/**
 * Shared reference to the active live Remote Protocol v2 session so GamePadActivity
 * and ToolsActivity can send instant zero-latency keys without reconnecting.
 */
public final class RemoteSessionHolder {
    private static volatile TvRemoteClient activeClient;

    private RemoteSessionHolder() {}

    public static void set(TvRemoteClient client) {
        activeClient = client;
    }

    public static TvRemoteClient get() {
        return activeClient;
    }

    public static boolean sendKey(int keyCode) {
        return sendKey(keyCode, RemoteKeyCode.DIR_SHORT);
    }

    public static boolean sendKey(int keyCode, int direction) {
        TvRemoteClient c = activeClient;
        if (c != null && c.isConnected()) {
            c.sendKey(keyCode, direction);
            return true;
        }
        return false;
    }
}
