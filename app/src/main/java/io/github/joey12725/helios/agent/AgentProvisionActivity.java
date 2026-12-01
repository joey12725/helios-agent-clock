package io.github.joey12725.helios.agent;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.widget.Toast;
import io.github.joey12725.helios.agent.call.AgentCallConfig;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Agent Call provisioning over ADB without ever putting the token on a command line:
 * <pre>
 * adb push agent-call.json /sdcard/Android/data/io.github.joey12725.helios.agent/files/agent-call.json
 * adb shell am start -n io.github.joey12725.helios.agent/io.github.joey12725.helios.agent.AgentProvisionActivity
 * </pre>
 * The file is validated (AgentCallProvisioning), stored in SharedPreferences "agent", and deleted whatever the outcome.
 * Declared only in the debug manifest, exported but guarded by android.permission.DUMP, which the adb shell holds and
 * ordinary apps cannot get, so no other app on the clock can trigger an import. The hidden menu ("Agent call setup")
 * runs the same import by hand.
 */
public final class AgentProvisionActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String result = importFromFile(this);
        Toast.makeText(this, result, Toast.LENGTH_LONG).show();
        android.util.Log.i("AgentProvision", result.replace('\n', ' '));
        finish();
    }

    /** Imports agent-call.json from the app's external files dir; returns a token-free, user-facing outcome. */
    public static String importFromFile(Context context) {
        File dir = context.getExternalFilesDir(null);
        File f = dir == null ? null : new File(dir, AgentCallProvisioning.FILE_NAME);
        if (f == null || !f.isFile()) return "No " + AgentCallProvisioning.FILE_NAME + " found in " + (dir == null ? "external files dir" : dir.getAbsolutePath());
        try {
            if (f.length() > AgentCallProvisioning.MAX_BYTES) return "Import failed: file too large";
            String json;
            try (InputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                json = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
            AgentCallConfig c = AgentCallProvisioning.apply(AgentCallConfig.load(context), json);
            c.save(context);
            return "Call config imported.\n" + AgentCallProvisioning.describe(c);
        } catch (IllegalArgumentException e) {
            return "Import failed: " + e.getMessage();
        } catch (Exception e) {
            return "Import failed: " + e.getClass().getSimpleName();
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete(); // the token must not linger on shared storage
        }
    }
}
