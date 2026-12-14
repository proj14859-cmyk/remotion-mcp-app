package com.dots.bridge;

import android.app.*;
import android.content.Intent;
import android.os.IBinder;
import android.os.SystemClock;
import org.json.JSONObject;
import java.util.concurrent.atomic.AtomicBoolean;

public class SessionService extends Service {
    static volatile String serverUrl;
    static volatile String deviceToken;
    static volatile String sessionId;
    static volatile long authorizedUntil;
    static volatile String status = "Sin sesión";
    static final AtomicBoolean active = new AtomicBoolean(false);
    static final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean closing = false;
    private Thread worker;

    @Override public void onCreate() {
        super.onCreate();
        running.set(true);
        NotificationChannel channel = new NotificationChannel(
                "bridge", "Sesión de control", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "STOP".equals(intent.getAction())) {
            stopLocal();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null) return START_NOT_STICKY;
        if (serverUrl == null || deviceToken == null || ControlService.instance == null) {
            status = "Vincula y activa Accesibilidad antes de iniciar";
            stopSelf();
            return START_NOT_STICKY;
        }
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, SessionService.class).setAction("STOP"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 2,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, "bridge")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Dots · sesión de control")
                .setContentText("Alight Motion o pantalla de prueba. Pulsa DETENER para finalizar.")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "DETENER", stop).build())
                .build();
        startForeground(7, notification);
        String url = serverUrl;
        String token = deviceToken;
        worker = new Thread(() -> runSession(url, token), "bridge-session");
        worker.start();
        return START_NOT_STICKY;
    }

    private void runSession(String url, String token) {
        try {
            status = "Iniciando sesión…";
            Net.request(url, "/v1/device/start", token, new JSONObject());
            if (closing) return;
            active.set(true);
            status = "Sesión activa";
            while (active.get() && !closing) {
                long pollStarted = SystemClock.elapsedRealtime();
                JSONObject response = Net.request(url, "/v1/device/next?wait_ms=15000", token, null, 22000);
                long pollDuration = SystemClock.elapsedRealtime() - pollStarted;
                if (!active.get()) break;
                JSONObject command = response.optJSONObject("command");
                if (command != null) {
                    ControlService control = ControlService.instance;
                    if (control == null) throw new Exception("Accesibilidad se desconectó");
                    double remaining = command.optDouble("expires_at", 0)
                            - response.optDouble("server_time", Double.MAX_VALUE);
                    JSONObject result;
                    long transport = Math.max(0, pollDuration - response.optLong("waited_ms", 0));
                    long budget = (long) (remaining * 1000) - transport - 1000;
                    if (budget < 500) {
                        result = new JSONObject().put("ok", false).put("data", new JSONObject())
                                .put("error", "Acción vencida o sin tiempo suficiente");
                    } else {
                        command.put("_budget_ms", budget);
                        boolean batch = "batch".equals(command.getJSONObject("action").getString("type"));
                        if (batch) status = "Ejecutando lote…";
                        result = control.execute(command);
                        if (batch) {
                            JSONObject data = result.getJSONObject("data");
                            status = result.optBoolean("ok")
                                    ? "Sesión activa · último lote: " + data.optInt("completed_steps")
                                        + " pasos, " + data.optLong("execution_ms") + " ms"
                                    : "Sesión activa · lote detenido: " + result.optString("error");
                        }
                    }
                    if (active.get() && !closing) {
                        try {
                            Net.request(url, "/v1/device/results/" + command.getString("id"), token, result);
                        } catch (java.io.IOException uncertain) {
                            // Resend only the same result. Never execute the command again.
                            if (active.get() && !closing) {
                                Net.request(url, "/v1/device/results/" + command.getString("id"), token, result);
                            }
                        }
                    }
                }
                if (SystemClock.elapsedRealtime() >= authorizedUntil) {
                    throw new Exception("La autorización temporal venció");
                }
            }
        } catch (Exception error) {
            status = "Sesión detenida: " + error.getMessage() + ". Vincula de nuevo.";
        } finally {
            active.set(false);
            try { Net.request(url, "/v1/device/stop", token, new JSONObject()); }
            catch (Exception ignored) { /* Local control has already stopped. */ }
            if (token.equals(deviceToken)) deviceToken = null;
            stopSelf();
        }
    }

    private void stopLocal() {
        closing = true;
        active.set(false);
        if (!status.startsWith("Sesión detenida:")) {
            status = "Sesión detenida. Vincula de nuevo para continuar.";
        }
        if (worker != null) worker.interrupt();
    }

    @Override public void onDestroy() {
        stopLocal();
        running.set(false);
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
