// SPDX-License-Identifier: Apache-2.0
package com.android.server.usb;

import static com.android.server.usb.KuuImageSwitch.Phase.*;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;

import com.android.internal.notification.SystemNotificationChannels;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Experimental control plane. All state, including callback consumption,
 * belongs to the existing USB handler. A worker receives bytes only, never a URI or path. */
final class KuuUsbImage {
    static final String APP = "dev.kuu.hostimage";
    private static final String ACTION = APP + ".CONTROL";
    private static final String STOP = APP + ".EJECT";
    private static final int ID = 0x4b5555;
    interface Legacy {
        boolean allowed();
        boolean adb();
        boolean chargingOnly();
        boolean cable();
        void select(String config);
        void finished(String config);
    }
    private final Handler handler;
    private final Context context;
    private final Legacy usb;
    private final KuuImageGadget gadget;
    private final KuuImageSwitch tx;
    private KuuImageStore store;
    private boolean wired, copying, initialized, cleanupPending = true;
    private String initialConfig;
    private long deadline;
    private int generation;
    private String mode;
    private long lastNotification;
    private String lastText;
    private final Runnable poll = this::tick;

    KuuUsbImage(Handler h, Context c, Legacy backend) {
        // Keep USB operations serialized on the same looper, with a separate
        // message target. UsbHandler removes MSG_UPDATE_STATE (0) on disconnect,
        // which would also drop posted polls, copy completions and Binder jobs.
        handler = new Handler(h.getLooper());
        context = c;
        usb = backend;
        gadget = new KuuImageGadget(usb);
        tx = new KuuImageSwitch(gadget);
        // A system_server restart can leave the controller bound. Shut down a
        // journaled composition immediately, before waiting for Android boot.
        if (gadget.interrupted() && gadget.config().startsWith("mass_storage")) {
            gadget.select("none");
        }
    }

    boolean ownsUsb() {
        return tx.ownsUsb() || ((!initialized || tx.phase == ERROR) && gadget.interrupted());
    }
    boolean recovering() { return tx.phase == RESTORING && store == null; }
    void interrupt() { stop("USB_CHANGED"); }
    void configured(boolean value) { gadget.configured = value; }

