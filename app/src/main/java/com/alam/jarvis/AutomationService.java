package com.alam.jarvis;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Locale;

public final class AutomationService extends AccessibilityService {
    private static volatile AutomationService instance;

    public static AutomationService getInstance() {
        return instance;
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public boolean execute(String command) {
        try {
            String text = command == null ? "" : command.trim();
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.equals("back") || lower.equals("go back")) return performGlobalAction(GLOBAL_ACTION_BACK);
            if (lower.equals("home") || lower.equals("go home")) return performGlobalAction(GLOBAL_ACTION_HOME);
            if (lower.equals("recents") || lower.equals("recent apps")) return performGlobalAction(GLOBAL_ACTION_RECENTS);
            if (lower.equals("scroll up") || lower.equals("scroll down")) return scroll(lower.endsWith("down"));
            if (lower.startsWith("type ")) return setFocusedText(text.substring(5));
            if (lower.startsWith("tap ")) {
                String[] xy = lower.substring(4).trim().split("[, ]+");
                if (xy.length == 2) return tap(Float.parseFloat(xy[0]), Float.parseFloat(xy[1]));
            }
            if (lower.startsWith("swipe ")) {
                String[] coords = lower.substring(6).trim().split("[, ]+");
                if (coords.length == 4) return swipe(Float.parseFloat(coords[0]), Float.parseFloat(coords[1]),
                        Float.parseFloat(coords[2]), Float.parseFloat(coords[3]));
            }
            if (lower.startsWith("open app ")) return launchApp(text.substring(9).trim());
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean scroll(boolean forward) {
        int action = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            try {
                if (scrollNode(root, action)) return true;
            } finally {
                root.recycle();
            }
        }

        float width = getResources().getDisplayMetrics().widthPixels;
        float height = getResources().getDisplayMetrics().heightPixels;
        float x = width * 0.5f;
        float lower = height * 0.78f;
        float upper = height * 0.30f;
        return forward ? swipe(x, lower, x, upper) : swipe(x, upper, x, lower);
    }

    private boolean scrollNode(AccessibilityNodeInfo node, int action) {
        if (node.isVisibleToUser() && node.isScrollable() && node.performAction(action)) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (scrollNode(child, action)) return true;
            } finally {
                child.recycle();
            }
        }
        return false;
    }

    private boolean setFocusedText(String value) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focus == null) {
            root.recycle();
            return false;
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean result = focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        focus.recycle();
        root.recycle();
        return result;
    }

    private boolean tap(float x, float y) {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 100)).build();
        return dispatchGesture(gesture, null, null);
    }

    private boolean swipe(float x1, float y1, float x2, float y2) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 350)).build();
        return dispatchGesture(gesture, null, null);
    }

    private boolean launchApp(String requestedName) {
        if (requestedName.isEmpty()) return false;
        for (android.content.pm.ApplicationInfo app : getPackageManager().getInstalledApplications(0)) {
            try {
                CharSequence label = getPackageManager().getApplicationLabel(app);
                if (label.toString().equalsIgnoreCase(requestedName)
                        || app.packageName.equalsIgnoreCase(requestedName)) {
                    Intent launch = getPackageManager().getLaunchIntentForPackage(app.packageName);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(launch);
                        return true;
                    }
                }
            } catch (Exception ignored) { }
        }
        return false;
    }
}
