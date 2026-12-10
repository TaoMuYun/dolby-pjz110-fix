package org.lunaris.dolby.fix;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * “按应用切换音效”（AppProfileMonitorService，每 2 秒查一次）决定该按哪个应用来切。
 *
 * 原来只看前台应用：网易云设成“音乐”，一切到后台，前台换成桌面等没设过的应用，就退回默认（动态）。
 * 原来还只看最近 1 秒的前台事件，而 2 秒才查一次，所以约一半的切换根本没看到。
 *
 * 现在（由改过的 checkForegroundApp 在拿到前台应用后调用 pick）：
 * 1. 前台应用设过音效 → 用前台应用（用户正在看的、明确设过的优先）
 * 2. 否则有应用在播放 → 用正在播放的应用（优先其中设过音效的）；没设过的就照原来退回默认
 * 3. 都没有（没在放声音，前台也没设过）→ 先保持 10 秒（切歌、缓冲的空档不来回跳），
 *    之后恢复成开启前的音效：退出或停止播放就回到默认，切到后台但还在放则不受影响
 *
 * “正在播放”取自系统的媒体会话（MediaSession），要 App 的通知使用权（按应用切换音效本来就要开）。
 * 拿不到（没开通知使用权）时原样返回前台应用，和原来完全一样。
 *
 * 原逻辑只在“选中的应用变了”时才切换。选中的还是同一个、但它的音效设置改了（例如边放边给它设音效），
 * 原来要等换了应用才生效；现在发现设置变了，就清掉原逻辑记的“上一个应用”，让它这一轮重新套用。
 *
 * 停止播放时回到的音效改由主页的“默认音效”决定（DefaultProfileRow），App 重启、更新后也不变。
 * 原来服务每次启动都把当时的音效当成“开启前的音效”，若当时正套着某个应用的音效就会记错，之后一直“恢复”成它。
 *
 * 关掉再打开“按应用切换音效”时（原逻辑会先恢复成开启前的音效），也清掉记录，开启后立刻按当前在放的应用重新套用。
 *
 * 调试：adb shell setprop log.tag.AppProfileSource DEBUG
 */
public final class AppProfileSource {
    private static final String LISTENER = "org.lunaris.dolby.service.DolbyNotificationListener";

    private static final String TAG = "AppProfileSource";
    private static String lastForeground;
    private static long lastQueryMs;
    private static String lastChosen;
    private static int lastChosenProfile = Integer.MIN_VALUE;
    private static long lastActiveMs;
    private static boolean defaultTime;
    private static java.lang.ref.WeakReference<Context> service;
    /** 用户自己选的默认音效（没有应用音效在起作用时选的），存在这里，App 重启、更新后也还在。 */
    static final String DEFAULT_KEY = "fix_default_profile";
    static final long IDLE_MS = 10_000L;

    private AppProfileSource() {}

