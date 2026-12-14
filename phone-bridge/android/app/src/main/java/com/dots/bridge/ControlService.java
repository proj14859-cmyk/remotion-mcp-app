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
import java.util.ArrayList;
import java.util.List;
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
        if (SystemClock.elapsedRealtime() >= SessionService.authorizedUntil) {
            throw new Exception("La autorización temporal venció");
        }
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

    private AccessibilityNodeInfo targetRoot(String expected) throws Exception {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !expected.contentEquals(root.getPackageName())) {
            if (root != null) root.recycle();
            throw new Exception("La interfaz esperada ya no está disponible");
        }
        return root;
    }

    private void checkBudget(long deadline) throws Exception {
        if (!SessionService.active.get()) throw new Exception("Sesión detenida");
        if (SystemClock.elapsedRealtime() >= SessionService.authorizedUntil) {
            throw new Exception("La autorización temporal venció");
        }
        if (SystemClock.elapsedRealtime() >= deadline) throw new Exception("Tiempo de ejecución agotado");
    }

    JSONObject execute(JSONObject command) throws Exception {
        try {
            String expected = command.getString("expected_package");
            JSONObject action = command.getJSONObject("action");
            long started = SystemClock.elapsedRealtime();
            long deadline = started + Math.min(22000, command.optLong("_budget_ms", 7500));
            if ("batch".equals(action.getString("type"))) {
                return new BatchRunner(new BatchRunner.Backend() {
                    public long now() { return SystemClock.elapsedRealtime(); }
                    public void check(long end) throws Exception {
                        onMain(() -> { requireTarget(expected); return new JSONObject(); }, end);
                    }
                    public void condition(JSONObject value, long end) throws Exception {
                        awaitCondition(expected, value, end);
                    }
                    public JSONObject action(JSONObject value, long end) throws Exception {
                        JSONObject response = executeOne(expected, value, end);
                        if (!response.optBoolean("ok")) throw new Exception(response.optString("error"));
                        return response.getJSONObject("data");
                    }
                    public void pause(long milliseconds, long end) throws Exception {
                        long until = Math.min(end, now() + milliseconds);
                        do {
                            checkBudget(end);
                            if (now() >= until) break;
                            Thread.sleep(Math.min(40, until - now()));
                        } while (true);
                    }
                    public JSONObject screenshot(long end) throws Exception {
                        JSONObject response = executeOne(expected, new JSONObject().put("type", "screenshot"), end);
                        if (!response.optBoolean("ok")) throw new Exception(response.optString("error"));
                        return response.getJSONObject("data");
                    }
                }).run(action, deadline);
            }
            JSONObject response = executeOne(expected, action, deadline);
            response.getJSONObject("data").put("execution_ms", SystemClock.elapsedRealtime() - started);
            return response;

        } catch (Exception failure) {
            return result(false, null, failure.getMessage());
        }
    }

    private interface UiWork { JSONObject run() throws Exception; }

    private JSONObject onMain(UiWork work, long deadline) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<JSONObject> output = new AtomicReference<>();
        AtomicReference<Exception> failure = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        main.post(() -> {
            try {
                if (cancelled.get()) return;
                checkBudget(deadline);
                output.set(work.run());
            } catch (Exception error) { failure.set(error); }
            finally { done.countDown(); }
        });
        try {
            while (!done.await(40, TimeUnit.MILLISECONDS)) checkBudget(deadline);
            if (failure.get() != null) throw failure.get();
            if (output.get() == null) throw new Exception("Operación no confirmada");
            return output.get();
        } finally {
            cancelled.set(true);
        }
    }

    private JSONObject executeOne(String expected, JSONObject action, long deadline) throws Exception {
        if ("wait_for".equals(action.getString("type"))) {
            awaitCondition(expected, action.getJSONObject("condition"), deadline);
            return result(true, new JSONObject().put("condition_met", true), null);
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<JSONObject> output = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        long actionDeadline = Math.min(deadline, SystemClock.elapsedRealtime() + 7500);
        main.post(() -> {
            try {
                if (cancelled.get()) return;
                checkBudget(actionDeadline);
                requireTarget(expected);
                String type = action.getString("type");
                if ("screenshot".equals(type)) {
                    capture(expected, output, done, actionDeadline, cancelled);
                    return;
                }
                if ("tap".equals(type) || "swipe".equals(type)) {
                    gesture(expected, action, output, done);
                    return;
                }
                JSONObject data = new JSONObject().put("package", expected);
                if ("tree".equals(type)) {
                    AccessibilityNodeInfo root = targetRoot(expected);
                    JSONArray nodes = new JSONArray();
                    if (root != null) {
                        try { walk(root, nodes, 0); } finally { root.recycle(); }
                    }
                    data.put("nodes", nodes).put("coordinate_space", "physical_screen_pixels");
                } else if ("text".equals(type) || "click".equals(type)) {
                    AccessibilityNodeInfo root = targetRoot(expected);
                    AccessibilityNodeInfo target = null;
                    try {
                        JSONObject selector = action.optJSONObject("selector");
                        if (selector != null) target = uniqueNode(root, selector, expected);
                        else if (root != null) target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                        if (target == null || !target.isVisibleToUser() || !target.isEnabled()
                                || target.isPassword() || !trusted(target, expected)) {
                            throw new Exception("No se encontró un control visible y autorizado");
                        }
                        if ("text".equals(type)) {
                            if (!target.isEditable()) throw new Exception("El control no es editable");
                            String text = action.getString("text");
                            if (text.length() > 2000) throw new Exception("Texto demasiado largo");
                            Bundle values = new Bundle();
                            values.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                            if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, values)) {
                                throw new Exception("El campo no admite escritura por accesibilidad");
                            }
                        } else {
                            if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                throw new Exception("El control rechazó ACTION_CLICK");
                            }
                        }
                    } finally {
                        if (target != null) target.recycle();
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
        try {
            while (!done.await(40, TimeUnit.MILLISECONDS)) checkBudget(actionDeadline);
            if (output.get() == null) throw new Exception("Resultado no confirmado");
            return output.get();
        } catch (Exception error) {
            return result(false, null, error.getMessage());
        } finally {
            cancelled.set(true);
        }
    }

    private boolean trusted(AccessibilityNodeInfo node, String expected) {
        // A null package on a Compose child is allowed only after its root was verified.
        return node.getPackageName() == null || expected.contentEquals(node.getPackageName());
    }

    private List<AccessibilityNodeInfo> nodes(AccessibilityNodeInfo root, JSONObject selector,
                                             String expected) throws Exception {
        if (root == null || !expected.contentEquals(root.getPackageName())) {
            throw new Exception("La interfaz esperada ya no está disponible");
        }
        String id = selector.optString("resource_id", "");
        if (!id.isEmpty() && !id.startsWith(expected + ":id/")) {
            throw new Exception("Identificador fuera de la aplicación esperada");
        }
        if (id.isEmpty() && selector.optString("text", "").isEmpty()
                && selector.optString("description", "").isEmpty()
                && !(selector.optBoolean("editable") && selector.optBoolean("focused"))) {
            throw new Exception("Selector demasiado amplio");
        }
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        search(root, selector, expected, found, 0, new int[]{0});
        return found;
    }

    private void search(AccessibilityNodeInfo node, JSONObject selector, String expected,
                        List<AccessibilityNodeInfo> found, int depth, int[] visited) throws Exception {
        if (node == null || depth > 40 || visited[0]++ >= 1000 || found.size() >= 2) return;
        boolean match = node.isVisibleToUser() && node.isEnabled() && !node.isPassword() && trusted(node, expected);
        match &= equal(selector, "resource_id", node.getViewIdResourceName());
        match &= equal(selector, "text", node.getText());
        match &= equal(selector, "description", node.getContentDescription());
        match &= equal(selector, "class_name", node.getClassName());
        if (selector.has("editable") && !selector.isNull("editable")) match &= selector.getBoolean("editable") == node.isEditable();
        if (selector.has("focused") && !selector.isNull("focused")) match &= selector.getBoolean("focused") == node.isFocused();
        if (match) found.add(AccessibilityNodeInfo.obtain(node));
        for (int index = 0; index < node.getChildCount() && found.size() < 2; index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            if (child != null) {
                try { search(child, selector, expected, found, depth + 1, visited); }
                finally { child.recycle(); }
            }
        }
    }

    private boolean equal(JSONObject selector, String key, CharSequence actual) throws Exception {
        return !selector.has(key) || selector.isNull(key)
                || selector.getString(key).contentEquals(actual == null ? "" : actual);
    }

    private AccessibilityNodeInfo uniqueNode(AccessibilityNodeInfo root, JSONObject selector,
                                              String expected) throws Exception {
        List<AccessibilityNodeInfo> found = nodes(root, selector, expected);
        if (found.size() != 1) {
            for (AccessibilityNodeInfo item : found) item.recycle();
            throw new Exception(found.isEmpty() ? "Control no encontrado" : "Selector ambiguo: hay varios controles");
        }
        return found.get(0);
    }

    private void awaitCondition(String expected, JSONObject condition, long deadline) throws Exception {
        int timeout = condition.optInt("timeout_ms", 1500);
        if (timeout < 0 || timeout > 4000) throw new Exception("Espera fuera de rango");
        long until = Math.min(deadline, SystemClock.elapsedRealtime() + timeout);
        do {
            JSONObject answer = onMain(() -> {
                requireTarget(expected);
                AccessibilityNodeInfo root = targetRoot(expected);
                List<AccessibilityNodeInfo> matches = null;
                try {
                    matches = nodes(root, condition.getJSONObject("selector"), expected);
                    boolean exists = condition.optBoolean("exists", true);
                    if (exists && matches.size() > 1) throw new Exception("Condición ambigua");
                    boolean met = exists ? matches.size() == 1 : matches.isEmpty();
                    if (met && condition.has("text_equals") && !condition.isNull("text_equals")) {
                        met = exists && condition.getString("text_equals").contentEquals(
                                matches.get(0).getText() == null ? "" : matches.get(0).getText());
                    }
                    return new JSONObject().put("met", met);
                } finally {
                    if (matches != null) for (AccessibilityNodeInfo item : matches) item.recycle();
                    if (root != null) root.recycle();
                }
            }, deadline);
            if (answer.getBoolean("met")) return;
            if (SystemClock.elapsedRealtime() >= until) throw new Exception("Condición no cumplida");
            checkBudget(deadline);
            Thread.sleep(Math.min(50, Math.max(1, until - SystemClock.elapsedRealtime())));
        } while (true);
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
                .put("focused", node.isFocused()).put("visible", node.isVisibleToUser())
                .put("enabled", node.isEnabled())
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

    private void capture(String expected, AtomicReference<JSONObject> output, CountDownLatch done,
                         long deadline, java.util.concurrent.atomic.AtomicBoolean cancelled) {
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult screenshot) {
                Bitmap hardware = null;
                Bitmap software = null;
                Bitmap scaled = null;
                try {
                    if (cancelled.get()) throw new Exception("Captura cancelada");
                    checkBudget(deadline);
                    requireTarget(expected);
                    hardware = Bitmap.wrapHardwareBuffer(screenshot.getHardwareBuffer(), screenshot.getColorSpace());
                    if (hardware == null) throw new Exception("Captura vacía");
                    software = hardware.copy(Bitmap.Config.ARGB_8888, false);
                    float ratio = Math.min(1f, 1280f / Math.max(software.getWidth(), software.getHeight()));
                    scaled = Bitmap.createScaledBitmap(software, Math.max(1, Math.round(software.getWidth() * ratio)),
                            Math.max(1, Math.round(software.getHeight() * ratio)), true);
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    scaled.compress(Bitmap.CompressFormat.JPEG, 75, bytes);
                    if (cancelled.get()) throw new Exception("Captura cancelada");
                    checkBudget(deadline);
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
