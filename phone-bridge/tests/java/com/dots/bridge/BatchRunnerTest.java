package com.dots.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

/** JVM tests of the local executor. No Android device or synthetic speed claim. */
public final class BatchRunnerTest {
    static int passed;

    static class Fake implements BatchRunner.Backend {
        long clock;
        int actions;
        int screenshots;
        boolean active = true;
        boolean stopAfterAction;
        boolean failScreenshot;
        long actionDuration = 20;

        public long now() { return clock; }
        public void check(long deadline) throws Exception {
            if (!active) throw new Exception("Sesión detenida");
            if (clock >= deadline) throw new Exception("Tiempo de ejecución agotado");
        }
        public void condition(JSONObject condition, long deadline) throws Exception {
            check(deadline);
            String id = condition.getJSONObject("selector").optString("resource_id");
            if (id.equals("missing")) throw new Exception("Condición no cumplida");
            if (id.equals("ambiguous")) throw new Exception("Condición ambigua");
        }
        public JSONObject action(JSONObject action, long deadline) throws Exception {
            check(deadline);
            actions++;
            clock += actionDuration;
            if (action.getJSONObject("selector").optString("resource_id").equals("fail")) {
                throw new Exception("Acción rechazada");
            }
            if (stopAfterAction) active = false;
            return new JSONObject();
        }
        public void pause(long milliseconds, long deadline) throws Exception {
            check(deadline);
            clock += milliseconds;
        }
        public JSONObject screenshot(long deadline) throws Exception {
            check(deadline);
            screenshots++;
            if (failScreenshot) throw new Exception("Captura no disponible");
            clock += 10;
            return new JSONObject().put("image_base64", "fixture");
        }
    }

    static JSONObject condition(String id) {
        return new JSONObject().put("selector", new JSONObject().put("resource_id", id));
    }

    static JSONObject step(String id) {
        return new JSONObject().put("action", new JSONObject().put("type", "click")
                .put("selector", new JSONObject().put("resource_id", id))).put("settle_ms", 0);
    }

    static JSONObject plan(JSONObject... steps) {
        return new JSONObject().put("type", "batch").put("timeout_ms", 1000)
                .put("steps", new JSONArray(steps)).put("screenshot_after", false);
    }

    static void expect(boolean truth, String message) {
        if (!truth) throw new AssertionError(message);
    }

    static void success() throws Exception {
        Fake backend = new Fake();
        JSONObject value = plan(step("a"), step("b"), step("c")).put("screenshot_after", true);
        JSONObject reply = new BatchRunner(backend).run(value, 2000);
        expect(reply.getBoolean("ok"), "Lote válido");
        expect(backend.actions == 3 && backend.screenshots == 1, "Tres acciones y una sola captura");
        expect(reply.getJSONObject("data").getInt("execution_ms") == 70, "Métrica medida por el reloj del backend");
        expect(reply.getJSONObject("data").getInt("completed_steps") == 3, "Contar pasos verificados");
        passed++;
    }

    static void guardStopsBeforeAction() throws Exception {
        Fake backend = new Fake();
        JSONObject reply = new BatchRunner(backend).run(
                plan(step("a").put("before", condition("missing")), step("b")), 2000);
        expect(!reply.getBoolean("ok") && backend.actions == 0, "No tocar tras fallo previo");
        expect(reply.getJSONObject("data").getInt("failed_index") == 0, "Índice del fallo");
        passed++;
    }

    static void postconditionStopsAndPreservesPartialState() throws Exception {
        Fake backend = new Fake();
        JSONObject reply = new BatchRunner(backend).run(
                plan(step("a").put("after", condition("missing")), step("b")), 2000);
        expect(!reply.getBoolean("ok") && backend.actions == 1, "No repetir ni continuar");
        JSONObject record = reply.getJSONObject("data").getJSONArray("steps").getJSONObject(0);
        expect(record.getString("phase").equals("after"), "Indicar que la acción sí se envió");
        passed++;
    }

    static void actionFailureStopsLaterSteps() throws Exception {
        Fake backend = new Fake();
        JSONObject reply = new BatchRunner(backend).run(plan(step("a"), step("fail"), step("c")), 2000);
        expect(!reply.getBoolean("ok") && backend.actions == 2, "Detener en el segundo paso");
        expect(reply.getJSONObject("data").getInt("completed_steps") == 1, "Conservar progreso");
        passed++;
    }

    static void localStopSuppressesLaterActionsAndCapture() throws Exception {
        Fake backend = new Fake();
        backend.stopAfterAction = true;
        JSONObject reply = new BatchRunner(backend).run(
                plan(step("a"), step("b")).put("screenshot_after", true), 2000);
        expect(!reply.getBoolean("ok") && backend.actions == 1 && backend.screenshots == 0,
                "Detener también la captura al perder autorización");
        expect(!reply.getJSONObject("data").has("image_base64"), "No enviar imagen tras detener");
        passed++;
    }

    static void deadlineStopsTheBatch() throws Exception {
        Fake backend = new Fake();
        backend.actionDuration = 600;
        JSONObject reply = new BatchRunner(backend).run(
                plan(step("a"), step("b")).put("timeout_ms", 500), 2000);
        expect(!reply.getBoolean("ok") && backend.actions == 1, "Respetar presupuesto de tiempo");
        passed++;
    }

    static void ambiguityStopsBeforeAction() throws Exception {
        Fake backend = new Fake();
        JSONObject reply = new BatchRunner(backend).run(
                plan(step("a").put("before", condition("ambiguous"))), 2000);
        expect(!reply.getBoolean("ok") && backend.actions == 0, "Rechazar selector ambiguo");
        passed++;
    }

    static void invalidPlanIsRejectedBeforeAnyAction() throws Exception {
        Fake backend = new Fake();
        JSONObject nested = new JSONObject().put("action", new JSONObject().put("type", "batch"));
        try {
            new BatchRunner(backend).run(plan(step("a"), nested), 2000);
            throw new AssertionError("Un lote anidado debe fallar");
        } catch (Exception expected) {
            expect(backend.actions == 0, "Validar el plan entero antes de empezar");
        }
        passed++;
    }

    static void screenshotFailureDoesNotHideCompletedActions() throws Exception {
        Fake backend = new Fake();
        backend.failScreenshot = true;
        JSONObject reply = new BatchRunner(backend).run(plan(step("a")).put("screenshot_after", true), 2000);
        expect(!reply.getBoolean("ok"), "La captura pendiente debe señalarse");
        expect(reply.getJSONObject("data").getBoolean("actions_complete"), "Conservar el éxito de acciones");
        expect(reply.getJSONObject("data").has("screenshot_error"), "Mostrar fallo de captura");
        passed++;
    }

    public static void main(String[] arguments) throws Exception {
        success();
        guardStopsBeforeAction();
        postconditionStopsAndPreservesPartialState();
        actionFailureStopsLaterSteps();
        localStopSuppressesLaterActionsAndCapture();
        deadlineStopsTheBatch();
        ambiguityStopsBeforeAction();
        invalidPlanIsRejectedBeforeAnyAction();
        screenshotFailureDoesNotHideCompletedActions();
        System.out.println(passed + " pruebas del ejecutor local aprobadas.");
    }
}