    /** 由改过的 AppProfileMonitorService.checkForegroundApp 调用；foreground 是原来查到的前台应用（可能为 null）。 */
    public static String pick(Context c, String foreground) {
        try {
            String fg = latestForeground(c);
            if (fg == null) fg = foreground;
            if (fg != null) lastForeground = fg;
            List<String> playing = playingPackages(c);
            if (playing == null) return foreground;   // 没有通知使用权：保持原来的行为
            SharedPreferences profiles = c.getSharedPreferences("app_profiles", Context.MODE_PRIVATE);
            String chosen = choose(lastForeground, playing, p -> profiles.getInt(p, -1) >= 0);
            if (chosen != null) {
                int profile = profiles.getInt(chosen, -1);
                if (settingChanged(lastChosen, lastChosenProfile, chosen, profile)) forgetLastPackage(c);
                lastChosen = chosen;
                lastChosenProfile = profile;
                lastActiveMs = SystemClock.elapsedRealtime();
            } else {
                lastChosen = null;
                lastChosenProfile = Integer.MIN_VALUE;
            }
            String result = settle(chosen, c.getPackageName(), SystemClock.elapsedRealtime(), lastActiveMs);
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "foreground=" + lastForeground + " playing=" + playing + " -> " + result);
            }
            service = new java.lang.ref.WeakReference<>(c);
            // 没有应用音效在起作用（停够了，或在放的应用没设过）：此时音效应是默认音效
            defaultTime = result != null && profiles.getInt(result, -1) < 0;
            return result;
        } catch (Throwable t) {
            return foreground;
        }
    }

    /**
     * 没选出应用（什么都没在放、前台也没设过）时：先等 IDLE_MS，免得切歌、缓冲的空档里来回跳；
     * 等够了就交给原逻辑一个没设过音效的固定名字（App 自己的包名），原逻辑会恢复成开启前的音效。
     * 用固定名字而不是前台应用：原逻辑记住它后，之后换前台应用也不会再恢复，空闲时手动换的音效能保持住；
     * 下次再放时选中的应用变了，会重新套用。
     */
    static String settle(String chosen, String self, long now, long lastActiveMs) {
        if (chosen != null) return chosen;
        if (lastActiveMs > 0 && now - lastActiveMs < IDLE_MS) return null;
        return self;
    }

    /** 决定规则（不碰安卓，电脑上可测）。 */
    static String choose(String foreground, List<String> playing, Predicate<String> assigned) {
        if (foreground != null && assigned.test(foreground)) return foreground;
        if (!playing.isEmpty()) {
            for (String p : playing) if (assigned.test(p)) return p;
            return playing.get(0);
        }
        return null;
    }

    /**
     * 由改过的 startMonitoring 在真正开启时调用。关掉“按应用切换音效”时原逻辑会恢复成开启前的音效；
     * 再打开时它还记着上一个应用，正在放的又是同一个，就不会再切过去，一直停在默认。这里清掉记录，开启后立刻重新套用。
     */
    public static void onMonitoringStart(Object service) {
        forgetLastPackage(service);
        defaultTime = false;
        // 原逻辑在服务每次启动时把“当时的音效”当成开启前的音效；若当时正套着某个应用的音效（例如 App 更新、重启时
        // Salt 正在放），之后停止播放就会一直“恢复”成那个应用的音效。有记下的默认音效就用它
        try {
            SharedPreferences prefs = ((Context) service).getSharedPreferences("dolby_prefs", Context.MODE_PRIVATE);
            int saved = prefs.getInt(DEFAULT_KEY, -1);
            if (saved >= 0) setOriginal(service, prefs, saved);
        } catch (Throwable ignored) {
        }
        lastChosen = null;
        lastChosenProfile = Integer.MIN_VALUE;
    }

    /** 默认音效：设过就用设的；没设过用原逻辑记的开启前的音效；都没有用当前音效。 */
    public static int defaultProfile(Context c) {
        SharedPreferences prefs = c.getSharedPreferences("dolby_prefs", Context.MODE_PRIVATE);
        int v = prefs.getInt(DEFAULT_KEY, -1);
        if (v < 0) v = prefs.getInt("app_profile_original_profile", -1);
        if (v < 0) {
            try {
                v = Integer.parseInt(prefs.getString("dolby_profile", "0").trim());
            } catch (Throwable t) {
                v = 0;
            }
        }
        return Math.max(v, 0);
    }

    /** 主页“默认音效”选了新值：存下来；监视服务在跑而且现在没有应用音效在起作用，就让它下一轮切过去。 */
    public static void setDefault(Context c, int profile) {
        SharedPreferences prefs = c.getSharedPreferences("dolby_prefs", Context.MODE_PRIVATE);
        Context s = service != null ? service.get() : null;
        if (s != null) {
            setOriginal(s, prefs, profile);
            if (defaultTime) forgetLastPackage(s);
        } else {
            prefs.edit().putInt(DEFAULT_KEY, profile).apply();
        }
    }

    /** 改原逻辑记的“开启前的音效”（字段和它存的那一项），同时存成我们自己的默认。 */
    private static void setOriginal(Object service, SharedPreferences prefs, int profile) {
        try {
            Field f = service.getClass().getDeclaredField("originalProfile");
            f.setAccessible(true);
            f.setInt(service, profile);
            Field h = service.getClass().getDeclaredField("hasOriginalProfile");
            h.setAccessible(true);
            h.setBoolean(service, true);
        } catch (Throwable ignored) {
        }
        prefs.edit().putInt("app_profile_original_profile", profile).putInt(DEFAULT_KEY, profile).apply();
    }

    /** 选中的还是同一个应用，但它的音效设置和上一轮不同。 */
    static boolean settingChanged(String prevChosen, int prevProfile, String chosen, int profile) {
        return chosen.equals(prevChosen) && prevProfile != profile;
    }

    /** 清掉 AppProfileMonitorService 记的上一个应用，让它这一轮按新设置重新切。 */
    private static void forgetLastPackage(Object service) {
        try {
            Field f = service.getClass().getDeclaredField("lastPackageName");
            f.setAccessible(true);
            ((java.util.concurrent.atomic.AtomicReference<?>) f.get(service)).set(null);
        } catch (Throwable ignored) {
        }
    }

    /** 自上次查询以来最后一个进入前台的应用（不漏事件）；没有新事件返回 null。 */
    private static String latestForeground(Context c) {
        UsageStatsManager usm = c.getSystemService(UsageStatsManager.class);
        if (usm == null) return null;
        long now = System.currentTimeMillis();
        long from = lastQueryMs > 0 && now - lastQueryMs < 60_000L ? lastQueryMs : now - 5_000L;
        lastQueryMs = now;
        UsageEvents ev = usm.queryEvents(from, now);
        if (ev == null) return null;
        UsageEvents.Event e = new UsageEvents.Event();
        String last = null;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) last = e.getPackageName();
        }
        return last;
    }

    /** 正在播放的应用（按系统给的优先级，最近活跃的在前）；没有权限返回 null。 */
    private static List<String> playingPackages(Context c) {
        MediaSessionManager msm = c.getSystemService(MediaSessionManager.class);
        if (msm == null) return null;
        List<MediaController> sessions;
        try {
            sessions = msm.getActiveSessions(new ComponentName(c, LISTENER));
        } catch (SecurityException e) {
            return null;
        }
        List<String> out = new ArrayList<>();
        if (sessions == null) return out;
        for (MediaController mc : sessions) {
            PlaybackState st = mc.getPlaybackState();
            if (st == null) continue;
            int s = st.getState();
            if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING
                    || s == PlaybackState.STATE_FAST_FORWARDING || s == PlaybackState.STATE_REWINDING) {
                String pkg = mc.getPackageName();
                if (pkg != null && !out.contains(pkg) && !pkg.equals(c.getPackageName())) out.add(pkg);
            }
        }
        return out;
    }
}
