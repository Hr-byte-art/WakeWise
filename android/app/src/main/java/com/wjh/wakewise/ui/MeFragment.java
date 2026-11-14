package com.wjh.wakewise.ui;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.location.LocationManagerCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.SessionManager;
import com.wjh.wakewise.databinding.DialogHomeLocationBinding;
import com.wjh.wakewise.databinding.FragmentMeBinding;
import com.wjh.wakewise.network.ApiClient;
import com.wjh.wakewise.network.Dtos.ApiEnvelope;
import com.wjh.wakewise.network.Dtos.HomeLocationRequest;
import com.wjh.wakewise.network.Dtos.UpdateProfileRequest;
import com.wjh.wakewise.network.Dtos.UserProfile;

import android.widget.EditText;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import retrofit2.Response;

/**
 * 负一屏（我的）：用户基本信息 + 常住地址/外部服务/退出登录入口。
 * 从首页右滑进入。常住地址两种设置方式：
 * 手动输入（文本，后端 best-effort 地理编码）与定位选点（坐标无损落库，
 * 后端逆地理补展示文本）；定位是增强链路——拒权/失败只提示，绝不阻塞手动输入。
 */
public class MeFragment extends Fragment {

    private FragmentMeBinding binding;
    private String currentHomeAddress;

    /** 定位授权：点"定位当前位置"时按需申请，拒绝只提示不阻塞。 */
    private final ActivityResultLauncher<String> locationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    locateAndConfirm();
                } else {
                    Toast.makeText(requireContext(), R.string.me_location_denied, Toast.LENGTH_SHORT).show();
                }
            });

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

    /** 常驻地址（家）设置：手动输入（留空清除）+ 定位当前位置（坐标选点）。 */
    private void promptHomeAddress() {
        DialogHomeLocationBinding dialog = DialogHomeLocationBinding.inflate(getLayoutInflater());
        dialog.inputAddress.setText(currentHomeAddress == null ? "" : currentHomeAddress);
        AlertDialog showing = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.stats_home_address)
                .setView(dialog.getRoot())
                .setPositiveButton(R.string.save, (d, w) ->
                        saveHomeAddress(dialog.inputAddress.getText().toString().trim()))
                .setNegativeButton(R.string.cancel, null)
                .show();
        dialog.btnLocate.setOnClickListener(v -> {
            dialog.btnLocate.setText(R.string.me_home_locating);
            dialog.btnLocate.setEnabled(false);
            requestLocation();
            // 定位完成后重新可用（locate 流程内部会弹确认框，此处先禁用防连点）
            showing.setOnDismissListener(d -> {
                dialog.btnLocate.setEnabled(true);
                dialog.btnLocate.setText(R.string.me_home_locate);
            });
        });
    }

    /** 权限已授则直接定位，否则按需申请（拒绝只提示）。 */
    private void requestLocation() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            locateAndConfirm();
        } else {
            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
    }

    /**
     * 系统定位（NETWORK_PROVIDER 粗定位，~5s 超时；失败回落最后已知位置）。
     * 定位拿到的是"当前所在地"，弹确认框防误把家设到别处；确认后坐标走
     * home-location 端点无损落库，服务端逆地理补展示文本。
     */
    private void locateAndConfirm() {
        LocationManager lm = (LocationManager) requireContext()
                .getSystemService(Context.LOCATION_SERVICE);
        if (lm == null || !LocationManagerCompat.isLocationEnabled(lm)) {
            Toast.makeText(requireContext(), R.string.me_location_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        Async.run(() -> {
            Location located = null;
            try {
                located = getCurrentLocation(lm);
                if (located == null) {
                    located = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                }
                if (located == null) {
                    located = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
                // 无权限（理论上不会到这，入口已检查）或 provider 不可用
            }
            Location found = located;
            Async.main(() -> {
                if (found == null) {
                    Toast.makeText(requireContext(), R.string.me_location_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.stats_home_address)
                        .setMessage(R.string.me_home_locate_confirm)
                        .setPositiveButton(R.string.confirm, (d, w) ->
                                saveHomeLocation(found.getLongitude(), found.getLatitude()))
                        .setNegativeButton(R.string.cancel, null)
                        .show();
            });
        });
    }

    /** 后台线程同步等待当前定位（网络 provider，5s 超时由 latch 计时兜底）。 */
    private Location getCurrentLocation(LocationManager lm) {
        CountDownLatch done = new CountDownLatch(1);
        Location[] result = new Location[1];
        try {
            LocationManagerCompat.getCurrentLocation(lm, LocationManager.NETWORK_PROVIDER,
                    (androidx.core.os.CancellationSignal) null,
                    ContextCompat.getMainExecutor(requireContext()), location -> {
                        result[0] = location;
                        done.countDown();
                    });
            done.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
        return result[0];
    }

    /** 定位结果落库：坐标是事实直接保存；展示文本由服务端逆地理 best-effort 补充。 */
    private void saveHomeLocation(double longitude, double latitude) {
        Async.run(() -> {
            try {
                Response<ApiEnvelope<UserProfile>> response = ApiClient.api(requireContext())
                        .updateHomeLocation(new HomeLocationRequest(longitude, latitude)).execute();
                ApiEnvelope<UserProfile> body = response.body();
                if (!response.isSuccessful() || body == null || !body.success || body.data == null) {
                    throw new IllegalStateException("home-location");
                }
                String saved = body.data.homeAddress;
                Async.main(() -> {
                    if (binding == null) {
                        return;
                    }
                    currentHomeAddress = saved;
                    renderHomeAddress();
                    Toast.makeText(requireContext(), R.string.me_home_locate_saved, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                Async.main(() -> Toast.makeText(requireContext(),
                        R.string.error_network, Toast.LENGTH_SHORT).show());
            }
        });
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
