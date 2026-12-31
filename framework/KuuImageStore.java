// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.system.StructStat;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.FileOutputStream;
import java.io.InterruptedIOException;

final class KuuImageStore extends KuuImageCopy {
    private static final File DIR = new File(Environment.getDataSystemCeDirectory(0), "kuu_usb");
    static final File IMAGE = new File(DIR, "image");
    private static final File PART = new File(DIR, "partial");
    private long expires;

    static void clean() throws IOException {
        if (!DIR.exists()) return;
        try {
            directory();
            for (File f : new File[] {PART, IMAGE}) {
                try {
                    Os.unlink(f.getPath());
                } catch (ErrnoException e) {
                    if (e.errno != OsConstants.ENOENT) throw e;
                }
            }
        } catch (ErrnoException e) {
            throw new IOException(e);
        }
    }

    private static void directory() throws ErrnoException, IOException {
        StructStat st = Os.lstat(DIR.getPath());
        if (!OsConstants.S_ISDIR(st.st_mode) || st.st_uid != Process.SYSTEM_UID
                || (st.st_mode & 0077) != 0 || !hasImageLabel(DIR)) throw new IOException();
    }

    static boolean hasImageLabel(File file) {
        return "u:object_r:kuu_image_data:s0".equals(
                android.os.SELinux.getFileContext(file.getPath()));
    }

    String stage(ParcelFileDescriptor source) {
        expires = SystemClock.elapsedRealtime() + 600_000;
        try (ParcelFileDescriptor.AutoCloseInputStream in =
                new ParcelFileDescriptor.AutoCloseInputStream(source) {
                    private void waitForData() throws IOException {
                        StructPollfd fd = new StructPollfd();
                        fd.fd = getFD();
                        fd.events = (short) OsConstants.POLLIN;
                        try {
                            while (!cancelled && SystemClock.elapsedRealtime() < expires) {
                                if (Os.poll(new StructPollfd[]{fd}, 500) > 0) return;
                            }
                            throw new InterruptedIOException();
                        } catch (ErrnoException e) {
                            throw new IOException(e);
                        }
                    }
                    @Override public int read(byte[] b, int off, int len) throws IOException {
                        waitForData();
                        return super.read(b, off, len);
                    }
                    @Override public int read() throws IOException {
                        waitForData();
                        return super.read();
                    }
                }) {
            try {
                Os.mkdir(DIR.getPath(), 0700);
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.EEXIST) throw e;
            }
            directory();
            if (!space(DIR.getUsableSpace(), size)) return "NO_SPACE";
            if (IMAGE.exists()) return "BUSY";
            FileDescriptor fd = Os.open(PART.getPath(), OsConstants.O_CREAT | OsConstants.O_EXCL
                    | OsConstants.O_NOFOLLOW | OsConstants.O_WRONLY | OsConstants.O_CLOEXEC, 0600);
            try (ParcelFileDescriptor owned = ParcelFileDescriptor.dup(fd)) {
                Os.close(fd);
                fd = null;
                try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(owned)) {
                    Os.posix_fallocate(out.getFD(), 0, size);
                    copy(in, out);
                    source.checkError();
                    Os.fchmod(out.getFD(), 0400);
                    out.getFD().sync();
                }
            } finally {
                if (fd != null) Os.close(fd);
            }
            if (cancelled) return "CANCELLED";
            if (!hasImageLabel(PART)) return "STAGE_FAILED";
            Os.rename(PART.getPath(), IMAGE.getPath());
            return null;
        } catch (ErrnoException e) {
            return e.errno == OsConstants.ENOSPC ? "NO_SPACE" : "STAGE_FAILED";
        } catch (InterruptedIOException e) {
            return cancelled ? "CANCELLED" : "COPY_TIMEOUT";
        } catch (IOException | RuntimeException e) {
            return "INVALID_IMAGE";
        }
    }
}
