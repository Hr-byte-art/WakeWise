package com.wjh.wakewise.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.wjh.wakewise.R;
import com.wjh.wakewise.databinding.FragmentHomePagerBinding;

/**
 * 首页容器：负一屏浮动覆盖。
 * 底层首页全宽原样；负一屏覆盖层右对齐占约 70%，平时平移到屏幕右侧外（藏起），
 * 在拖拽容器上跟手拉入/推出，松手吸附开/关两态。左侧 30% 始终露出首页。
 * 拖拽识别在 {@link MeOverlayDragLayout}（onInterceptTouchEvent 抢占子视图事件）。
 */
public class HomePagerFragment extends Fragment {

    private FragmentHomePagerBinding binding;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentHomePagerBinding.inflate(inflater, container, false);

        getChildFragmentManager().beginTransaction()
                .replace(R.id.home_container, new HomeFragment())
                .replace(R.id.me_overlay, new MeFragment())
                .commitNow();

        // %p 不支持 margin，代码设左缩进：覆盖层占右侧 70%（左缘在 30% 处）
        View overlay = binding.meOverlay;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) overlay.getLayoutParams();
        lp.leftMargin = Math.round(getResources().getDisplayMetrics().widthPixels * 0.30f);
        overlay.requestLayout();
        // 藏到右侧屏外（layout 完成后宽度就绪）
        overlay.post(() -> {
            if (binding != null && overlay.getWidth() > 0 && overlay.getTranslationX() == 0f) {
                overlay.setTranslationX(overlay.getWidth());
            }
        });

        binding.dragRoot.setDragListener(new MeOverlayDragLayout.DragListener() {
            @Override
            public void onDragTranslate(float dx) {
                if (binding == null) {
                    return;
                }
                // 手指向右（dx>0）= 把覆盖层从右侧拉进来 = translationX 减小
                float tx = overlay.getTranslationX() - dx;
                tx = Math.max(0, Math.min(overlay.getWidth(), tx));
                overlay.setTranslationX(tx);
            }

            @Override
            public void onDragRelease(float totalDx) {
                if (binding == null) {
                    return;
                }
                boolean open;
                if (Math.abs(totalDx) < 8) {
                    open = !isOpen(overlay); // 轻点：切态
                } else if (totalDx > 0) {
                    // 右滑拉入：超过覆盖层 1/4 或快速甩即开
                    open = totalDx > overlay.getWidth() / 4f || totalDx > 240;
                } else {
                    // 左滑推出：超过 1/4 或快速甩即关
                    open = !(Math.abs(totalDx) > overlay.getWidth() / 4f || totalDx < -240);
                }
                animateTo(overlay, open);
            }
        });
        return binding.getRoot();
    }

    private boolean isOpen(View overlay) {
        return overlay.getTranslationX() < overlay.getWidth() / 2f;
    }

    private void animateTo(View overlay, boolean open) {
        overlay.animate().translationX(open ? 0f : overlay.getWidth())
                .setDuration(260)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    /** 回到首页（底部导航"首页"点击时调用）：收起负一屏。 */
    public void showHomePage() {
        if (binding != null) {
            animateTo(binding.meOverlay, false);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
