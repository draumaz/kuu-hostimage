// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

import java.io.IOException;

/** Serialized by UsbHandlerLegacy. Only Backend knows ConfigFS paths and property names. */
final class KuuImageSwitch {
    static final long LIMIT = 8L << 30;
    static final long TIMEOUT = 15_000;
    enum Phase { IDLE, PICKING, STAGING, SWITCHING, ACTIVE, RESTORING, ERROR }
    interface Backend {
        String config();
        boolean ready(String config) throws IOException;
        boolean owned() throws IOException;
        boolean empty() throws IOException;
        String attributes() throws IOException;
        void save(String config, String attributes) throws IOException;
        void select(String config);
        void attributes(String bits) throws IOException;
        void mount() throws IOException;
        void eject() throws IOException;
        void finish(String config) throws IOException;
    }
    static boolean validCommand(String[] args) {
        return (args.length == 1 && ("status".equals(args[0]) || "stop".equals(args[0])))
                || (args.length == 2 && "request".equals(args[0])
                    && ("disk".equals(args[1]) || "cdrom".equals(args[1])));
    }

    boolean accepts(int current, int callback) {
        return phase == Phase.PICKING && current == callback;
    }

    static boolean valid(long size, boolean optical) {
        return optical ? size >= 300 * 2048 && size <= 2359293952L && size % 2048 == 0
                : size > 0 && size <= LIMIT && size % 512 == 0;
    }
    static boolean normal(String c) {
        return c.matches("none|adb|(?:mtp|ptp|midi)(?:,adb)?");
    }
    final Backend io;
    Phase phase = Phase.IDLE;
    String error;
    String prior, bits, target;
    private long deadline, detached, expiry, maxExpiry;
    private boolean seenCable;
    private int retries;
    boolean enumerated;
    private boolean waitingForBind;
    private boolean optical;

    KuuImageSwitch(Backend backend) { io = backend; }

    boolean ownsUsb() {
        return prior != null;
    }

    String probe(boolean allowed) {
        if (!allowed) return "POLICY_BLOCKED";
        try {
            String current = io.config();
            if (!normal(current)) return "USB_MODE";
            if (!io.ready(current)) return "USB_NOT_READY";
        } catch (IOException | RuntimeException e) {
            return "CONTROLLER_ACCESS";
        }
        try {
            if (!io.empty()) return "USB_IN_USE";
            if (!io.attributes().matches("[01]{3}")) return "NO_LUN";
            return null;
        } catch (IOException | RuntimeException e) {
            return "LUN_ACCESS";
        }
    }

    void start(long now, boolean cd, boolean adb) throws IOException {
        String saved = io.config();
        if (ownsUsb() || !normal(saved) || adb != saved.endsWith("adb")
                || !io.ready(saved) || !io.empty()) throw new IOException();
        String attrs = io.attributes();
        if (!attrs.matches("[01]{3}")) throw new IOException();
        io.save(saved, attrs);
        prior = saved;
        bits = attrs;
        target = adb ? "mass_storage,adb" : "mass_storage";
        optical = cd;
        phase = Phase.SWITCHING;
        waitingForBind = false;
        enumerated = seenCable = false;
        detached = 0;
        deadline = now + TIMEOUT;
        io.select("none");
    }

    void recover(long now, String saved, String attrs) {
        prior = saved;
        bits = attrs;
        restore(now, "INTERRUPTED");
    }

    void restore(long now, String reason) {
        if (phase == Phase.RESTORING) return;
        error = reason;
        phase = Phase.RESTORING;
        waitingForBind = false;
        enumerated = false;
        retries = 0;
        deadline = now + TIMEOUT;
        try {
            io.select("none");
        } catch (RuntimeException e) {
            failed();
        }
    }

    private void failed() {
        phase = Phase.ERROR;
        error = "RESTORE_FAILED";
    }

    // "configured" is an event from this binding, never inferred from sys.usb.state.
    void tick(long now, boolean allowed, boolean cable, boolean configured, String resume) {
        try {
            if (phase == Phase.RESTORING) {
                if (now >= deadline) { failed(); return; }
                if (!waitingForBind) {
                    if (!io.ready("none")) return;
                    if (!io.empty()) {
                        if (!io.owned()) { failed(); return; }
                        try {
                            io.eject();
                        } catch (IOException locked) {
                            if (++retries >= 4) failed();
                            else error = "BUSY";
                            return;
                        }
                        if (!io.empty()) { failed(); return; }
                    }
                    io.attributes(bits);
                    if (!bits.equals(io.attributes()) || !normal(resume)) { failed(); return; }
                    target = resume;
                    waitingForBind = true;
                    deadline = now + TIMEOUT;
                    io.select(target);
                } else if (!resume.equals(target)) {
                    waitingForBind = false;
                    io.select("none");
                } else if (io.ready(target) && io.empty()) {
                    io.finish(target);
                    prior = null;
                    phase = Phase.IDLE;
                    if ("BUSY".equals(error)) error = null;
                }
                return;
            }
            if (phase != Phase.SWITCHING && phase != Phase.ACTIVE) return;
            if (!allowed) { restore(now, "POLICY_BLOCKED"); return; }
            String expected = optical ? "111" : "110";
            if (phase == Phase.SWITCHING) {
                if (now >= deadline) { restore(now, "USB_TIMEOUT"); return; }
                if (!waitingForBind) {
                    if (!io.ready("none")) return;
                    if (!io.empty()) { restore(now, "BUSY"); return; }
                    io.attributes(expected);
                    if (!expected.equals(io.attributes()) || !io.empty()) throw new IOException();
                    io.mount();
                    if (!io.owned() || !expected.equals(io.attributes())) throw new IOException();
                    waitingForBind = true;
                    deadline = now + TIMEOUT;
                    io.select(target);
                    return;
                }
                if (!io.ready(target)) return;
                phase = Phase.ACTIVE;
                expiry = now + 300_000;
                maxExpiry = now + 3_600_000;
            }
            if (io.empty()) { restore(now, null); return; } // Host ejected.
            if (!io.ready(target) || !io.owned() || !expected.equals(io.attributes())) {
                throw new IOException();
            }
            if (configured) expiry = maxExpiry;
            enumerated = configured;
            seenCable |= cable;
            if (cable) detached = 0;
            else if (seenCable && detached == 0) detached = now;
            if (detached != 0 && now - detached >= 2500) restore(now, null);
            else if (now >= expiry) restore(now, "USB_TIMEOUT");
        } catch (IOException | RuntimeException e) {
            if (phase == Phase.RESTORING) failed();
            else restore(now, "USB_ERROR");
        }
    }
}
