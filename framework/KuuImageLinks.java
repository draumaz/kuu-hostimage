// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

import java.nio.file.Path;
import java.nio.file.Paths;

/** Match the original Duo vendor init.qcom.usb.rc without following either link. */
final class KuuImageLinks {
    private static final Path ROOT = Paths.get(KuuImageProfile.ROOT);
    private static final Path CONFIG = ROOT.resolve(KuuImageProfile.CONFIG);
    private static final Path STORAGE = ROOT.resolve(KuuImageProfile.STORAGE);
    private static final Path ADB = ROOT.resolve(KuuImageProfile.ADB);

    private KuuImageLinks() {}

    private static boolean pointsTo(String target, Path expected) {
        // ConfigFS builds relative targets via the root of the mount.
        return target != null && CONFIG.resolve(target).normalize().equals(expected);
    }

    // An idle charging gadget can have an MTP transport without a file-transfer
    // session. No second function, debugging endpoint or alternate controller.
    static boolean idleMtp(String mode, String controller, boolean chargingOnly, String first) {
        return chargingOnly && "mtp".equals(mode) && "".equals(controller)
                && (first == null || pointsTo(first, ROOT.resolve("functions/ffs.mtp"))
                        || pointsTo(first, ROOT.resolve("functions/mtp.gs0")));
    }

    static boolean matches(String mode, String first, String second) {
        if ("mass_storage,adb".equals(mode)) {
            return KuuImageProfile.ADB_FIRST
                    ? pointsTo(first, ADB) && pointsTo(second, STORAGE)
                    : pointsTo(first, STORAGE) && pointsTo(second, ADB);
        }
        return "mass_storage".equals(mode) && pointsTo(first, STORAGE) && second == null;
    }
}
