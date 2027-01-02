# Testing and recovery

## Policy checks

Run `SEPOLICY_ANALYZE=/path/to/sepolicy-analyze bash tools/check-policy.sh /path/to/merged-policy` against the compiled platform and vendor policy for the Duo. The checks verify expected grants and twelve forbidden access patterns. Retain the full platform policy tests as well. Adjust the expected labels when porting.

## Host checks

Run `tools/test.sh` from the project root with Python 3, a JDK and Kotlin/JVM on PATH. From a matching AOSP checkout the bundled tools can be selected as follows.

```sh
export JAVA_HOME="$PWD/prebuilts/jdk/jdk25/linux-x86"
export PATH="$JAVA_HOME/bin:$PWD/external/kotlinc/bin:$PATH"
vendor/kuu/hostimage/tools/test.sh
```

The checks cover the reference profile, picker exposure, framework guards, copy validation, link order, connection indicator, consecutive ejects, timeouts and recovery using a fake USB backend. They cannot validate Android message scheduling, the board’s actual labels or PC enumeration.

## Lock and disconnect checks

Use disposable media and unmount it on the host before interrupting a session.

- Turn off the screen with the picker open. Verify IDLE and a rejected request while the keyguard is showing, including with swipe-only unlock.
- Turn off the screen during an active share. Confirm the device disappears on the PC and stays gone even if USB reconfiguration wakes the phone.
- Unplug during sharing for 15 seconds with the screen awake. Verify IDLE before reconnecting and check that the disk stays gone afterward. A brief bus reset should leave the share intact.

## Test a device

1. Start with a small disposable hybrid ISO with an optical boot catalog. Record its byte count and SHA-256. Copy it to Downloads. Use a trusted PC and a known data cable. Keep the owner unlocked and any other USB hosts disconnected.
2. Check the device identity, enforcing mode, package, opt-in property and idle response. Replace SERIAL with the test device serial.

```sh
adb -s SERIAL shell getenforce
adb -s SERIAL shell pm path dev.kuu.hostimage
adb -s SERIAL shell getprop ro.system.kuu.usb_image
adb -s SERIAL shell cmd usb kuu-image status
```

3. Open Host Image → USB disk → Choose image. Open Downloads directly and select the test file. Repeat from internal storage to cover both providers. Check that selecting the file starts sharing without another prompt. Wired and wireless ADB may both disappear as the device changes functions.
4. On a Linux PC use `lsusb -t` and `lsblk -b -o NAME,TYPE,TRAN,SIZE,LOG-SEC,RO,MOUNTPOINTS`. Match the physical USB port and expected size. Look for USB class 08, direct-access type 0, 512-byte sectors and RO=1. Confirm the phone reports Connected. If writable, stop immediately without writing anything.
5. Compare the **whole** device with the original. For example, after identifying an unmounted read-only test device and setting TEST_NODE to its exact path, run `sha256sum "$TEST_NODE"`. Never guess a node, format a disk or test protection by writing. Release any host mounts and readers. Tap Eject in Host Image. Check that the drive disappears, regular USB returns, and status reports IDLE, zero bytes and no error.
6. Without restarting, repeat in CD-ROM mode. Expect optical type 5, 2048-byte sectors, RO=1, the same byte count and the same hash. Verify eject again. A short USB disconnect during setup is expected. A stuck transition or a session that remains active after eject fails the test.
7. Start in split screen. Try both modes with another app alongside, cancel with Back, rotate and repeat. The picker should stay in the requesting task and return to the same screen. In a separate shell test, select a file and cancel at confirmation. Expect IDLE, zero bytes and no USB storage device.
8. Test with debugging disabled and enabled. Check notification eject, picker cancellation, an already occupied LUN, policy denial, screen lock, physical unplug, suspend, USB bus reset and recovery after process restart and reboot. Verify no sharing resumes at boot, private files are removed after safe restoration and no unauthorized data mode is enabled. Confirm ordinary charging, MTP and host accessories still work.
8. Treat firmware boot as a separate experiment on a spare machine. Use a known benign image, stop at the boot menu and never run an installer. Do not infer bootability from a matching hash.

## Shell interface

Only an authorized shell with MANAGE_USB may use these operations. The UI works independently of the shell. A request opens the on-device picker and requires owner confirmation. No path or URI argument is accepted.

```text
cmd usb kuu-image status
cmd usb kuu-image request disk
cmd usb kuu-image request cdrom
cmd usb kuu-image stop
```

Validate JSON and api=1. A successful status command can report an unavailable device or a previous error. Check available, state, modes, mode, bytes, readOnly, enumerated and error. A request starts in PICKING, then proceeds through STAGING and SWITCHING. ACTIVE means the gadget is armed. The enumerated flag records the current configured state. Neither guarantees that the PC read the data.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| UNAVAILABLE or unknown command | Framework patch, device guards, package, legacy backend and product flag |
| POLICY_BLOCKED | Owner unlock, USB data policy, role and accessory state |
| CONTROLLER_ACCESS | UDC owner, label, read permission and exact controller name |
| LUN_ACCESS or NO_LUN | Mass-storage function, fixed attributes, labels, permissions and flag values |
| USB_ERROR or USB_TIMEOUT | Vendor link order, directory traversal, FunctionFS readiness, controller binding and state events |
| RESTORE_FAILED | Release host locks, then retry restore from the phone |

Use targeted Android logs for KuuImage and relevant SELinux denials. Avoid distributing personal logs. If a transition stalls, use the phone’s notification to stop sharing. Never manually delete the backing file while it is bound. If recovery is necessary, disconnect the host and use an attended restart with the known-good recovery image available. After unlock verify IDLE and normal USB before retrying. INTERRUPTED can record a recovered prior session.
