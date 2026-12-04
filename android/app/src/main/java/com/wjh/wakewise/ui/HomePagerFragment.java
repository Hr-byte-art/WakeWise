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

import com.wjh.wakewise.R;
import com.wjh.wakewise.databinding.FragmentHomePagerBinding;
import com.wjh.wakewise.domain.Wiring;

/**
 * 首页容器：左 30% 负一屏 peek 面板（常驻精简视图：徽章/名字/城市，点击进入完整页）
 * + 右 70% ViewPager2 横滑区（页 0 = 完整"我的"负一屏，页 1 = 首页，默认展示）。
 * 布局级实现，不做 padding/transformer 把戏——两页在 70% 容器内正常翻页，
 * 互不交叠。闹钟/统计 Tab 与编辑/设置页仍走 MainActivity 的 replace()。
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
        binding.peekPanel.setOnClickListener(v -> binding.pagerHome.setCurrentItem(0, true));
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        fillPeek();
    }

    /** 填充 peek 面板（本地画像的精简镜像；返回时刷新保持一致）。 */
    private void fillPeek() {
        com.wjh.wakewise.core.model.UserProfile profile =
                Wiring.get(requireContext()).loadProfile(requireContext());
        String name = profile.getDisplayName() == null ? "知晨用户" : profile.getDisplayName();
        String badge = profile.getDisplayName() == null || profile.getDisplayName().isBlank()
                ? "晨" : profile.getDisplayName().trim().substring(0, 1);
        binding.peekBadge.setText(badge);
        binding.peekName.setText(name);
        binding.peekCity.setText(profile.getCity() == null ? "" : profile.getCity());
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
