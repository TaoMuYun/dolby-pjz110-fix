package org.lunaris.dolby.fix;

import java.lang.reflect.Method;

/**
 * 让主页的音效场景轮播跟上当前音效，并且不会自己把音效改掉。
 *
 * 原来的轮播（ProfileCarousel）有两个问题：
 * 1. 只在第一次显示时按当前音效定位，之后音效被别处改了（按应用切换音效等）它不动，继续显示旧的那页；
 * 2. 它在可上下滚动的列表里，滚出屏幕再滚回来会重建：页码从保存的状态里恢复成旧的那页，
 *    而它记的“上一页”却按当前音效重新算。两者一不同，它就当成用户换了页，把旧的那页写回去，还震一下。
 *    结果就是“上下滑一下，音效变回动态”。
 *
 * 由改过的 ProfileCarousel 在每次重组时调用（在它判断“换页”的 LaunchedEffect 之前）：
 * 轮播没在滚动、又不在当前音效那一页时，把它挪到那一页，并把“上一页”设成同一页，
 * 这样不会被当成用户换了音效。用户自己划动时（滚动中）不插手；划完后音效已随之改成那一页，两者一致。
 */
public final class CarouselSync {
    private CarouselSync() {}

    public static void sync(Object pagerState, int target, Object lastPage) {
        try {
            if (target < 0) return;
            Class<?> pc = pagerState.getClass();
            if ((Boolean) pc.getMethod("isScrollInProgress").invoke(pagerState)) return;
            int current = (Integer) pc.getMethod("getCurrentPage").invoke(pagerState);
            Method set = lastPage.getClass().getMethod("setIntValue", int.class);
            set.setAccessible(true);
            if (current == target) {
                set.invoke(lastPage, target);
                return;
            }
            try {
                pc.getMethod("requestScrollToPage", int.class, float.class).invoke(pagerState, target, 0f);
            } catch (Throwable ignored) {
            }
            // 挪不过去（或要到下一帧才生效）时，“上一页”跟着轮播实际所在的页，至少不会把它当成换页写回去
            current = (Integer) pc.getMethod("getCurrentPage").invoke(pagerState);
            set.invoke(lastPage, current);
        } catch (Throwable ignored) {
        }
    }
}
