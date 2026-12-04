package com.wjh.wakewise.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

/**
 * 负一屏拖拽容器：在 dispatchTouchEvent 总闸识别横向拖拽——事件分给孩子前
 * 先在这里判断意图（子视图的 ScrollView/disallow 拦截都拦不住我们）。
 * 识别为横向拖拽后，本次手势所有后续事件由本容器直接消费（不再下发），
 * 转交 {@link DragListener} 跟手移动。
 * 竖向意图不拦截，仍归子视图（首页滚动等）。
 */
public class MeOverlayDragLayout extends FrameLayout {

    /** 拖拽回调：dx 为本次事件相对上一事件的水平增量。 */
    public interface DragListener {
        void onDragTranslate(float dx);

        void onDragRelease(float totalDx);
    }

    @Nullable
    private DragListener listener;
    private float downX;
    private float downY;
    private float lastX;
    private boolean dragging;

    public MeOverlayDragLayout(Context context) {
        super(context);
    }

    public MeOverlayDragLayout(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public void setDragListener(@Nullable DragListener listener) {
        this.listener = listener;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (listener == null) {
            return super.dispatchTouchEvent(ev);
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = ev.getX();
                downY = ev.getY();
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (!dragging && Math.abs(dx) > 12 && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    // 横向意图成立：取消孩子的手势（发 CANCEL），此后本手势由本容器全权处理
                    dragging = true;
                    ev.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(ev);
                    ev.setAction(MotionEvent.ACTION_MOVE);
                    return onDragTranslate(ev);
                }
                if (dragging) {
                    return onDragTranslate(ev);
                }
                break;
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    listener.onDragRelease(ev.getX() - downX);
                    return true;
                }
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(ev);
    }

    private boolean onDragTranslate(MotionEvent ev) {
        float dx = ev.getX() - lastX;
        lastX = ev.getX();
        listener.onDragTranslate(dx);
        return true;
    }
}
