package ai.codexia.ui.shell;

import android.view.View;
import android.view.ViewGroup;

import ai.codexia.ui.chat.contract.BlockHostCallbacks;
import ai.codexia.ui.model.ChatState;
import ai.codexia.ui.model.ImageBlock;
import ai.codexia.ui.model.MathBlock;
import ai.codexia.ui.model.UiBlock;
import ai.codexia.ui.widgets.BlockShellFrame;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 正式包内置的本地手动压测辅助统计器与回调桩（供 NativePerfBench / ChaosConsoleUi 使用，启动不运行、严禁含业务写操作）。
 */
final class NativePerfBenchFixtures {
    private NativePerfBenchFixtures() {}

    static ChatState stateOf(long seq, List<UiBlock> blocks, boolean streaming, Set<String> expandedTools) {
        return new ChatState(
            1L, "bench-session", "Bench", "/ws", 1,
            blocks, List.of(), Map.of(),
            "0:0", false, false, false,
            streaming, true, "",
            expandedTools == null ? Collections.emptySet() : expandedTools,
            seq, 0L, 0
        );
    }

    static int countViews(View root) {
        if (root == null) return 0;
        int total = 1;
        if (root instanceof ViewGroup vg) {
            for (int i = 0, n = vg.getChildCount(); i < n; i++) {
                total += countViews(vg.getChildAt(i));
            }
        }
        return total;
    }

    static int countTrippedFallbacks(View root) {
        if (root == null) return 0;
        int tripped = (root instanceof BlockShellFrame bsf && bsf.isTripped()) ? 1 : 0;
        if (root instanceof ViewGroup vg) {
            for (int i = 0, n = vg.getChildCount(); i < n; i++) {
                tripped += countTrippedFallbacks(vg.getChildAt(i));
            }
        }
        return tripped;
    }

    static BlockHostCallbacks makeCallbacks(Set<String> expandedGroups) {
        Set<String> expandedSteps = new HashSet<>();
        return new BlockHostCallbacks() {
            @Override public void onCopyText(String text, String label) {}
            @Override public void onLinkClick(String url) {}
            @Override public void onImageClick(ImageBlock block) {}
            @Override public void onMathCardClick(MathBlock block) {}
            @Override public void onToggleToolGroup(String blockId) {}
            @Override public void onLongPressMessage(String msgId) {}
            @Override public boolean isToolGroupExpanded(String blockId) { return expandedGroups.contains(blockId); }
            @Override public int getCodeScrollX(String blockId) { return 0; }
            @Override public void saveCodeScrollX(String blockId, int scrollX) {}
            @Override public boolean isToolStepExpanded(String entryId) { return expandedSteps.contains(entryId); }
            @Override public void setToolStepExpanded(String entryId, boolean expanded) {
                if (expanded) expandedSteps.add(entryId); else expandedSteps.remove(entryId);
            }
        };
    }
}
