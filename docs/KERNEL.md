# Board and kernel porting

The phone is the USB **peripheral**. A PC provides the host port. Support for flash drives connected to a phone exercises the opposite direction and does not establish gadget support.

## Kernel prerequisites

The reference Duo runs [Kuu kernel #189](https://github.com/draumaz/kuu/blob/dev-17/prebuilts/boot/5.4/README.md) with the mass-storage function already available. The project ships no kernel binary or loadable driver. Check the final kernel configuration after resolving dependencies, including the SoC-specific device controller and peripheral or dual-role support.

| Configuration | Purpose |
| --- | --- |
| CONFIG_USB_GADGET | USB peripheral framework |
| CONFIG_CONFIGFS_FS | ConfigFS mount used by Android init |
| CONFIG_USB_CONFIGFS | Composite gadget configuration, selects USB_LIBCOMPOSITE on the reference tree |
| CONFIG_BLOCK | Required by the mass-storage function on this kernel |
| CONFIG_USB_CONFIGFS_MASS_STORAGE | Exposes the ConfigFS function and selects USB_F_MASS_STORAGE |
| CONFIG_USB_CONFIGFS_F_FS | FunctionFS on targets using ffs.adb |

Check your tree’s drivers/usb/gadget/Kconfig and drivers/usb/gadget/function/{f_mass_storage,storage_common}.c. Keep the existing Android USB state event support. Built-in functions simplify early init. If modular, load the correct signed modules and dependencies before vendor init creates the gadget. Build, sign and test the kernel and matching vendor modules through the device’s normal process. Preserve a working boot image and a recovery path.

## Establish who owns the gadget

Inspect the actual device init rules and USB HAL. The reference device uses Android’s legacy USB handler and vendor init to apply sys.usb.config. A USB port HAL handling cable roles can coexist with this. A USB **gadget** HAL that independently binds the same controller cannot. Never run two owners. A new gadget HAL backend must serialize requests with that HAL, acknowledge completion and verify teardown before removing media.

On the Duo, vendor init creates /config/usb_gadget/g1, a configuration at configs/b.1 and functions/mass_storage.0/lun.0. The controller is a600000.dwc3. [The trial init file](../devices/duo/kuu-usb.rc) adjusts permissions after boot. It does not create missing functions or implement the vendor transitions.

| Requested composition | f1 | f2 | Additional requirement |
| --- | --- | --- | --- |
| none | removed | removed | UDC reads empty, state confirms none |
| mass_storage | mass_storage.0 | absent | Read-only LUN already staged |
| mass_storage,adb | ffs.adb | mass_storage.0 | sys.usb.ffs.ready equals 1 before binding |

Vendor rules must unbind before changing links or LUN flags, remove stale functions, set the board’s assigned USB identifiers and descriptors, and bind only after the requested functions are ready. Set sys.usb.state after completing the change. Restore the platform’s normal charging, debugging and transfer modes. Use your own board’s USB identifiers. Preserve ADB authorization and never force debugging on.

## Create a profile

1. Copy devices/duo to a new directory under devices. Rename all board paths in its makefiles. Update the hardware trigger in kuu-usb.rc and review every owner, mode and node against your board.
2. Set the build device, vendor device, hardware, root, configuration, controller, function paths, UDC and LUN labels, and link order in [KuuImageProfile.java](../devices/duo/KuuImageProfile.java). Keep ROOT slash-terminated and use relative paths for CONFIG, STORAGE, ADB and LUN. ADB_FIRST controls the composite order. The standalone function must occupy f1. If your device has different slot names, change KuuImageGadget and the tests as well.
3. Verify that the LUN exposes file, ro, removable and cdrom, initially with an empty file. The controller must support reading the selected file path back. Disk mode requests ro=1, removable=1, cdrom=0. Optical mode requests all three flags set. Never substitute a writable live block device. Keep the controller and fixed attributes root-owned. Test readback of all flags after each switch.
4. Update the policy for the observed labels. Compile both platform and vendor policy, run the tree’s neverallow and compatibility tests, and boot enforcing. Run the framework tool with your new directory name as --profile. Select the matching product and policy includes. Update the profile-specific host tests to assert your actual link layout.
5. Test restoration starting from every normal mode your product supports. The supplied implementation handles none, adb, mtp, ptp and midi, including their supported ADB combinations. Changing accepted compositions requires corresponding restore logic.

## Access boundaries

The Duo profile needs SELinux path lookup for ConfigFS files **and symlinks**. The original #188 kernel assigns one generic label to all of them. Review the [#189 kernel change](https://github.com/draumaz/kuu/blob/dev-17/prebuilts/boot/5.4/0189-configfs.patch) against your kernel before porting. It enables genfs lookup for ConfigFS and includes its symlinks in that lookup. Check the effects on other USB functions and ConfigFS users on your board.

Install [genfs_contexts](../devices/duo/policy/genfs_contexts) with the [policy](../devices/duo/policy/kuu_image.te). Keep the generic mount label. Verify the UDC file resolves to `kuu_image_udc`, the four storage attributes to `kuu_image_lun`, and the f1 and f2 symlinks to `kuu_image_link` during a share. Check the links themselves before following their targets. The service checks the label on each open file descriptor and rejects missing, generic or swapped labels. A board that lacks this support should leave Host Image disabled. Keep the previous system and kernel together for recovery.

The Duo uses root:system 0710 for both g1 and configs/b.1 so the service can traverse it without listing or modifying links. The reference guard checks root ownership, system group, mode 0640 for UDC and 0660 for the four LUN attributes on each opened descriptor. Review KuuImageGuard alongside the board profile and init rules.

On the Duo, charging alone can leave the MTP transport unbound. The exception requires matching USB properties, no file transfer requested, debugging disabled and no other functions. Review the allowed MTP link names and the nine vendor function slots when porting. An active share always needs a bound controller and the expected storage links.

The credential-encrypted copy lives under /data/system_ce/0/kuu_usb with the kuu_image_data label. Verify type transitions and file contexts, private ownership, the kernel reader’s access and clean removal after eject. Keep the journal available before unlock for recovery. Leave shell and app UIDs out of ConfigFS. Do not disable SELinux, bypass user confirmation or loosen permissions to make an unsupported board pass.
