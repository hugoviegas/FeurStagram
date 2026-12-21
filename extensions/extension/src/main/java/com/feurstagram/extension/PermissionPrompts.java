package com.feurstagram.extension;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Stops Instagram asking for precise location and contacts on every launch.
 *
 * Every runtime permission request in the app is rerouted here (the
 * "Permission prompts" patch rewrites calls to Activity.requestPermissions).
 * While the setting is on, precise location and contacts that are not granted
 * are taken out of each request, so Android never asks for them; approximate
 * location and everything else are asked as usual. Instagram's own full-screen
 * contacts step in its setup flows is skipped too (the "Contacts step" patch).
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

    /**
     * Replaces {@code activity.requestPermissions(permissions, requestCode)}.
     *
     * While the setting is on, precise location and contacts that are not granted
     * are taken out of the request, so Android only asks for the rest (Instagram
     * often asks for notifications, contacts and location in one go). When nothing
     * is left to ask, Instagram gets its usual result callback at once, with the
     * silenced permissions denied, and no dialog is shown.
     */
    public static void requestPermissions(final Activity activity, final String[] permissions,
                                          final int requestCode) {
        try {
            if (activity != null && permissions != null && permissions.length > 0
                    && Config.arePermissionPromptsStopped()) {
                final int[] results = new int[permissions.length];
                List<String> rest = new ArrayList<>();
                boolean silenced = false;
                boolean restGranted = true;
                for (int i = 0; i < permissions.length; i++) {
                    String permission = permissions[i];
                    if (granted(activity, permission)) {
                        results[i] = PackageManager.PERMISSION_GRANTED;
                        rest.add(permission);
                    } else if (isSilenced(permission)) {
                        results[i] = PackageManager.PERMISSION_DENIED;
                        silenced = true;
                    } else {
                        results[i] = PackageManager.PERMISSION_DENIED;
                        rest.add(permission);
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
                if (silenced) {
                    activity.requestPermissions(rest.toArray(new String[0]), requestCode);
                    return;
                }
            }
        } catch (Throwable ignored) {
            // Anything unexpected: let Android handle the request normally.
        }
        activity.requestPermissions(permissions, requestCode);
    }

    /** Contacts steps already skipped, so a screen is skipped once at most. */
    private static final Set<Object> skippedSteps =
            Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());

    /**
     * Called from the start of Instagram's "Allow access to contacts" setup step
     * (the "Contacts step" patch). While the setting is on and contacts are not
     * granted, it runs the screen's own skip action, the one its Skip button runs,
     * right after the screen has started. {@code skipMethod} is that static
     * method's name, found when the APK was patched.
     */
    public static void skipContactsStep(final Object fragment, final String skipMethod) {
        try {
            if (fragment == null || skipMethod == null || !Config.arePermissionPromptsStopped()) return;
            Object context = call(fragment, "getContext");
            if (!(context instanceof Context)
                    || granted((Context) context, "android.permission.READ_CONTACTS")) return;
            synchronized (skippedSteps) {
                if (!skippedSteps.add(fragment)) return;
            }
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    if (!Boolean.TRUE.equals(call(fragment, "isAdded"))) return;
                    Method skip = findStatic(fragment.getClass(), skipMethod);
                    if (skip != null) skip.invoke(null, fragment);
                } catch (Throwable ignored) {
                    // The screen stays as it was; the user can still tap Skip.
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static Object call(Object target, String name) throws Exception {
        Method method = target.getClass().getMethod(name);
        return method.invoke(target);
    }

    private static Method findStatic(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if (m.getName().equals(name) && Modifier.isStatic(m.getModifiers())
                        && params.length == 1 && params[0].isAssignableFrom(type)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }
}
