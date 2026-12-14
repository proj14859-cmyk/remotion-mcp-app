package com.dots.bridge;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import org.json.JSONObject;
import java.net.URI;

public class MainActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private EditText url;
    private EditText code;
    private Button pair;
    private int taps = 0;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            status.setText(SessionService.status + "\nAccesibilidad: "
                    + (ControlService.instance == null ? "pendiente" : "conectada")
                    + (SessionService.sessionId == null ? "" : "\nSesión: " + SessionService.sessionId));
            main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(32, 24, 32, 48);
        scroll.addView(content);
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText("Dots Phone Bridge · 0.2");
        title.setTextSize(24);
        content.addView(title);
        TextView info = new TextView(this);
        info.setText("Sesión visible y temporal. El controlador podrá ver capturas de pantalla completas y enviar gestos o texto solo cuando Alight Motion o esta app estén abiertos.\n\n1. Activa Accesibilidad.\n2. Introduce servidor y código temporal.\n3. Pulsa INICIAR y abre Alight Motion.\nPuedes detener desde aquí o desde la notificación.");
        content.addView(info);

        addButton(content, "1 · Abrir Accesibilidad", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        url = new EditText(this);
        url.setHint("https://tu-servidor.onrender.com");
        url.setSingleLine();
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        url.setText(getPreferences(0).getString("server", ""));
        content.addView(url);
        code = new EditText(this);
        code.setHint("Código de ocho caracteres");
        code.setSingleLine();
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        content.addView(code);

        pair = addButton(content, "2 · Vincular", v -> pair());
        addButton(content, "3 · INICIAR sesión", v -> {
            if (SessionService.deviceToken == null || ControlService.instance == null) {
                Toast.makeText(this, "Primero vincula y activa Accesibilidad", Toast.LENGTH_LONG).show();
                return;
            }
            startForegroundService(new Intent(this, SessionService.class));
        });
        addButton(content, "DETENER sesión", v -> {
            // Disable actions immediately even if the network is unavailable.
            SessionService.active.set(false);
            stopService(new Intent(this, SessionService.class));
            SessionService.status = "Sesión detenida. Vincula de nuevo.";
        });
        status = new TextView(this);
        status.setTextIsSelectable(true);
        status.setId(getResources().getIdentifier("session_status", "id", getPackageName()));
        content.addView(status);

        TextView testTitle = new TextView(this);
        testTitle.setText("\nPantalla de prueba\nUna vez iniciada la sesión, prueba capturas, gestos y texto aquí.");
        content.addView(testTitle);
        Button testCounter = addButton(content, "Toques de prueba: 0", v -> {
            taps++;
            ((Button) v).setText("Toques de prueba: " + taps);
            v.setBackgroundColor(taps % 2 == 0 ? Color.LTGRAY : Color.CYAN);
        });
        testCounter.setId(getResources().getIdentifier("test_counter", "id", getPackageName()));
        testCounter.setAllCaps(false);
        EditText test = new EditText(this);
        test.setId(getResources().getIdentifier("test_input", "id", getPackageName()));
        test.setHint("Toca aquí para probar escritura remota");
        test.setContentDescription("Campo de prueba editable");
        content.addView(test);
    }

    private Button addButton(LinearLayout parent, String text, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(listener);
        parent.addView(button);
        return button;
    }

    private void pair() {
        if (SessionService.running.get()) {
            Toast.makeText(this, "Detén la sesión antes de vincular de nuevo", Toast.LENGTH_LONG).show();
            return;
        }
        String entered = url.getText().toString().trim().replaceAll("/+$", "");
        String pairingCode = code.getText().toString().trim().toUpperCase(java.util.Locale.ROOT);
        try {
            URI uri = new URI(entered);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null
                    || !(uri.getPath().isEmpty() || uri.getPath().equals("/"))) {
                throw new Exception("Usa la dirección raíz HTTPS del servidor");
            }
            if (!pairingCode.matches("[A-F0-9]{8}")) throw new Exception("El código debe tener ocho caracteres");
        } catch (Exception error) {
            Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        pair.setEnabled(false);
        SessionService.status = "Vinculando…";
        new Thread(() -> {
            try {
                JSONObject response = Net.request(entered, "/v1/pair", null,
                        new JSONObject().put("code", pairingCode).put("name", android.os.Build.MODEL)
                                .put("client_version", "0.2.0")
                                .put("capabilities", new org.json.JSONArray(
                                        new String[]{"batch", "selectors", "wait_for", "metrics", "long_poll"})));
                SessionService.serverUrl = entered;
                SessionService.deviceToken = response.getString("device_token");
                SessionService.sessionId = response.getString("session_id");
                SessionService.authorizedUntil = android.os.SystemClock.elapsedRealtime()
                        + response.getLong("expires_in") * 1000;
                SessionService.status = "Vinculado. Pulsa INICIAR cuando quieras permitir el control.";
                getPreferences(0).edit().putString("server", entered).apply();
                main.post(() -> code.setText(""));
            } catch (Exception error) {
                SessionService.status = "No se pudo vincular: " + error.getMessage();
            } finally {
                main.post(() -> pair.setEnabled(true));
            }
        }, "bridge-pair").start();
    }

    @Override protected void onResume() {
        super.onResume();
        main.post(refresh);
    }
    @Override protected void onPause() {
        main.removeCallbacks(refresh);
        super.onPause();
    }
}
