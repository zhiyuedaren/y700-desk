package com.y700.desk;

import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/** 轻量 root shell 调用（KernelSU su），后台线程调用，带超时防卡死。 */
final class RootExec {
    static class Result {
        boolean ok;
        String out = "";
    }

    static Result run(String cmd, long timeoutMs) {
        Result r = new Result();
        Process p = null;
        StringBuilder sb = new StringBuilder();
        final boolean[] done = {false};
        Thread reader = null;
        try {
            ProcessBuilder pb;
            try {
                pb = new ProcessBuilder("/system/bin/su", "-c", cmd);
                pb.redirectErrorStream(true);
                p = pb.start();
            } catch (Throwable first) {
                pb = new ProcessBuilder("su", "-c", cmd);
                pb.redirectErrorStream(true);
                p = pb.start();
            }
            final Process fp = p;
            reader = new Thread(new Runnable() {
                @Override public void run() {
                    BufferedReader br = null;
                    try {
                        br = new BufferedReader(new InputStreamReader(fp.getInputStream(), "UTF-8"));
                        String line;
                        while (!done[0] && (line = br.readLine()) != null) {
                            synchronized (sb) {
                                if (sb.length() < 32768) sb.append(line).append('\n');
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try { if (br != null) br.close(); } catch (Throwable ignored) { }
                    }
                }
            }, "root-read");
            reader.setDaemon(true);
            reader.start();

            boolean exited = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!exited) {
                p.destroyForcibly();
                r.out = "TIMEOUT";
                return r;
            }
            long deadline = SystemClock.uptimeMillis() + 300;
            try { reader.join(300); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            done[0] = true;
            r.ok = (p.exitValue() == 0);
            synchronized (sb) { r.out = sb.toString().trim(); }
            return r;
        } catch (Throwable t) {
            done[0] = true;
            r.out = t.toString();
            return r;
        } finally {
            done[0] = true;
            if (p != null) {
                try { p.getInputStream().close(); } catch (Throwable ignored) { }
                try { p.getErrorStream().close(); } catch (Throwable ignored) { }
                try { p.getOutputStream().close(); } catch (Throwable ignored) { }
            }
        }
    }
}
