package org.lunaris.dolby.fix;

import java.util.*;

/**
 * 检查 AppProfileSource.choose（“按应用切换音效”按哪个应用来切）。
 * 用法：python tests/run_java.py
 */
public class AppProfileSourceTest {
    static int ok, bad;

    static void eq(String what, Object got, Object want) {
        if (Objects.equals(got, want)) ok++;
        else { bad++; System.out.println("不对  " + what + "：得到 " + got + "，应为 " + want); }
    }

    public static void main(String[] a) {
        Set<String> assigned = new HashSet<>(Arrays.asList("netease", "game"));
        java.util.function.Predicate<String> has = assigned::contains;

        // issue #1：网易云设成“音乐”，切到后台继续放，前台是桌面
        eq("后台在放、前台没设过：按正在放的应用", AppProfileSource.choose("launcher", List.of("netease"), has), "netease");
        eq("前台就是在放的应用", AppProfileSource.choose("netease", List.of("netease"), has), "netease");
        eq("前台设过音效：前台优先（正在玩的游戏）", AppProfileSource.choose("game", List.of("netease"), has), "game");
        eq("前台设过但没在放：仍按前台（打开就切）", AppProfileSource.choose("game", List.of(), has), "game");
        eq("什么都没在放、前台没设过：没选出（交给 settle）", AppProfileSource.choose("launcher", List.of(), has), null);
        eq("不知道前台、什么都没放：不动", AppProfileSource.choose(null, List.of(), has), null);
        eq("在放的是没设过的应用：按它（照原来退回默认）", AppProfileSource.choose("launcher", List.of("video"), has), "video");
        eq("几个在放：优先设过音效的", AppProfileSource.choose("launcher", List.of("video", "netease"), has), "netease");
        eq("几个在放都没设过：按最近活跃的", AppProfileSource.choose("launcher", List.of("video", "podcast"), has), "video");

        eq("同一个应用、设置改了：要重新套用", AppProfileSource.settingChanged("netease", -1, "netease", 2), true);
        eq("同一个应用、设置没变：不动", AppProfileSource.settingChanged("netease", 2, "netease", 2), false);
        eq("换了应用：交给原逻辑", AppProfileSource.settingChanged("video", -1, "netease", 2), false);
        eq("第一次：交给原逻辑", AppProfileSource.settingChanged(null, Integer.MIN_VALUE, "netease", 2), false);

        long g = AppProfileSource.IDLE_MS;
        eq("选中了应用：照用", AppProfileSource.settle("netease", "self", 50_000, 49_000), "netease");
        eq("刚停（切歌、缓冲）：先不动", AppProfileSource.settle(null, "self", 50_000, 50_000 - g + 1), null);
        eq("停够了：交一个没设过的名字，恢复开启前的音效", AppProfileSource.settle(null, "self", 50_000, 50_000 - g), "self");
        eq("开启后从没放过：直接按没设过处理", AppProfileSource.settle(null, "self", 50_000, 0), "self");

        System.out.println("按应用切换：通过 " + ok + "，失败 " + bad);
        if (bad != 0) System.exit(1);
    }
}
