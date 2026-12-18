package ai.codexia;

import android.app.Notification;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Android 17（API 37+）工作岛三栏指标仪表盘（Notification.MetricStyle）反射封装：
 * - 第 1 栏：状态（精炼动作文案，去除冗余进度数字）
 * - 第 2 栏：进度（清单 done/total 或阶段态文案）
 * - 第 3 栏：用时（进行态挂 Android 17 原生 TimeDifference.forStopwatch 实时秒表；完成态展示总用时）
 *
 * 兼容 compileSdk 35 构建，且在非 API 37 或反射不可用时返回 false，由 WorkIsland 无缝回落至 ProgressStyle。
 */
final class WorkIslandMetricApi {
    private static final Pattern TRAILING_PROG_RE = Pattern.compile("\\s*\\d+\\s*/\\s*\\d+\\s*$");
    private static final Pattern DURATION_PREFIX_RE = Pattern.compile("^(?:用时|耗时|Took|Elapsed)[:：\\s]*", Pattern.CASE_INSENSITIVE);

    private static final Class<?> CLS_METRIC_STYLE;
    private static final Constructor<?> CTOR_METRIC_STYLE;
    private static final Method M_ADD_METRIC;
    private static final Constructor<?> CTOR_METRIC;
    private static final Constructor<?> CTOR_FIXED_TEXT;
    private static final Method M_STOPWATCH_LONG;
    private static final Method M_STOPWATCH_INSTANT;
    private static final int FORMAT_CHRONOMETER;

    static {
        Class<?> cStyle = null;
        Constructor<?> ctStyle = null, ctMetric = null, ctFixed = null;
        Method mAdd = null, mSwLong = null, mSwInstant = null;
        int fmtChrono = 1;
        if (Build.VERSION.SDK_INT >= 37) {
            try {
                cStyle = Class.forName("android.app.Notification$MetricStyle");
                Class<?> cMetric = Class.forName("android.app.Notification$Metric");
                Class<?> cVal = Class.forName("android.app.Notification$Metric$MetricValue");
                ctStyle = cStyle.getConstructor();
                mAdd = cStyle.getMethod("addMetric", cMetric);
                ctMetric = findMetricCtor(cMetric, cVal);
                ctFixed = findFixedTextCtor();
                try {
                    Class<?> cTd = Class.forName("android.app.Notification$Metric$TimeDifference");
                    try { fmtChrono = cTd.getField("FORMAT_CHRONOMETER").getInt(null); }
                    catch (Throwable ignored) {
                        try { fmtChrono = cTd.getField("FORMAT_ADAPTIVE").getInt(null); }
                        catch (Throwable ignored2) { fmtChrono = 1; }
                    }
                    try { mSwLong = cTd.getMethod("forStopwatch", long.class, int.class); } catch (Throwable ignored) {}
                    try { mSwInstant = cTd.getMethod("forStopwatch", Instant.class, int.class); } catch (Throwable ignored) {}
                } catch (Throwable ignored) { /* 无 TimeDifference 时第 3 栏回退 FixedText */ }
            } catch (Throwable t) {
                Log.w(WorkIsland.TAG, "MetricStyle reflect init failed: " + t.getMessage());
                cStyle = null; ctStyle = null; mAdd = null; ctMetric = null; ctFixed = null;
            }
        }
        CLS_METRIC_STYLE = cStyle;
        CTOR_METRIC_STYLE = ctStyle;
        M_ADD_METRIC = mAdd;
        CTOR_METRIC = ctMetric;
        CTOR_FIXED_TEXT = ctFixed;
        M_STOPWATCH_LONG = mSwLong;
        M_STOPWATCH_INSTANT = mSwInstant;
        FORMAT_CHRONOMETER = fmtChrono;
    }

    private WorkIslandMetricApi() {}

    private static Constructor<?> findMetricCtor(Class<?> cMetric, Class<?> cVal) {
        try { return cMetric.getConstructor(cVal, CharSequence.class); } catch (Throwable ignored) {}
        try { return cMetric.getConstructor(cVal, String.class); } catch (Throwable ignored) {}
        return null;
    }

