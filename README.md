# Kuu Host Image

Share an image from an Android phone as a **read-only USB disk or CD-ROM**. A connected computer sees standard USB storage. It needs no companion software.

Open Host Image, choose a mode and tap **Choose image**. Selecting a file in **Downloads** or internal storage immediately shares the entire image read-only. Keep the phone unlocked. Eject in Host Image when the computer finishes reading. Android restores the previous USB connection.

| USB disk · Dark | CD-ROM · Light |
| :---: | :---: |
| [![Host Image on Surface Duo in dark mode with USB disk selected](docs/images/duo-usb-disk.png)](docs/images/duo-usb-disk.png) | [![Host Image on Surface Duo in light mode with CD-ROM selected](docs/images/duo-cd-rom.png)](docs/images/duo-cd-rom.png) |

Captured on the original Surface Duo running Kuu 2026123011. Select either screenshot to see it at full size.

## What works

On the original Surface Duo running Kuu 2027010102 and kernel #189, both modes kept Host Image beside the other app during selection and cancellation. A Linux PC verified the full read-only ISO in each mode. Screen timeout ejected the disk.

The current Duo profile requires [per-node ConfigFS labels](docs/KERNEL.md#access-boundaries). Pair it with kernel #189 or equivalent support. Earlier test results below use the previous profile.

On Kuu 2026123104, both modes worked directly from Downloads with **USB debugging off**. A Linux PC read all 17,190,912 bytes in each mode. Both SHA-256 hashes matched the original ISO. Eject returned the app to Ready to share.

On the original Surface Duo running [Kuu](https://github.com/draumaz/kuu) build 2026123011 with kernel #188 and SELinux enforcing, a Linux PC read the same 17,190,912-byte ISO in two consecutive sessions. Both whole-device SHA-256 hashes matched the source. Eject restored normal wired debugging each time, without a restart.

| Mode | What the PC saw | Logical sector | Image limits |
| --- | --- | ---: | --- |
| USB disk | Direct-access disk, read-only | 512 B | 512 B through 8 GiB |
| CD-ROM | Optical drive, read-only | 2,048 B | 614,400 through 2,359,293,952 B |

On Kuu 2026123102 the same image passed both read-only checks. Unplugging the cable ended disk sharing in about seven seconds. Reconnecting left the disk unshared. Turning the screen off ejected the CD-ROM and canceled a pending picker in a separate test.

The file size must be a multiple of the sector size. A USB disk generally needs a disk image or hybrid ISO to boot. **Booting a physical computer from the phone remains unverified.** The [hardware notes](https://github.com/draumaz/kuu/blob/cdce72df8af658771d7710bf1cbf28c0ad0220f8/docs/agent/HOST_IMAGE.md) cover Kuu’s integrated implementation. The standalone port has passed host tests and still needs a full ROM build and device validation.

## For ROM and kernel maintainers

This is experimental Android platform source. Installing the APK alone cannot add USB functions. The reference integration targets Android 17, the legacy property-driven USB device manager and the original Duo. A gadget HAL that owns USB switching needs its own backend.

- [Integrate with an Android ROM](docs/ROM.md) covers the reproducible framework patch, build flags, privileges and rollback.
- [Port a board or kernel](docs/KERNEL.md) covers ConfigFS, USB composition, kernel options and SELinux.
- [Test a port](docs/TESTING.md) covers acceptance checks, recovery, diagnostics and the optional shell interface.

The app runs under its own UID. Android checks the preinstalled caller and device policy, and requires separate on-device confirmation for requests from a computer. A private copy in credential-encrypted storage backs the USB device. Allow space for that copy plus 1 GiB. **Any computer connected during sharing can read the entire image**, including unused sectors. Start with a disposable image and a trusted PC. Do not expose a live filesystem or personal backup.

## Credits and license

Developed for [Kuu](https://github.com/draumaz/kuu), built on the work of [duo-de](https://github.com/Archfx/duo-de), AOSP and Linux USB gadget maintainers. The launcher and picker grew out of the original HostImage prototype.

The project is distributed under [GNU GPL version 3 only](LICENSE). Existing Apache-2.0 components and the OFL font retain their licenses. See [NOTICE](NOTICE) for the file-level breakdown.
