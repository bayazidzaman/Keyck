package com.keyck.android.backend;

/**
 * Pluggable input injection backend.
 * Milestone 1 implements RootInputBackend (Magisk root daemon over Unix socket).
 * Milestone 4 can add ShizukuInputBackend without touching SessionManager or protocol.
 */
public interface InputBackend {
    boolean connect();
    boolean isReady();
    void wakeScreen();
    void injectMouseMove(float x, float y, int buttonState);
    void injectMouseButton(float x, float y, int button, boolean down, int buttonState);
    void injectMouseScroll(float x, float y, float vScroll, float hScroll);
    void injectKey(int androidKeyCode, int action, int metaState);
    void releaseAll();
    void disconnect();
}
