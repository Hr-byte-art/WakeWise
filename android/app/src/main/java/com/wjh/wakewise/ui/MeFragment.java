package com.wjh.wakewise.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;

import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.SessionManager;
import com.wjh.wakewise.databinding.FragmentMeBinding;
import com.wjh.wakewise.network.ApiClient;
import com.wjh.wakewise.network.Dtos.ApiEnvelope;
import com.wjh.wakewise.network.Dtos.UpdateProfileRequest;
import com.wjh.wakewise.network.Dtos.UserProfile;

import retrofit2.Response;

/**
 * 负一屏（我的）：用户基本信息 + 常住地址/外部服务/退出登录入口。
 * 从首页右滑进入；地址弹窗输入保存（留空清除），后端 best-effort 地理编码。
 */
public class MeFragment extends Fragment {

    private FragmentMeBinding binding;
    private String currentHomeAddress;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentMeBinding.inflate(inflater, container, false);
        binding.btnHomeAddress.setOnClickListener(v -> promptHomeAddress());
        binding.btnSettings.setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity main) {
                main.openSettings();
            }
        });
        binding.btnLogout.setOnClickListener(v -> {
            new SessionManager(requireContext()).logout();
            if (getActivity() instanceof MainActivity main) {
                main.showLogin();
            }
        });
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        load();
    }

    private void load() {
        Async.run(() -> {
            try {
                Response<ApiEnvelope<UserProfile>> response =
                        ApiClient.api(requireContext()).me().execute();
                ApiEnvelope<UserProfile> body = response.body();
                if (!response.isSuccessful() || body == null || !body.success || body.data == null) {
                    throw new IllegalStateException("me");
                }
                UserProfile me = body.data;
                Async.main(() -> {
                    if (binding == null) {
                        return;
                    }
                    binding.txtDisplayName.setText(me.displayName);
                    binding.txtEmail.setText(me.email);
                    binding.txtCity.setText(getString(R.string.me_city, me.city == null ? "-" : me.city));
                    binding.txtRiskPreference.setText(getString(R.string.me_risk_preference,
                            riskLabel(me.riskPreference)));
                    String[] levels = getResources().getStringArray(R.array.automation_levels);
                    int level = Math.max(0, Math.min(levels.length - 1, me.automationLevel));
                    binding.txtAutomation.setText(getString(R.string.me_automation, levels[level]));
                    currentHomeAddress = me.homeAddress;
                    renderHomeAddress();
                });
            } catch (Exception e) {
                Async.main(() -> Toast.makeText(requireContext(),
                        R.string.error_network, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private String riskLabel(String preference) {
        if (preference == null) {
            return "-";
        }
        return switch (preference) {
            case "BALANCED" -> getString(R.string.me_risk_balanced);
            case "CONSERVATIVE" -> getString(R.string.me_risk_conservative);
            case "SLEEP_FIRST" -> getString(R.string.me_risk_sleep_first);
            default -> preference;
        };
    }

    /** 常驻地址（家）：真实交通 ETA 的出发地，弹窗输入保存（留空清除）。 */
    private void promptHomeAddress() {
        EditText input = new EditText(requireContext());
        input.setText(currentHomeAddress == null ? "" : currentHomeAddress);
        input.setHint(R.string.stats_home_hint);
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.stats_home_address)
                .setView(input)
                .setPositiveButton(R.string.save, (d, w) ->
                        saveHomeAddress(input.getText().toString().trim()))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void saveHomeAddress(String address) {
        Async.run(() -> {
            try {
                Response<ApiEnvelope<UserProfile>> response = ApiClient.api(requireContext())
                        .updateProfile(new UpdateProfileRequest(address)).execute();
                ApiEnvelope<UserProfile> body = response.body();
                if (!response.isSuccessful() || body == null || !body.success || body.data == null) {
                    throw new IllegalStateException("profile");
                }
                String saved = body.data.homeAddress;
                Async.main(() -> {
                    if (binding == null) {
                        return;
                    }
                    currentHomeAddress = saved;
                    renderHomeAddress();
                    Toast.makeText(requireContext(), R.string.stats_home_saved, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                Async.main(() -> Toast.makeText(requireContext(),
                        R.string.error_network, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void renderHomeAddress() {
        binding.btnHomeAddress.setText(currentHomeAddress == null || currentHomeAddress.isEmpty()
                ? getString(R.string.stats_home_unset)
                : getString(R.string.stats_home_value, currentHomeAddress));
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