    private static Constructor<?> findFixedTextCtor() {
        for (String name : new String[] {
            "android.app.Notification$Metric$FixedText",
            "android.app.Notification$Metric$FixedString"
        }) {
            try {
                Class<?> c = Class.forName(name);
                try { return c.getConstructor(CharSequence.class); } catch (Throwable ignored) {}
                try { return c.getConstructor(String.class); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }
        return null;
    }

    static boolean isAvailable() {
        return Build.VERSION.SDK_INT >= 37
            && CLS_METRIC_STYLE != null
            && CTOR_METRIC_STYLE != null
            && M_ADD_METRIC != null
            && CTOR_METRIC != null
            && CTOR_FIXED_TEXT != null;
    }

    /** 纯 JVM 可测：决定是否启用 Android 17 三栏仪表盘。 */
    static boolean shouldUseMetricStyle(int sdk, boolean available, String styleMode) {
        return sdk >= 37 && available && !"progress".equals(styleMode);
    }

    /** 纯 JVM 可测：将 wall-clock 起始毫秒安全换算为 elapsedRealtime 毫秒基准。 */
    static long wallToElapsedStart(long wallSinceMs, long wallNowMs, long elapsedNowMs) {
        if (wallSinceMs <= 0L) return Math.max(0L, elapsedNowMs);
        long elapsedDelta = Math.max(0L, wallNowMs - wallSinceMs);
        return Math.max(0L, elapsedNowMs - elapsedDelta);
    }

    /**
     * 纯 JVM 可测：生成三栏指标文本 { 状态值, 进度值, 静态用时回退值 }。
     * 严格控制在紧凑视觉长度内，并从状态值剥离尾部重复进度数字（如 "读文件 2/3" → "读文件"）。
     */
    static String[] buildThreeColumnValues(String title, String text, String state, boolean done, int todoDone, int todoTotal) {
        String st = state == null ? "" : state;
        String rawTitle = title == null ? "" : title.trim();
        String cleanStage = TRAILING_PROG_RE.matcher(rawTitle).replaceFirst("").trim();
        if (cleanStage.isEmpty()) {
            cleanStage = done ? ("error".equals(st) ? "出错了" : "任务完成") : ("waiting".equals(st) ? "等你确认" : "处理中");
        }
        String stageVal = clipShort(cleanStage, 8);

        String progressVal;
        if (todoTotal > 0) {
            int clamped = done ? todoTotal : Math.max(0, Math.min(todoDone, todoTotal));
            progressVal = clamped + "/" + todoTotal;
        } else if (done) {
            progressVal = "error".equals(st) ? "异常" : "已完成";
        } else if ("waiting".equals(st)) {
            progressVal = "待确认";
        } else {
            progressVal = "进行中";
        }

        String durVal = extractDurationLabel(text, done);
        return new String[] { stageVal, progressVal, durVal };
    }

    static String extractDurationLabel(String text, boolean done) {
        if (text != null && !text.trim().isEmpty()) {
            String[] parts = text.split("[·•]");
            for (String p : parts) {
                String t = p.trim();
                if (t.isEmpty()) continue;
                Matcher m = DURATION_PREFIX_RE.matcher(t);
                if (m.find()) {
                    String rest = t.substring(m.end()).trim();
                    if (!rest.isEmpty()) return clipShort(rest, 10);
                }
            }
        }
        return done ? "已完成" : "00:00";
    }

    static String clipShort(String s, int maxChars) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() <= maxChars) return t;
        return maxChars <= 1 ? t.substring(0, 1) : (t.substring(0, maxChars - 1) + "…");
    }

    static boolean applyMetricStyle(Notification.Builder b, String title, String text, long since,
                                    boolean done, String state, int todoDone, int todoTotal) {
        if (!isAvailable() || b == null) return false;
        try {
            String[] cols = buildThreeColumnValues(title, text, state, done, todoDone, todoTotal);
            Object style = CTOR_METRIC_STYLE.newInstance();
            Object mStage = CTOR_METRIC.newInstance(CTOR_FIXED_TEXT.newInstance(cols[0]), clipShort(Tr.t("状态"), 10));
            Object mProg = CTOR_METRIC.newInstance(CTOR_FIXED_TEXT.newInstance(cols[1]), clipShort(Tr.t("进度"), 10));
            Object timeVal = (!done && since > 0L) ? createStopwatchValue(since) : null;
            if (timeVal == null) timeVal = CTOR_FIXED_TEXT.newInstance(cols[2]);
            Object mTime = CTOR_METRIC.newInstance(timeVal, clipShort(Tr.t("用时"), 10));

            M_ADD_METRIC.invoke(style, mStage);
            M_ADD_METRIC.invoke(style, mProg);
            M_ADD_METRIC.invoke(style, mTime);
            b.setStyle((Notification.Style) style);
            return true;
        } catch (Throwable t) {
            Log.w(WorkIsland.TAG, "applyMetricStyle failed, fallback to ProgressStyle: " + t.getMessage());
            return false;
        }
    }

    private static Object createStopwatchValue(long wallSinceMs) {
        if (M_STOPWATCH_LONG != null) {
            try {
                long base = wallToElapsedStart(wallSinceMs, System.currentTimeMillis(), SystemClock.elapsedRealtime());
                Object v = M_STOPWATCH_LONG.invoke(null, base, FORMAT_CHRONOMETER);
                if (v != null) return v;
            } catch (Throwable ignored) {}
        }
        if (M_STOPWATCH_INSTANT != null) {
            try {
                Object v = M_STOPWATCH_INSTANT.invoke(null, Instant.ofEpochMilli(wallSinceMs), FORMAT_CHRONOMETER);
                if (v != null) return v;
            } catch (Throwable ignored) {}
        }
        return null;
    }
}
