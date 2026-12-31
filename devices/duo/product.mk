# SPDX-License-Identifier: GPL-3.0-only
# Inherit only from the intended product. Board policy is included separately.
PRODUCT_PACKAGES += KuuHostImage
PRODUCT_SYSTEM_DEFAULT_PROPERTIES += ro.system.kuu.usb_image=true
PRODUCT_COPY_FILES += vendor/kuu/hostimage/devices/duo/kuu-usb.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/kuu-usb.rc
