package org.lunaris.dolby.fix;

import android.content.Context;
import android.content.res.Resources;
import androidx.compose.material.icons.Icons;
import androidx.compose.material.icons.filled.RestoreKt;
import androidx.compose.runtime.Composer;
import androidx.compose.runtime.MutableState;
import androidx.compose.runtime.SnapshotStateKt;
import androidx.compose.ui.platform.AndroidCompositionLocals_androidKt;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.lunaris.dolby.info.AudioInfo;
import org.lunaris.dolby.ui.components.ModernComponentsKt;

/**
 * 主页“按应用设置音效场景”卡片里的“默认音效”一行（在“显示提示”下面，开着自动切换时才显示）。
 * 没有应用音效在起作用时（停止播放、在放的应用没设过）回到这里选的音效。
 * 用原 App 自带的选择框（ModernSettingSelector），选项和主页轮播是同一组文字。
 */
public final class DefaultProfileRow {
    private static MutableState<Integer> state;
    private static Context last;

    private DefaultProfileRow() {}

    private static final Function1<Integer, Unit> CHANGE = v -> {
        Context c = last;
        if (c != null && v != null) {
            AppProfileSource.setDefault(c, v);
            if (state != null) state.setValue(v);
        }
        return Unit.INSTANCE;
    };

    /** 由改过的 AppProfileSettingsCard 在“显示提示”那一行后面调用，和它在同一列里。 */
    public static void content(Composer composer) {
        last = (Context) composer.consume(AndroidCompositionLocals_androidKt.getLocalContext());
        Resources r = last.getResources();
        String pkg = last.getPackageName();
        int entries = r.getIdentifier("dolby_profile_entries", "array", pkg);
        int values = r.getIdentifier("dolby_profile_values", "array", pkg);
        if (entries == 0 || values == 0) return;
        if (state == null) state = SnapshotStateKt.mutableStateOf$default(AppProfileSource.defaultProfile(last), null, 2, null);
        boolean zh = AudioInfo.zh();
        ModernComponentsKt.ModernSettingSelector(
                zh ? "默认音效" : "Default profile",
                state.getValue(), entries, values, CHANGE, null,
                RestoreKt.getRestore(Icons.INSTANCE.getDefault()), composer, 0, 32);
    }
}
