// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

import android.os.Environment;
import android.os.SystemProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class KuuImageGadget implements KuuImageSwitch.Backend {
    private static final String ROOT = KuuImageGuard.ROOT;
    private static final String LUN = KuuImageGuard.LUN;
    private static final String UDC = KuuImageProfile.UDC;
    private static final String PATH = KuuImageStore.IMAGE.getPath();
    private final AtomicFile journal = new AtomicFile(
            new File(Environment.getDataSystemDirectory(), "kuu-usb-state"));
    private final KuuUsbImage.Legacy usb;
    boolean configured;
    long length;

    KuuImageGadget(KuuUsbImage.Legacy legacy) { usb = legacy; }

    // On #188 ConfigFS nodes share one label. Restrict the service to these
    // fixed attributes and check the opened descriptor before any I/O.
    private static FileDescriptor openNode(String path, boolean write)
            throws IOException, ErrnoException {
        if (!KuuImageGuard.allowedNode(path, write)) throw new IOException();
        FileDescriptor fd = Os.open(path, (write ? OsConstants.O_WRONLY : OsConstants.O_RDONLY)
                | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0);
        boolean valid = false;
        try {
            StructStat st = Os.fstat(fd);
            valid = OsConstants.S_ISREG(st.st_mode)
                    && KuuImageGuard.safeNode(path, st.st_uid, st.st_gid, st.st_mode)
                    && KuuImageProfile.LABEL.equals(android.os.SELinux.getFileContext(fd));
            if (!valid) throw new IOException();
            return fd;
        } finally {
            if (!valid) Os.close(fd);
        }
    }

    private static String read(String path) throws IOException {
        try {
            FileDescriptor fd = openNode(path, false);
            try {
                byte[] bytes = new byte[4096];
                int n = Os.read(fd, bytes, 0, bytes.length);
                if (n == bytes.length) throw new IOException();
                if (n <= 0) return "";
                if (bytes[n - 1] == '\n') n--;
                return new String(bytes, 0, n, StandardCharsets.UTF_8);
            } finally {
                Os.close(fd);
            }
        } catch (ErrnoException e) {
            throw new IOException(e);
        }
    }

    private static void write(String attr, String value) throws IOException {
        // No O_CREAT or truncation. One ConfigFS store, including the eject newline.
        try {
            if (!KuuImageGuard.allowedStore(attr, value, PATH)) throw new IOException();
            FileDescriptor fd = openNode(LUN + attr, true);
            try {
                byte[] bytes = (value + "\n").getBytes(StandardCharsets.UTF_8);
                if (Os.write(fd, bytes, 0, bytes.length) != bytes.length) throw new IOException();
            } finally {
                Os.close(fd);
            }
        } catch (ErrnoException e) {
            throw new IOException(e);
        }
    }

    @Override public String config() { return SystemProperties.get("sys.usb.config"); }

    private static String link(String name) throws IOException {
        try {
            return Os.readlink(ROOT + KuuImageProfile.CONFIG + "/" + name);
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ENOENT) return null;
            android.util.Slog.w("KuuImage", "Cannot read " + name + ", errno " + e.errno);
            throw new IOException(e);
        }
    }

    private String lastBlock;

    private boolean blocked(String reason) {
        if (!reason.equals(lastBlock)) {
            android.util.Slog.i("KuuImage", "Waiting for USB: " + reason);
            lastBlock = reason;
        }
        return false;
    }

    @Override public boolean ready(String mode) throws IOException {
        if (!mode.equals(config()) || !mode.equals(SystemProperties.get("sys.usb.state"))) {
            return blocked("configuration transition");
        }
        String udc = read(ROOT + "UDC");
        if (mode.equals("none")) return udc.isEmpty();
        if (!UDC.equals(udc)) {
            // Only accept a quiescent charging transport. Both properties matched
            // above. A live share always needs the actual controller and LUN links.
            if (!"mtp".equals(mode) || !udc.isEmpty()
                    || !KuuImageLinks.idleMtp(mode, udc, usb.chargingOnly(), link("f1"))) {
                return blocked(!udc.isEmpty() ? "unexpected controller"
                        : !"mtp".equals(mode) ? "controller unbound"
                        : !usb.chargingOnly() ? "transfer requested" : "unexpected MTP link");
            }
            for (int i = 2; i <= 9; i++) {
                if (link("f" + i) != null) return blocked("extra function");
            }
            lastBlock = null;
            return true;
        }
        lastBlock = null;
        if (!mode.startsWith("mass_storage")) return true;
        if (mode.endsWith(",adb") && !"1".equals(SystemProperties.get("sys.usb.ffs.ready"))) {
            return false;
        }
        // Qualcomm init allocates slots f1 through f9. Never accept an extra function.
        for (int i = 3; i <= 9; i++) {
            if (link("f" + i) != null) return blocked("extra function");
        }
        if (!KuuImageLinks.matches(mode, link("f1"), link("f2"))) {
            android.util.Slog.w("KuuImage", "Unexpected USB function links for " + mode);
            return false;
        }
        return true;
    }

    @Override public boolean empty() throws IOException { return read(LUN + "file").isEmpty(); }
    @Override public boolean owned() throws IOException { return PATH.equals(read(LUN + "file")); }

    @Override public String attributes() throws IOException {
        for (String name : new String[]{"file", "ro", "removable", "cdrom"}) {
            try {
                // An open without a store never changes the medium.
                Os.close(openNode(LUN + name, true));
            } catch (ErrnoException e) {
                throw new IOException(e);
            }
        }
        return read(LUN + "ro") + read(LUN + "removable") + read(LUN + "cdrom");
    }

    @Override public void attributes(String bits) throws IOException {
        if (!empty() || !bits.matches("[01]{3}")) throw new IOException();
        write("cdrom", bits.substring(2));
        write("removable", bits.substring(1, 2));
        write("ro", bits.substring(0, 1));
    }

    @Override public void mount() throws IOException {
        try {
            StructStat st = Os.lstat(PATH);
            if (!OsConstants.S_ISREG(st.st_mode) || st.st_size != length || st.st_nlink != 1
                    || (st.st_mode & 0777) != 0400 || st.st_uid != android.os.Process.SYSTEM_UID
                    || !KuuImageStore.hasImageLabel(KuuImageStore.IMAGE)
                    || !empty() || !"1".equals(read(LUN + "removable"))
                    || !"1".equals(read(LUN + "ro"))) throw new IOException();
            write("file", PATH);
        } catch (ErrnoException e) {
            throw new IOException(e);
        }
    }

    @Override public void eject() throws IOException {
        if (!owned()) throw new IOException();
        write("file", "");
    }

    @Override public void select(String mode) {
        configured = false;
        usb.select(mode);
    }

    @Override public void save(String config, String attrs) throws IOException {
        FileOutputStream out = journal.startWrite();
        try {
            out.write((config + ":" + attrs).getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
            journal.finishWrite(out);
        } catch (IOException e) {
            journal.failWrite(out);
            throw e;
        }
    }

    boolean interrupted() { return journal.exists(); }

    String[] load() throws IOException {
        String[] fields = new String(journal.readFully(), StandardCharsets.US_ASCII).split(":", -1);
        if (fields.length != 2 || !KuuImageSwitch.normal(fields[0])
                || !fields[1].matches("[01]{3}")) throw new IOException();
        return fields;
    }

    @Override public void finish(String config) throws IOException {
        usb.finished(config);
        journal.delete();
        if (journal.exists()) throw new IOException();
    }
}
