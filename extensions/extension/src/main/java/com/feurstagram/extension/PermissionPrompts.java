package com.feurstagram.extension;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

/**
 * Stops Instagram asking for precise location and contacts on every launch.
 *
 * Every runtime permission request in the app is rerouted here (the
 * "Permission prompts" patch rewrites calls to Activity.requestPermissions).
 * While the setting is on, precise location and contacts that are not granted
 * are answered "denied" on the spot, without the system dialog. If everything
 * else in the same request is already granted (approximate location, typically),
 * no dialog is shown at all and Instagram gets the usual result callback, so
 * approximate location keeps working. Any other request goes to Android as is.
 */
public final class PermissionPrompts {

    private PermissionPrompts() {}

    private static final String FINE = "android.permission.ACCESS_FINE_LOCATION";
    private static final String COARSE = "android.permission.ACCESS_COARSE_LOCATION";

    private static boolean isSilenced(String permission) {
        return FINE.equals(permission)
                || "android.permission.READ_CONTACTS".equals(permission)
                || "android.permission.WRITE_CONTACTS".equals(permission);
    }

    private static boolean granted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Hook for Instagram's own pre-prompts (the contacts modal and the location
     * "permission kit"): true skips them. Keeps the older popups rule too.
     */
    public static boolean shouldSuppressPrompt(String permission) {
        try {
            if (Toasts.shouldSuppressPermission(permission)) return true;
            Context context = Config.getAppContext();
            return Config.arePermissionPromptsStopped() && context != null
                    && isSilenced(permission) && !granted(context, permission);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Replaces {@code activity.requestPermissions(permissions, requestCode)}. */
    public static void requestPermissions(final Activity activity, final String[] permissions,
                                          final int requestCode) {
        try {
            if (activity != null && permissions != null && permissions.length > 0
                    && Config.arePermissionPromptsStopped()) {
                final int[] results = new int[permissions.length];
                boolean silenced = false;
                boolean restGranted = true;
                for (int i = 0; i < permissions.length; i++) {
                    String permission = permissions[i];
                    if (granted(activity, permission)) {
                        results[i] = PackageManager.PERMISSION_GRANTED;
                    } else if (isSilenced(permission)) {
                        results[i] = PackageManager.PERMISSION_DENIED;
                        silenced = true;
                    } else {
                        results[i] = PackageManager.PERMISSION_DENIED;
                        restGranted = false;
                    }
                }
                if (silenced && restGranted) {
                    final String[] asked = permissions.clone();
                    new Handler(Looper.getMainLooper()).post(() -> {
                        try {
                            if (!activity.isFinishing() && !activity.isDestroyed()) {
                                activity.onRequestPermissionsResult(requestCode, asked, results);
                            }
                        } catch (Throwable ignored) {
                        }
                    });
                    return;
                }
            }
        } catch (Throwable ignored) {
            // Anything unexpected: let Android handle the request normally.
        }
        activity.requestPermissions(permissions, requestCode);
    }
}
