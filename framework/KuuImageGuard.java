// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

/** The only writable fields on the original Duo. Never accept a path from a client. */
final class KuuImageGuard {
    static final String ROOT = KuuImageProfile.ROOT;
    static final String LUN = ROOT + KuuImageProfile.LUN;
    static final String CONTROLLER = ROOT + "UDC";

    static boolean allowedNode(String path, boolean write) {
        return (!write && CONTROLLER.equals(path)) || (LUN + "file").equals(path)
                || (LUN + "ro").equals(path) || (LUN + "removable").equals(path)
                || (LUN + "cdrom").equals(path);
    }

    static boolean expectedLabel(String path, String label) {
        if (!allowedNode(path, false)) return false;
        return CONTROLLER.equals(path) ? KuuImageProfile.UDC_LABEL.equals(label)
                : KuuImageProfile.LUN_LABEL.equals(label);
    }

    static boolean allowedStore(String attr, String value, String image) {
        if ("file".equals(attr)) return "".equals(value) || image.equals(value);
        return ("ro".equals(attr) || "cdrom".equals(attr) || "removable".equals(attr))
                && ("0".equals(value) || "1".equals(value));
    }

    static boolean safeNode(String path, int owner, int group, int mode) {
        int expected = CONTROLLER.equals(path) ? 0640 : 0660;
        return allowedNode(path, false) && owner == 0 && group == 1000 && (mode & 07777) == expected;
    }

    private KuuImageGuard() {}
}
