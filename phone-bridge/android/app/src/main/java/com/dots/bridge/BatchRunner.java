package com.dots.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

/** Runs a bounded plan on the session worker. All UI work stays in the backend. */
final class BatchRunner {
    interface Backend {
        long now();
        void check(long deadline) throws Exception;
        void condition(JSONObject condition, long deadline) throws Exception;
        JSONObject action(JSONObject action, long deadline) throws Exception;
        void pause(long milliseconds, long deadline) throws Exception;
        JSONObject screenshot(long deadline) throws Exception;
    }

    private final Backend backend;

    BatchRunner(Backend backend) { this.backend = backend; }

    JSONObject run(JSONObject batch, long outerDeadline) throws Exception {
        long started = backend.now();
        int timeout = batch.optInt("timeout_ms", 12000);
        if (timeout < 500 || timeout > 20000) throw new Exception("Duración de lote inválida");
        JSONArray steps = batch.getJSONArray("steps");
        if (steps.length() < 1 || steps.length() > 20) throw new Exception("El lote requiere de uno a veinte pasos");
        // Validate the whole plan before the first side effect.
        for (int index = 0; index < steps.length(); index++) {
            JSONObject step = steps.getJSONObject(index);
            String type = step.getJSONObject("action").getString("type");
            if (!(type.equals("tap") || type.equals("swipe") || type.equals("click")
                    || type.equals("text") || type.equals("back") || type.equals("wait_for"))) {
                throw new Exception("Acción no admitida en un lote");
            }
            if ((type.equals("tap") || type.equals("swipe") || type.equals("back"))
                    && step.optJSONObject("before") == null) {
                throw new Exception("Falta condición antes del paso por coordenadas");
            }
            if (type.equals("text") && step.getJSONObject("action").optJSONObject("selector") == null) {
                throw new Exception("La escritura en lote requiere un selector");
            }
            int settle = step.optInt("settle_ms", 80);
            if (settle < 0 || settle > 1000) throw new Exception("Pausa fuera de rango");
        }

        long deadline = Math.min(outerDeadline, started + timeout);
        JSONArray records = new JSONArray();
        JSONObject data = new JSONObject().put("steps", records);
        boolean ok = true;
        String error = null;
        Integer failedIndex = null;
        for (int index = 0; index < steps.length(); index++) {
            JSONObject step = steps.getJSONObject(index);
            JSONObject action = step.getJSONObject("action");
            long stepStarted = backend.now();
            String phase = "before";
            JSONObject record = new JSONObject().put("index", index)
                    .put("type", action.getString("type"));
            try {
                backend.check(deadline);
                JSONObject before = step.optJSONObject("before");
                if (before != null) backend.condition(before, deadline);
                phase = "action";
                backend.check(deadline);
                backend.action(action, deadline);
                phase = "settle";
                backend.pause(step.optInt("settle_ms", 80), deadline);
                phase = "after";
                JSONObject after = step.optJSONObject("after");
                if (after != null) backend.condition(after, deadline);
                backend.check(deadline);
                record.put("ok", true).put("phase", "complete");
            } catch (Exception failure) {
                ok = false;
                error = shortMessage(failure);
                failedIndex = index;
                record.put("ok", false).put("phase", phase).put("error", error);
            }
            record.put("duration_ms", Math.max(0, backend.now() - stepStarted));
            records.put(record);
            if (!ok) break;
        }
        data.put("completed_steps", ok ? steps.length() : failedIndex)
                .put("failed_index", failedIndex == null ? JSONObject.NULL : failedIndex)
                .put("actions_complete", ok);
        if (batch.optBoolean("screenshot_after", true)) {
            try {
                backend.check(deadline);
                JSONObject image = backend.screenshot(deadline);
                for (String name : new String[]{"image_base64", "width", "height", "screen_width",
                        "screen_height", "coordinate_space", "package"}) {
                    if (image.has(name)) data.put(name, image.get(name));
                }
            } catch (Exception failure) {
                data.put("screenshot_error", shortMessage(failure));
                if (ok) {
                    ok = false;
                    error = "Pasos terminados, pero la captura final no está confirmada";
                }
            }
        }
        data.put("execution_ms", Math.max(0, backend.now() - started));
        JSONObject result = new JSONObject().put("ok", ok).put("data", data);
        if (error != null) result.put("error", error);
        return result;
    }

    private static String shortMessage(Exception error) {
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        return message.substring(0, Math.min(280, message.length()));
    }
}
