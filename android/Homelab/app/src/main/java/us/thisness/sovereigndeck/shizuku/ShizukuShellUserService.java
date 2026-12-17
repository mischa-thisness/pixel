package us.thisness.sovereigndeck.shizuku;

import android.os.Process;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Shizuku UserService executing inside UID 2000 (shell) for zero-root privileged operations.
 * Invoked exclusively by ShizukuManager using strict command allowlists.
 */
public class ShizukuShellUserService extends IShizukuShellService.Stub {
    private static final int MAX_OUTPUT_BYTES = 131_072;

    public ShizukuShellUserService() {
    }

    @Override
    public int getUid() {
        return Process.myUid();
    }

    @Override
    public String exec(String[] cmd, int timeoutSec) {
        JSONObject out = new JSONObject();
        try {
            if (cmd == null || cmd.length == 0) {
                out.put("ok", false);
                out.put("error", "empty_command");
                return out.toString();
            }
            int boundedTimeout = Math.max(2, Math.min(timeoutSec, 90));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            java.lang.Process p = pb.start();

            ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
            ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();

            Thread tOut = new Thread(() -> drainBounded(p.getInputStream(), stdoutBuf, MAX_OUTPUT_BYTES));
            Thread tErr = new Thread(() -> drainBounded(p.getErrorStream(), stderrBuf, MAX_OUTPUT_BYTES));
            tOut.start();
            tErr.start();

            boolean finished = p.waitFor(boundedTimeout, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                tOut.join(500);
                tErr.join(500);
                out.put("ok", false);
                out.put("error", "timeout_" + boundedTimeout + "s");
                out.put("uid", Process.myUid());
                out.put("stdout", stdoutBuf.toString(StandardCharsets.UTF_8.name()));
                out.put("stderr", stderrBuf.toString(StandardCharsets.UTF_8.name()));
                return out.toString();
            }

            tOut.join(1000);
            tErr.join(1000);
            int code = p.exitValue();
            out.put("ok", code == 0);
            out.put("exit_code", code);
            out.put("uid", Process.myUid());
            out.put("stdout", stdoutBuf.toString(StandardCharsets.UTF_8.name()).trim());
            out.put("stderr", stderrBuf.toString(StandardCharsets.UTF_8.name()).trim());
        } catch (Exception e) {
            try {
                out.put("ok", false);
                out.put("uid", Process.myUid());
                out.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (Exception ignored) {}
        }
        return out.toString();
    }

    @Override
    public void destroy() {
        System.exit(0);
    }

    private static void drainBounded(InputStream in, ByteArrayOutputStream out, int maxBytes) {
        if (in == null) return;
        byte[] buf = new byte[4096];
        int total = 0;
        try {
            int n;
            while ((n = in.read(buf)) >= 0) {
                int toWrite = Math.min(n, Math.max(0, maxBytes - total));
                if (toWrite > 0) {
                    out.write(buf, 0, toWrite);
                    total += toWrite;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }
}
