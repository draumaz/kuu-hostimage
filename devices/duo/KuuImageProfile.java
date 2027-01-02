// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

/** Original Surface Duo. Keep paths compile-time constants, never caller inputs. */
final class KuuImageProfile {
    static final String DEVICE = "duo";
    static final String VENDOR_DEVICE = "duo";
    static final String HARDWARE = "surfaceduo";
    static final String ROOT = "/config/usb_gadget/g1/";
    static final String CONFIG = "configs/b.1";
    static final String STORAGE = "functions/mass_storage.0";
    static final String ADB = "functions/ffs.adb";
    static final String LUN = STORAGE + "/lun.0/";
    static final String UDC = "a600000.dwc3";
    static final String UDC_LABEL = "u:object_r:kuu_image_udc:s0";
    static final String LUN_LABEL = "u:object_r:kuu_image_lun:s0";
    static final boolean ADB_FIRST = true;

    private KuuImageProfile() {}
}
