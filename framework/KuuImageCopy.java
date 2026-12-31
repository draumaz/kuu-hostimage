// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.InterruptedIOException;

/** One session, one writer. A complete copy must also reach clean EOF. */
class KuuImageCopy {
    private static final long RESERVE = 1L << 30;
    volatile long bytes;
    volatile boolean cancelled;
    long size;

    static boolean space(long available, long length) {
        return length > 0 && length <= KuuImageSwitch.LIMIT && available >= length + RESERVE;
    }

    void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[128 * 1024];
        while (bytes < size) {
            if (cancelled) throw new InterruptedIOException();
            int n = in.read(buf, 0, (int) Math.min(buf.length, size - bytes));
            if (n <= 0) throw new IOException();
            out.write(buf, 0, n);
            bytes += n;
        }
        if (in.read() != -1) throw new IOException();
    }
}
