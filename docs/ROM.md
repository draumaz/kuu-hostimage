# Android 17 integration

Work on a development branch with an available recovery image and a known way back to normal USB. Review [the board requirements](KERNEL.md) first. Keep wired recovery available independent of Android USB. Switching functions can also restart the wireless debugging daemon.

## 1. Add the source

From the Android tree root, use a separate checkout at the path below or pin the same project in your ROM manifest.

```sh
git clone https://github.com/draumaz/kuu-hostimage.git vendor/kuu/hostimage
hi=vendor/kuu/hostimage
python3 "$hi/tools/framework.py" check --base frameworks/base
```

Use one copy of Host Image. If your tree already carries Kuu’s patches, remove the duplicate implementation before adding this one. The tool targets the AOSP [android-17.0.0_r2 USB tree](https://android.googlesource.com/platform/frameworks/base/+/android-17.0.0_r2/services/usb/). A conflict calls for a manual review of your USB device manager.

## 2. Integrate the framework

For the original Duo, run the following from the same shell.

```sh
python3 "$hi/tools/framework.py" apply --base frameworks/base --profile duo
git -C frameworks/base status --short -- services/usb
```

The tool checks the complete diff before writing. It changes UsbDeviceManager and UsbService and adds the six Kuu service classes and the selected KuuImageProfile. The Android 17 USB module includes Java sources under its existing glob. Review and commit the new files alongside both hook changes in your own framework branch. The tool leaves the Git index alone. To generate a patch for a manifest-driven build instead, use the following.

```sh
python3 "$hi/tools/framework.py" diff --profile duo > /tmp/host-image.patch
```

Use the debounced USB data connection (`mConnected` on Android 17) for cable presence. The Duo can enumerate while both `mSinkPower` and `mUsbCharging` are false. A bus reset may clear configuration while the cable stays connected. Once a connection has been observed, the switch allows 2.5 seconds after Android reports a disconnect before restoring normal USB.

Keep the service’s own Handler on the USB looper. Android removes pending USB state messages with code zero during disconnect. Sharing that Handler would also cancel posted copy completions and state polls.

## 3. Select the product

In the **specific device product** makefile, include the product fragment.

```make
$(call inherit-product, vendor/kuu/hostimage/devices/duo/product.mk)
```

In that device’s BoardConfig.mk, include the private policy fragment exactly once.

```make
include vendor/kuu/hostimage/devices/duo/BoardConfig.mk
```

The product installs KuuHostImage in system_ext, the init file in system/etc/init and the property ro.system.kuu.usb_image=true. The board fragment supplies system_ext private policy. If you rename the checkout, update both makefile paths. For another device, follow [the porting guide](KERNEL.md) and select its matching profile everywhere.

The default profile requires Build.DEVICE and ro.product.vendor.device to be duo and Build.HARDWARE to be surfaceduo. It also checks normal boot and enforcing SELinux. Keep all guards. The legacy backend must own gadget switching. On HAL-based targets, implement switching, completion, policy and restore through the owning HAL before enabling this product.

## 4. Build and verify

Use the ROM’s usual environment and lunch target. Android 17 Soong must provide the AndroidX Compose, Material 3 Expressive, Activity and icon modules listed in [Android.bp](../app/Android.bp). The app uses the public SDK with minimum API 35. The framework integration targets Android 17.

```sh
m KuuHostImage services.usb
```

Then run the ROM’s full build, policy tests, signing and image verification. Deploy matching framework, app, policy and init artifacts together. System extensions may be a separate partition on your product. Check the packaged property, app and policy before testing. Do not add the app to a privileged permission allowlist or put it on a shared UID. Retain normal product signing and protect the app signing key.

Ship the app, service and matching kernel support together. The system checks the sender UID before returning a one-use callback in the ordered broadcast result. A focused Host Image activity starts its private picker in the same task. Selecting a valid file starts sharing once focus returns. Keep the warning next to **Choose image**. Shell requests open a separate picker and require an explicit confirmation on the device.

The non-exported picker explicitly launches com.android.documentsui. It accepts local regular files from the built-in external storage and Downloads document providers. Keep document IDs opaque. The app opens only the granted content URI and checks the resulting descriptor. If your ROM replaces DocumentsUI or either provider, review the package, authority and manifest queries together before porting. A one-use callback passes the validated size and opens a pipe. The service rejects wrong owners, restricted or locked sessions, untrusted clients, unrecognized compositions, a busy LUN and malformed sizes. The shell interface cannot select a file. Review [testing and recovery](TESTING.md) before distribution.

## Rollback

Eject first and verify IDLE, zero shared bytes and normal USB. Keep the previous image and matching kernel available. Remove the two makefile includes. To undo an uncommitted integration using the same project revision and profile, run the following.

```sh
python3 vendor/kuu/hostimage/tools/framework.py revert --base frameworks/base --profile duo
```

Revert checks the inverse patch and refuses to delete modified service files. For committed changes use your ROM’s normal Git revert process. Rebuild and verify the original USB configuration. Never remove the staging directory while a LUN might still reference it.
