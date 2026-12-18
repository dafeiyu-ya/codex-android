package ai.codexia.ui.chat.core;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import ai.codexia.ui.theme.UiMotion;

/**
 * 海洋二次元输入框底部临时上拉预览控制器（方案 2a）：
 * - 仅在海洋样式开启、且列表已到底且末条消息贴近底边时生效；
 * - 手指继续上拉时平滑阻尼抬升列表（上限 52dp），松手后 220ms 柔和回弹复位，不固定占用底部空白。
 */
public final class ChatBottomPeekHelper implements RecyclerView.OnItemTouchListener {
    public static final float MAX_PEEK_DP = 52f;
    public static final long REBOUND_DURATION_MS = 220L;

    private final RecyclerView recyclerView;
    private final float maxPeekPx;
    private final float bottomBandPx;
    private final int touchSlop;

    private boolean enabled;
    private boolean peeking;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float downX, downY, peekOriginY;
    private float currentPeekPx;
    private ValueAnimator reboundAnim;

    public ChatBottomPeekHelper(RecyclerView recyclerView) {
        this.recyclerView = recyclerView;
        float density = recyclerView.getResources().getDisplayMetrics().density;
        this.maxPeekPx = MAX_PEEK_DP * density;
        this.bottomBandPx = (MAX_PEEK_DP + 28f) * density;
        this.touchSlop = ViewConfiguration.get(recyclerView.getContext()).getScaledTouchSlop();
    }

    /** 纯 JVM 可测阻尼上拉曲线：平滑趋近 maxPeekPx（52dp），非正值归零。 */
    public static float computeDampedPeekPx(float pullUpPx, float maxPeekPx) {
        if (!Float.isFinite(pullUpPx) || !Float.isFinite(maxPeekPx) || pullUpPx <= 0f || maxPeekPx <= 0f) {
            return 0f;
        }
        return (float) (maxPeekPx * (1.0 - Math.exp(-pullUpPx / (maxPeekPx * 1.15))));
    }

    /** 纯 JVM 可测触发判定：启用、已滑到底、末项落入底栏上方遮挡带，且竖向上拉超过 touchSlop。 */
    public static boolean shouldActivatePeek(
        boolean enabled, boolean canScrollDown, boolean nearBottomEdge,
        float dy, float dx, float touchSlop
    ) {
        if (!enabled || canScrollDown || !nearBottomEdge) return false;
        float pullUp = -dy;
        return pullUp > Math.max(0f, touchSlop) && pullUp > Math.abs(dx) * 1.15f;
    }

    public void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        if (!enabled) cancelAndReset();
    }

    public boolean isActive() {
        return peeking || currentPeekPx > 0.5f || (reboundAnim != null && reboundAnim.isRunning());
    }

    public void cancelAndReset() {
        peeking = false;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        cancelRebound();
        if (currentPeekPx != 0f) {
            currentPeekPx = 0f;
            if (recyclerView.getTranslationY() != 0f) recyclerView.setTranslationY(0f);
        }
    }

    public void destroy() {
        cancelAndReset();
    }

    @Override
    public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
        if (!enabled) return false;
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            activePointerId = e.getPointerId(0);
            downX = e.getX();
            downY = e.getY();
            peeking = false;
            return false;
        }
        if (act == MotionEvent.ACTION_MOVE) {
            int idx = findPointerIndex(e);
            if (idx < 0) return false;
            float x = e.getX(idx), y = e.getY(idx);
            if (shouldActivatePeek(enabled, rv.canScrollVertically(1), isLastChildNearBottom(rv),
                    y - downY, x - downX, touchSlop)) {
                cancelRebound();
                peeking = true;
                peekOriginY = y + currentPeekPx;
                applyPeek(computeDampedPeekPx(peekOriginY - y, maxPeekPx));
                if (rv.getParent() != null) rv.getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            if (currentPeekPx > 0f) startRebound();
        }
        return false;
    }

    @Override
    public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
        if (!peeking) return;
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_MOVE) {
            int idx = findPointerIndex(e);
            if (idx < 0) return;
            float pullUp = peekOriginY - e.getY(idx);
            applyPeek(computeDampedPeekPx(pullUp, maxPeekPx));
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            peeking = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            startRebound();
        }
    }

    @Override
    public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        if (disallowIntercept && peeking) {
            peeking = false;
            startRebound();
        }
    }

    private boolean isLastChildNearBottom(RecyclerView rv) {
        int count = rv.getChildCount();
        if (count <= 0) return false;
        View last = rv.getChildAt(count - 1);
        return last != null && last.getBottom() > rv.getHeight() - bottomBandPx;
    }

    private int findPointerIndex(MotionEvent e) {
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) return e.getPointerCount() > 0 ? 0 : -1;
        int idx = e.findPointerIndex(activePointerId);
        return idx >= 0 ? idx : (e.getPointerCount() > 0 ? 0 : -1);
    }

    private void applyPeek(float peekPx) {
        currentPeekPx = Math.max(0f, peekPx);
        recyclerView.setTranslationY(-currentPeekPx);
    }

    private void startRebound() {
        cancelRebound();
        if (currentPeekPx <= 0.5f || !UiMotion.enabled()) {
            applyPeek(0f);
            return;
        }
        float start = currentPeekPx;
        ValueAnimator anim = ValueAnimator.ofFloat(start, 0f);
        anim.setDuration(REBOUND_DURATION_MS);
        anim.setInterpolator(new DecelerateInterpolator(1.8f));
        anim.addUpdateListener(a -> applyPeek((float) a.getAnimatedValue()));
        reboundAnim = anim;
        anim.start();
    }

    private void cancelRebound() {
        if (reboundAnim != null) {
            reboundAnim.cancel();
            reboundAnim = null;
        }
    }
}
