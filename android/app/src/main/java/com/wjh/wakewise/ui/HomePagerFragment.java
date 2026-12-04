package com.wjh.wakewise.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.viewpager2.adapter.FragmentStateAdapter;

import com.wjh.wakewise.databinding.FragmentHomePagerBinding;

/**
 * 首页容器：整页横滑——首页（默认，全宽原样）右滑进入"我的"负一屏（全宽覆盖），
 * 左滑返回。不做 peek/分栏：首页布局零改动，负一屏完整展示。
 * 闹钟/统计 Tab 与编辑/设置页仍走 MainActivity 的 replace() 覆盖整个容器。
 */
public class HomePagerFragment extends Fragment {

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
