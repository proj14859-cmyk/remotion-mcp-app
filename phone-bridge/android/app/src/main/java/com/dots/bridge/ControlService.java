package com.dots.bridge;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.graphics.*;
import android.os.*;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class ControlService extends AccessibilityService {
    static volatile ControlService instance;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { SessionService.active.set(false); }
    @Override public void onDestroy() {
        instance = null;
        SessionService.active.set(false);
        super.onDestroy();
    }

    private JSONObject result(boolean ok, JSONObject data, String error) {
        JSONObject value = new JSONObject();
        try {
            value.put("ok", ok).put("data", data == null ? new JSONObject() : data);
            if (error != null) value.put("error", error);
        } catch (Exception ignored) { }
        return value;
    }

    private void requireTarget(String expected) throws Exception {
        if (!SessionService.active.get()) throw new Exception("Sesión detenida");
        if (!expected.equals("com.alightcreative.motion") && !expected.equals(getPackageName())) {
            throw new Exception("Aplicación fuera del alcance permitido");
        }
        if (getSystemService(KeyguardManager.class).isKeyguardLocked()
                || !getSystemService(PowerManager.class).isInteractive()) {
            throw new Exception("Desbloquea el teléfono");
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !expected.contentEquals(root.getPackageName())) {
            if (root != null) root.recycle();
            throw new Exception("Abre la aplicación esperada y cierra los diálogos del sistema");
        }
        root.recycle();
    }

    JSONObject execute(JSONObject command) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<JSONObject> output = new AtomicReference<>();
        long deadline = SystemClock.elapsedRealtime() + 7500;
        main.post(() -> {
            try {
                if (SystemClock.elapsedRealtime() >= deadline) throw new Exception("Acción vencida");
                String expected = command.getString("expected_package");
                requireTarget(expected);
                JSONObject action = command.getJSONObject("action");
                String type = action.getString("type");
                if ("screenshot".equals(type)) {
                    capture(expected, output, done);
                    return;
                }
                if ("tap".equals(type) || "swipe".equals(type)) {
                    gesture(expected, action, output, done);
                    return;
                }
                JSONObject data = new JSONObject().put("package", expected);
                if ("tree".equals(type)) {
                    AccessibilityNodeInfo root = getRootInActiveWindow();
                    JSONArray nodes = new JSONArray();
                    if (root != null) {
                        walk(root, nodes, 0);
                        root.recycle();
                    }
                    data.put("nodes", nodes).put("coordinate_space", "physical_screen_pixels");
                } else if ("text".equals(type)) {
                    AccessibilityNodeInfo root = getRootInActiveWindow();
                    AccessibilityNodeInfo focused = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    try {
                        if (focused == null || !focused.isEditable() || focused.isPassword()
                                || !expected.contentEquals(focused.getPackageName())) {
                            throw new Exception("Enfoca un campo editable que no sea una contraseña");
                        }
                        Bundle values = new Bundle();
                        values.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                action.getString("text"));
                        if (!focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, values)) {
                            throw new Exception("El campo no admite escritura por accesibilidad");
                        }
                    } finally {
                        if (focused != null) focused.recycle();
                        if (root != null) root.recycle();
                    }
                } else if ("back".equals(type)) {
                    if (!performGlobalAction(GLOBAL_ACTION_BACK)) throw new Exception("No se pudo volver");
                } else {
                    throw new Exception("Acción desconocida");
                }
                output.set(result(true, data, null));
            } catch (Exception error) {
                output.set(result(false, null, error.getMessage()));
            }
            done.countDown();
        });
        if (!done.await(8, TimeUnit.SECONDS)) {
            return result(false, null, "Resultado no confirmado. Observa antes de reintentar.");
        }
        return output.get();
    }

    private void gesture(String expected, JSONObject action, AtomicReference<JSONObject> output,
                         CountDownLatch done) throws Exception {
        DisplayMetrics metrics = new DisplayMetrics();
        getSystemService(android.view.WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);
        float x = coordinate(action, "x", metrics.widthPixels);
        float y = coordinate(action, "y", metrics.heightPixels);
        Path path = new Path();
        path.moveTo(x, y);
        boolean swipe = "swipe".equals(action.getString("type"));
        if (swipe) path.lineTo(coordinate(action, "end_x", metrics.widthPixels),
                coordinate(action, "end_y", metrics.heightPixels));
        long duration = action.optLong("duration_ms", swipe ? 500 : 80);
        if (duration < 40 || duration > 2000) throw new Exception("Duración fuera de rango");
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build();
        boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription description) {
                output.set(result(true, null, null));
                done.countDown();
            }
            @Override public void onCancelled(GestureDescription description) {
                output.set(result(false, null, "Gesto cancelado"));
                done.countDown();
            }
        }, main);
        if (!accepted) {
            output.set(result(false, null, "Android rechazó el gesto"));
            done.countDown();
        }
    }

    private float coordinate(JSONObject action, String key, int size) throws Exception {
        double value = action.getDouble(key);
        if (!Double.isFinite(value) || value < 0 || value > 1) throw new Exception("Coordenada inválida");
        return (float) (value * (size - 1));
    }

    private void walk(AccessibilityNodeInfo node, JSONArray out, int depth) throws Exception {
        if (out.length() >= 150 || depth > 15) return;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        JSONObject item = new JSONObject()
                .put("class", String.valueOf(node.getClassName()))
                .put("id", node.getViewIdResourceName())
                .put("text", node.isPassword() ? "[oculto]" : trim(node.getText()))
                .put("description", node.isPassword() ? "" : trim(node.getContentDescription()))
                .put("editable", node.isEditable()).put("clickable", node.isClickable())
                .put("bounds", new JSONArray(new int[]{bounds.left, bounds.top, bounds.right, bounds.bottom}));
        out.put(item);
        for (int index = 0; index < node.getChildCount() && out.length() < 150; index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            if (child != null) {
                walk(child, out, depth + 1);
                child.recycle();
            }
        }
    }

    private String trim(CharSequence value) {
        String text = value == null ? "" : value.toString();
        return text.substring(0, Math.min(160, text.length()));
    }

    private void capture(String expected, AtomicReference<JSONObject> output, CountDownLatch done) {
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult screenshot) {
                Bitmap hardware = null;
                Bitmap software = null;
                Bitmap scaled = null;
                try {
                    requireTarget(expected);
                    hardware = Bitmap.wrapHardwareBuffer(screenshot.getHardwareBuffer(), screenshot.getColorSpace());
                    if (hardware == null) throw new Exception("Captura vacía");
                    software = hardware.copy(Bitmap.Config.ARGB_8888, false);
                    float ratio = Math.min(1f, 1280f / Math.max(software.getWidth(), software.getHeight()));
                    scaled = Bitmap.createScaledBitmap(software, Math.max(1, Math.round(software.getWidth() * ratio)),
                            Math.max(1, Math.round(software.getHeight() * ratio)), true);
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    scaled.compress(Bitmap.CompressFormat.JPEG, 75, bytes);
                    requireTarget(expected);
                    output.set(result(true, new JSONObject().put("image_base64",
                            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
                            .put("width", scaled.getWidth()).put("height", scaled.getHeight())
                            .put("screen_width", software.getWidth()).put("screen_height", software.getHeight())
                            .put("coordinate_space", "normalized_full_screen").put("package", expected), null));
                } catch (Exception error) {
                    output.set(result(false, null, error.getMessage()));
                } finally {
                    screenshot.getHardwareBuffer().close();
                    if (scaled != null && scaled != software) scaled.recycle();
                    if (software != null) software.recycle();
                    if (hardware != null) hardware.recycle();
                    done.countDown();
                }
            }
            @Override public void onFailure(int errorCode) {
                output.set(result(false, null, "Captura rechazada por Android: " + errorCode));
                done.countDown();
            }
        });
    }
}