    void boot() {
        if (initialized) return;
        initialized = true;
        context.registerReceiverAsUser(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (!isOrderedBroadcast() || getSentFromUid() < 0 || getSentFromUid() != appUid()) {
                    return;
                }
                String op = i.getStringExtra("command");
                if (op == null || op.length() > 32) return;
                Bundle picker = new Bundle();
                Result result = execute(op.split(" ", -1), picker);
                if (picker.containsKey("callback")) setResultExtras(picker);
                setResultData(result.json);
            }
        }, UserHandle.SYSTEM, new IntentFilter(ACTION), null, handler, Context.RECEIVER_EXPORTED);
        context.registerReceiverAsUser(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (i.getIntExtra("generation", -1) == generation) stop(null);
            }
        }, UserHandle.SYSTEM, new IntentFilter(STOP), null, handler, Context.RECEIVER_NOT_EXPORTED);
        context.registerReceiverAsUser(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { tick(); }
        }, UserHandle.SYSTEM, new IntentFilter(Intent.ACTION_USER_UNLOCKED), null, handler);
        // A quick sleep/wake can occur entirely between polls. Stop even
        // if the display is already interactive again when this is delivered.
        context.registerReceiverAsUser(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (tx.phase != ERROR) stop("POLICY_BLOCKED");
            }
        }, UserHandle.SYSTEM, new IntentFilter(Intent.ACTION_SCREEN_OFF), null, handler,
                Context.RECEIVER_NOT_EXPORTED);
        if (gadget.interrupted()) recover();
        tick();
    }

    private void recover() {
        try {
            String[] saved = gadget.load();
            tx.recover(now(), saved[0], saved[1]);
        } catch (IOException | RuntimeException e) {
            tx.phase = ERROR;
            tx.error = "RESTORE_FAILED";
        }
    }

    private int appUid() {
        try {
            ApplicationInfo app = context.getPackageManager().getApplicationInfoAsUser(APP, 0, 0);
            if (app.isSystemApp() && !app.isUpdatedSystemApp() && app.enabled) return app.uid;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        return -1;
    }

    private static long now() { return SystemClock.elapsedRealtime(); }
    private boolean unlocked() {
        return context.getSystemService(UserManager.class).isUserUnlocked(UserHandle.SYSTEM);
    }
    private boolean allowed() {
        // UsbDeviceManager treats a non-secure keyguard as unlocked. Image
        // sharing requires a visible owner session even without a PIN.
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return initialized && android.os.SELinux.isSELinuxEnforced() && usb.allowed()
                && appUid() >= 0
                && ActivityManager.getCurrentUser() == 0 && unlocked()
                && context.getSystemService(PowerManager.class).isInteractive()
                && !keyguard.isKeyguardLocked() && !keyguard.isDeviceLocked()
                && (!usb.adb() || !context.getSystemService(UserManager.class)
                    .hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES, UserHandle.SYSTEM));
    }

    static final class Result {
        final String json;
        final int code;
        Result(JSONObject object, int status) { json = object.toString(); code = status; }
    }

    static Result denied(String error) {
        return report(false, "IDLE", null, 0, false, error, 1);
    }

    private static Result report(boolean available, String state, String mode, long bytes,
            boolean enumerated, String error, int code) {
        try {
            JSONArray modes = new JSONArray();
            if (available) modes.put("disk").put("cdrom");
            return new Result(new JSONObject().put("api", 1).put("available", available)
                    .put("state", state).put("modes", modes)
                    .put("mode", mode == null ? JSONObject.NULL : mode)
                    .put("bytes", bytes).put("readOnly", true).put("enumerated", enumerated)
                    .put("error", error == null ? JSONObject.NULL : error), code);
        } catch (JSONException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private <T> T serialized(Callable<T> task) {
        FutureTask<T> job = new FutureTask<>(task);
        handler.post(job);
        try {
            return job.get(4, TimeUnit.SECONDS);
        } catch (Exception e) {
            job.cancel(false);
            return null;
        }
    }

    Result command(String[] args) {
        Result answer = serialized(() -> execute(args, null));
        return answer == null ? denied("USB_TIMEOUT") : answer;
    }

    private Result execute(String[] args, Bundle appPicker) {
        if (!KuuImageSwitch.validCommand(args)) return denied("BAD_ARGUMENT");
        boolean status = "status".equals(args[0]);
        boolean request = "request".equals(args[0]);
        String failure = null;
        try {
            if (!status && !request) stop(null);
            if (request && tx.phase != IDLE) failure = "BUSY";
            else if (tx.phase == IDLE) {
                failure = tx.probe(allowed() && !cleanupPending);
                if (request && failure == null) {
                    wired = usb.adb();
                    initialConfig = gadget.config();
                    if (wired != initialConfig.endsWith("adb")) return denied("USB_NOT_READY");
                    mode = args[1];
                    store = new KuuImageStore();
                    tx.phase = PICKING;
                    tx.error = null;
                    deadline = now() + 120_000;
                    // Return the one-use callback to the requesting activity so it
                    // can keep DocumentsUI in its existing split-screen task.
                    Bundle extras = appPicker != null ? appPicker : new Bundle();
                    extras.putBinder("callback", new Selection(++generation, appUid()));
                    extras.putString("mode", mode);
                    if (appPicker == null) {
                        // Shell has no calling activity and always needs confirmation.
                        context.startActivityAsUser(new Intent().setClassName(APP, APP + ".PickActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                                .putExtras(extras), UserHandle.SYSTEM);
                    }
                    schedule();
                }
            }
            boolean ready = failure == null && tx.phase != ERROR && allowed();
            if (tx.phase == IDLE && ready && usb.adb() != gadget.config().endsWith("adb")) {
                ready = false;
                failure = "USB_NOT_READY";
            }
            if (tx.phase == ACTIVE) ready &= gadget.ready(tx.target) && gadget.owned()
                    && gadget.attributes().equals("cdrom".equals(mode) ? "111" : "110");
            return report(ready, tx.phase.name(), mode, store == null ? 0 : store.bytes,
                    tx.enumerated, failure == null ? tx.error : failure,
                    failure != null && request ? 1 : 0);
        } catch (IOException | RuntimeException e) {
            if (request && tx.phase == PICKING) stop("PICKER_FAILED");
            return denied("UNAVAILABLE");
        }
    }

    private final class Selection extends Binder {
        private final int id, uid;
        Selection(int token, int expected) { id = token; uid = expected; }
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code != FIRST_CALL_TRANSACTION || uid < 0 || getCallingUid() != uid
                    || reply == null) return false;
            data.enforceInterface(APP);
            long size = data.readLong();
            data.enforceNoDataAvail();
            ParcelFileDescriptor writer = serialized(() -> accept(id, uid, size));
            reply.writeNoException();
            reply.writeTypedObject(writer, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
            return true;
        }
    }

    private ParcelFileDescriptor accept(int id, int uid, long length) {
        if (!tx.accepts(generation, id) || uid != appUid()) return null;
        if (length == -1) { stop("CANCELLED"); return null; }
        if (!allowed() || now() >= deadline || wired != usb.adb()
                || !initialConfig.equals(gadget.config())) {
            stop("POLICY_BLOCKED"); return null;
        }
        if (!KuuImageSwitch.valid(length, "cdrom".equals(mode))) {
            stop("INVALID_IMAGE"); return null;
        }
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
            KuuImageStore job = store;
            job.size = length;
            tx.phase = STAGING;
            copying = true;
            deadline = now() + 600_000;
            new Thread(() -> {
                String result = job.stage(pipe[0]);
                handler.post(() -> staged(job, result));
            }, "KuuImageCopy").start();
            return pipe[1];
        } catch (IOException e) {
            stop("STAGE_FAILED"); return null;
        }
    }

    private void staged(KuuImageStore job, String result) {
        if (job != store) return;
        copying = false;
        if (job.cancelled || result != null) {
            cleanup(job.cancelled ? tx.error : result);
            return;
        }
        try {
            String failure = tx.probe(allowed() && wired == usb.adb());
            if (failure != null || now() >= deadline || !initialConfig.equals(gadget.config())) {
                cleanup(failure != null ? failure : "USB_CHANGED");
                return;
            }
            gadget.length = job.size;
            tx.start(now(), "cdrom".equals(mode), wired);
        } catch (IOException | RuntimeException e) {
            stop("USB_ERROR");
        }
        schedule();
    }

    private void cleanup(String reason) {
        try {
            if (unlocked()) {
                if (KuuImageStore.IMAGE.exists() && !gadget.empty()) throw new IOException();
                KuuImageStore.clean();
                cleanupPending = false;
            } else cleanupPending = true;
            tx.phase = IDLE;
            tx.error = reason;
            store = null;
            mode = null;
        } catch (IOException | RuntimeException e) {
            tx.phase = ERROR;
            tx.error = "RESTORE_FAILED";
        }
        notifyState();
    }

    private void stop(String reason) {
        if (tx.phase == IDLE || tx.phase == RESTORING) return;
        if (tx.ownsUsb()) tx.restore(now(), reason);
        else if (gadget.interrupted()) recover();
        else if (copying) {
            store.cancelled = true;
            tx.error = reason;
            tx.phase = RESTORING;
        } else cleanup(reason);
        schedule();
    }

    private void schedule() {
        handler.removeCallbacks(poll);
        if (tx.phase != IDLE && tx.phase != ERROR) handler.postDelayed(poll, 400);
    }

    private void tick() {
        try {
            if (tx.ownsUsb() && tx.phase != ERROR) {
                boolean policy = allowed();
                String resume = policy ? tx.prior.replace(",adb", "") : "none";
                if (resume.equals("adb")) resume = "none";
                if (usb.adb() && !context.getSystemService(UserManager.class)
                        .hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES, UserHandle.SYSTEM)) {
                    resume = "none".equals(resume) ? "adb" : resume + ",adb";
                }
                tx.tick(now(), policy && wired == usb.adb(), usb.cable(), gadget.configured, resume);
                if (tx.phase == IDLE) cleanup(tx.error);
            } else if (tx.phase == PICKING || tx.phase == STAGING) {
                if (!allowed() || wired != usb.adb()) stop("POLICY_BLOCKED");
                else if (!initialConfig.equals(gadget.config())) stop("USB_CHANGED");
                else if (now() >= deadline) stop("USB_TIMEOUT");
            } else if (tx.phase == IDLE && cleanupPending && unlocked()) {
                if (!KuuImageStore.IMAGE.exists() || gadget.empty()) cleanup(null);
                else {
                    tx.phase = ERROR;
                    tx.error = "RESTORE_FAILED";
                }
            }
            notifyState();
        } catch (IOException | RuntimeException e) {
            if (tx.ownsUsb()) tx.restore(now(), "USB_ERROR");
            else if (tx.phase != IDLE) stop("USB_ERROR");
            else if (cleanupPending) {
                tx.phase = ERROR;
                tx.error = "RESTORE_FAILED";
                notifyState();
            }
        }
        schedule();
    }

    private void notifyState() {
        try {
            updateNotification();
        } catch (RuntimeException unavailable) {
            // Sharing must not continue without a local eject control.
            if (tx.ownsUsb() && tx.phase != ERROR) tx.restore(now(), "NO_NOTIFICATION");
            else if (copying) store.cancelled = true;
        }
    }

    private void updateNotification() {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (tx.phase == IDLE) {
            nm.cancelAsUser(APP, ID, UserHandle.SYSTEM);
            lastText = null;
            return;
        }
        String text;
        switch (tx.phase) {
            case PICKING: text = "Choose an image on your device"; break;
            case STAGING: text = "Preparing image · " + store.bytes * 100 / store.size + "%"; break;
            case SWITCHING: text = "Connecting USB image"; break;
            case ACTIVE: text = tx.enumerated ? "Connected · Read only" : "Ready · Connect a computer"; break;
            case RESTORING: text = "Restoring USB"; break;
            default: text = "USB restore failed · Tap Retry";
        }
        if (text.equals(lastText) || (tx.phase == STAGING && now() - lastNotification < 1000)) return;
        PendingIntent stop = PendingIntent.getBroadcastAsUser(context, generation,
                new Intent(STOP).setPackage("android").putExtra("generation", generation),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT, UserHandle.SYSTEM);
        Notification n = new Notification.Builder(context, SystemNotificationChannels.USB)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("Host Image").setContentText(text).setOnlyAlertOnce(true)
                .setOngoing(true).setLocalOnly(true).setSilent(true)
                .addAction(new Notification.Action.Builder(null, tx.phase == ERROR ? "Retry"
                        : tx.phase == ACTIVE ? "Eject" : "Cancel", stop).build()).build();
        nm.notifyAsUser(APP, ID, n, UserHandle.SYSTEM);
        lastText = text;
        lastNotification = now();
    }
}
