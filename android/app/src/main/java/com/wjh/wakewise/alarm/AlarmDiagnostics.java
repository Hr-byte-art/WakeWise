package com.wjh.wakewise.alarm;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** 闹钟漏响排查用的短期诊断记录；写入失败不得影响闹钟主链路。 */
public final class AlarmDiagnostics {

    private static final String TAG = "WakeWiseAlarm";
    private static final String FILE_NAME = "alarm-diagnostics.log";
    private static final String PREVIOUS_FILE_NAME = "alarm-diagnostics.log.1";
    private static final long MAX_FILE_BYTES = 64 * 1024;
    private static final int MAX_FIELD_LENGTH = 512;

    private AlarmDiagnostics() {
    }

    public static void record(Context context, String stage, String planId, String alarmId,
                              long scheduledAtMillis, long actualAtMillis,
                              String result, String detail) {
        try {
            String line = "at=" + Instant.now()
                    + " epoch=" + System.currentTimeMillis()
                    + " elapsed=" + android.os.SystemClock.elapsedRealtime()
                    + " stage=" + field(stage)
                    + " plan=" + field(planId)
                    + " alarm=" + field(alarmId)
                    + " scheduled=" + scheduledAtMillis
                    + " actual=" + actualAtMillis
                    + " result=" + field(result)
                    + " detail=" + field(detail)
                    + '\n';
            Log.i(TAG, line.trim());
            if (context == null) {
                return;
            }
            synchronized (AlarmDiagnostics.class) {
                File file = new File(context.getFilesDir(), FILE_NAME);
                byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                if (file.length() + bytes.length > MAX_FILE_BYTES) {
                    File previous = new File(context.getFilesDir(), PREVIOUS_FILE_NAME);
                    if (previous.exists() && !previous.delete()) {
                        Log.w(TAG, "diagnostic rotation could not delete previous file");
                    }
                    if (file.exists() && !file.renameTo(previous)) {
                        Log.w(TAG, "diagnostic rotation could not rename current file");
                    }
                }
                try (FileOutputStream output = new FileOutputStream(file, true)) {
                    output.write(bytes);
                    output.flush();
                }
            }
        } catch (Throwable error) {
            // 诊断记录不可用时不得改变闹钟行为。
            try {
                Log.w(TAG, "diagnostic write failed: " + error.getClass().getSimpleName());
            } catch (Throwable ignored) {
                // 连 Logcat 不可用时也不影响闹钟主链路。
            }
        }
    }

    public static String exceptionSummary(Throwable error) {
        if (error == null) {
            return "";
        }
        String message = error.getMessage();
        return error.getClass().getSimpleName() + (message == null ? "" : ":" + message);
    }

    private static String field(String value) {
        if (value == null || value.isEmpty()) {
            return "-";
        }
        String normalized = value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
        return normalized.length() <= MAX_FIELD_LENGTH
                ? normalized : normalized.substring(0, MAX_FIELD_LENGTH);
    }
}
