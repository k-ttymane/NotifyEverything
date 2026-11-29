package com.notifyeverything;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import rikka.shizuku.Shizuku;

/** User-facing controls. No privileged work starts from an incoming intent. */
public final class MainActivity extends Activity {
    private static final int REQUEST_PERMISSION = 100;
    private static final int REQUEST_EXPORT = 101;
    private static final int SERVICE_VERSION = 4;
    private static final int CHUNK_SIZE = 16_384;
    private static final int MAX_REPORT = 12 * 1024 * 1024;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status, results;
    private Button preview, apply, connect, save;
    private IBulk remote;
    private boolean busy, binding, bound, askingPermission;
    private String report = "";
    private String exportSnapshot;

    private final Runnable bindTimeout = () -> {
        if (!binding || isDestroyed()) return;
        disconnect();
        status.setText("Connection timed out. Verify Shizuku is running in ADB mode and retry.");
        buttons();
    };
    private final Shizuku.OnRequestPermissionResultListener permission = (request, result) ->
        main.post(() -> {
            if (isDestroyed() || request != REQUEST_PERMISSION) return;
            askingPermission = false;
            if (result == PackageManager.PERMISSION_GRANTED) bind();
            else status.setText("Shizuku permission denied.");
            buttons();
        });
    private final Shizuku.OnBinderDeadListener shizukuDead = () -> main.post(() -> {
        if (isDestroyed()) return;
        main.removeCallbacks(bindTimeout);
        remote = null;
        binding = false;
        bound = false;
        askingPermission = false;
        status.setText("Shizuku stopped. Any running operation may have changed some settings.");
        buttons();
    });
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            main.post(() -> {
                if (isDestroyed() || !bound || !binding) return;
                main.removeCallbacks(bindTimeout);
                remote = IBulk.Stub.asInterface(binder);
                binding = false;
                status.setText("Connected. Audit first, then explicitly confirm changes.");
                buttons();
            });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            main.post(() -> {
                if (isDestroyed()) return;
                main.removeCallbacks(bindTimeout);
                remote = null;
                binding = false;
                status.setText("Privileged service disconnected. Reconnect to continue.");
                buttons();
            });
        }
    };

    private Shizuku.UserServiceArgs args() {
        return new Shizuku.UserServiceArgs(new ComponentName(getPackageName(), BulkService.class.getName()))
                .daemon(false).processNameSuffix("bulk").version(SERVICE_VERSION);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(16 * getResources().getDisplayMetrics().density);
        root.setPadding(margin, margin, margin, margin);
        setContentView(root);
        TextView heading = new TextView(this);
        heading.setText("Notify Everything v4");
        heading.setTextSize(27);
        root.addView(heading);
        TextView desc = new TextView(this);
        desc.setText("All installed packages, system apps, accessible profiles and detected PCC channels. "
                + "Targets High importance, sound and vibration. Android may refuse protected settings.");
        root.addView(desc);
        status = new TextView(this);
        status.setText("Start Shizuku using Wireless debugging, then connect.");
        root.addView(status);
        connect = addButton(root, "Connect to Shizuku", this::authorize);
        preview = addButton(root, "Audit all packages — no changes", () -> run(false));
        apply = addButton(root, "Enable everything + pop up", () ->
            new AlertDialog.Builder(this).setTitle("Change all configurable live channels?")
                .setMessage("This enables previously blocked notifications and groups, including system apps. "
                    + "It may cause many interruptions. An independent preflight is required. "
                    + "There is no automatic undo; save an audit first if you need a reference.")
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", (dialog, which) -> run(true)).show());
        save = addButton(root, "Save full report", this::confirmExport);
        ScrollView scroll = new ScrollView(this);
        results = new TextView(this);
        results.setTextIsSelectable(true);
        results.setTextSize(13);
        scroll.addView(results);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        Shizuku.addRequestPermissionResultListener(permission);
        Shizuku.addBinderDeadListener(shizukuDead);
        buttons();
    }

    private Button addButton(LinearLayout root, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> action.run());
        root.addView(button);
        return button;
    }

    private void buttons() {
        boolean idle = !busy && !binding && !askingPermission;
        connect.setEnabled(idle && remote == null);
        preview.setEnabled(idle && remote != null);
        apply.setEnabled(idle && remote != null);
        save.setEnabled(idle && !report.isEmpty());
    }

    private void authorize() {
        try {
            if (!Shizuku.pingBinder()) {
                status.setText("Shizuku is not connected yet. Start it, return here and retry.");
                return;
            }
            if (Shizuku.getVersion() < 13 || Shizuku.getUid() != 2000) {
                status.setText("Requires Shizuku v13+ started through ADB/wireless debugging, not root.");
                return;
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) bind();
            else {
                askingPermission = true;
                buttons();
                Shizuku.requestPermission(REQUEST_PERMISSION);
            }
        } catch (Exception e) {
            askingPermission = false;
            status.setText("Authorization failed: " + e.getClass().getSimpleName());
            buttons();
        }
    }

    private void bind() {
        if (binding || remote != null) return;
        disconnect();
        try {
            binding = true;
            bound = true;
            buttons();
            status.setText("Connecting…");
            Shizuku.bindUserService(args(), connection);
            main.postDelayed(bindTimeout, 30_000);
        } catch (Exception e) {
            disconnect();
            status.setText("Connection failed: " + e.getClass().getSimpleName());
            buttons();
        }
    }

    private void disconnect() {
        main.removeCallbacks(bindTimeout);
        if (bound) {
            try { Shizuku.unbindUserService(args(), connection, true); }
            catch (Exception ignored) { /* Service may already have exited. */ }
        }
        bound = false;
        binding = false;
        remote = null;
    }

    /** Binder calls and large report transfers must not block the main thread. */
    private void run(boolean change) {
        if (busy || remote == null) return;
        try {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                disconnect();
                status.setText("Shizuku authorization is unavailable. Reconnect.");
                buttons();
                return;
            }
        } catch (Exception e) {
            disconnect();
            status.setText("Authorization check failed. Reconnect.");
            buttons();
            return;
        }
        busy = true;
        report = "";
        results.setText("");
        buttons();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status.setText(change ? "Preflight, applying and verifying. Keep this app open…" : "Auditing…");
        IBulk worker = remote;
        new Thread(() -> {
            String result;
            boolean received = false;
            try {
                int length = worker.run(change);
                if (length <= 0 || length > MAX_REPORT) throw new IOException("Invalid report size");
                StringBuilder text = new StringBuilder(length);
                for (int offset = 0; offset < length;) {
                    int wanted = Math.min(CHUNK_SIZE, length - offset);
                    String chunk = worker.readReport(offset, wanted);
                    if (chunk == null || chunk.length() != wanted) throw new IOException("Incomplete report");
                    text.append(chunk);
                    offset += chunk.length();
                }
                result = text.toString();
                received = true;
            } catch (Exception e) {
                result = "Operation interrupted; settings may already have changed. Run a new audit.\n" + e;
            }
            final String finished = result;
            final boolean completeTransfer = received;
            main.post(() -> {
                if (isDestroyed()) return;
                report = finished;
                busy = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                status.setText(completeTransfer ? "Report received. Review all audit sections; completion is not guaranteed."
                        : "Operation interrupted. Reconnect and audit again.");
                if (!completeTransfer) disconnect();
                results.setText(report.length() > 24_000 ? report.substring(0, 24_000)
                        + "\n[Display shortened. Export to see the entire report.]" : report);
                buttons();
            });
        }, "notify-everything-worker").start();
    }

    private void confirmExport() {
        new AlertDialog.Builder(this).setTitle("Export private diagnostic information?")
            .setMessage("Reports can contain app names, account identifiers, channel IDs and custom sound URIs. "
                + "They are not uploaded by this app. Choose a trusted local destination and review before sharing.")
            .setNegativeButton("Cancel", null).setPositiveButton("Choose file", (d, w) -> {
                exportSnapshot = report;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.setType("text/plain");
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.putExtra(Intent.EXTRA_TITLE, "notify-everything-report.txt");
                startActivityForResult(intent, REQUEST_EXPORT);
            }).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_EXPORT) return;
        String snapshot = exportSnapshot;
        exportSnapshot = null;
        if (result != RESULT_OK || data == null || data.getData() == null || snapshot == null) return;
        android.net.Uri destination = data.getData();
        new Thread(() -> {
            try (OutputStream stream = getContentResolver().openOutputStream(destination, "wt")) {
                if (stream == null) throw new IOException("No output stream");
                stream.write(snapshot.getBytes(StandardCharsets.UTF_8));
                main.post(() -> { if (!isDestroyed()) Toast.makeText(this, "Report saved", Toast.LENGTH_SHORT).show(); });
            } catch (Exception e) {
                main.post(() -> { if (!isDestroyed()) status.setText("Report export failed: " + e.getClass().getSimpleName()); });
            }
        }, "notification-report-export").start();
    }

    @Override protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permission);
        Shizuku.removeBinderDeadListener(shizukuDead);
        main.removeCallbacks(bindTimeout);
        // Do not kill an in-flight write batch. Shizuku daemon=false handles client death.
        if (!busy) disconnect();
        report = "";
        exportSnapshot = null;
        super.onDestroy();
    }
}
