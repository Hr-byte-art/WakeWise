package com.wjh.wakewise.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.viewpager2.adapter.FragmentStateAdapter;
import androidx.viewpager2.widget.ViewPager2;

import com.wjh.wakewise.databinding.FragmentHomePagerBinding;

/**
 * 首页容器：双页横滑——左页为"我的"（负一屏），右页为首页（默认展示）。
 * 负一屏不占满屏：容器留 30% startPadding（clipToPadding=false），
 * 首页页通过 PageTransformer 平移补齐——停在首页时左侧露出负一屏 30%，
 * 完整右滑进入。闹钟/统计 Tab 与编辑/设置页仍走 MainActivity 的 replace()
 * 覆盖整个容器，横滑语义只存在于首页 Tab 内。
 */
public class HomePagerFragment extends Fragment {

    /** 负一屏在首页停留时可见的宽度占比（容器 startPadding）。 */
    private static final float PEEK_RATIO = 0.30f;

    private FragmentHomePagerBinding binding;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentHomePagerBinding.inflate(inflater, container, false);
        binding.pagerHome.setAdapter(new PagerAdapter(this));
        // 默认停在首页（position 1）；从首页右滑进入负一屏，负一屏左滑返回
        binding.pagerHome.setCurrentItem(1, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ViewPager2 pager = binding.pagerHome;
        // 停在首页时左侧露出 30% 负一屏：padding 撑出可见区，页面平移填满剩余 70%
        int peek = Math.round(view.getResources().getDisplayMetrics().widthPixels * PEEK_RATIO);
        pager.setClipToPadding(false);
        pager.setPadding(peek, 0, 0, 0);
        pager.setOffscreenPageLimit(1);
        // position = 页面相对当前页的偏移（0 = 恰好停在该页）。
        // 首页（position 0 时）平移出 peek 区填满 70%；滑动过程中线性跟随
        pager.setPageTransformer((page, position) -> page.setTranslationX(-position * peek));
    }

    /** 回到首页页（重复点击底部导航"首页"时使用，避免停留在负一屏）。 */
    public void showHomePage() {
        if (binding != null) {
            binding.pagerHome.setCurrentItem(1, true);
        }
    }

    private static class PagerAdapter extends FragmentStateAdapter {

        PagerAdapter(@NonNull Fragment fragment) {
            super(fragment);
        }

        @NonNull
        @Override
        public Fragment createFragment(int position) {
            // position 0 = 负一屏（我的），position 1 = 首页
            return position == 0 ? new MeFragment() : new HomeFragment();
        }

        @Override
        public int getItemCount() {
            return 2;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
