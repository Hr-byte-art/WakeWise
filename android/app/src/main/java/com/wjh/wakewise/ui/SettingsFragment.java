package com.wjh.wakewise.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.activity.OnBackPressedCallback;

import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.databinding.FragmentSettingsBinding;
import com.wjh.wakewise.core.ai.LlmEndpoint;
import com.wjh.wakewise.domain.PrefsByokSource;

/**
 * 设置页：外部服务凭据（BYOK，单机版）。凭据存本地 SharedPreferences
 * （Keystore 加密留为后续替换实现）；输入框保存成功即清空，api_key 永不回显；
 * 状态行显示生效来源（你的配置生效中/已禁用/未启用）。
 */
public class SettingsFragment extends Fragment {

    private FragmentSettingsBinding binding;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentSettingsBinding.inflate(inflater, container, false);
        binding.btnBack.setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity main) {
                main.showMain();
            }
        });
        binding.btnAmapSave.setOnClickListener(v -> saveAmap());
        binding.btnLlmSave.setOnClickListener(v -> saveLlm());
        binding.btnAmapClear.setOnClickListener(v -> putService("AMAP", "clear"));
        binding.btnLlmClear.setOnClickListener(v -> putService("LLM", "clear"));
        binding.btnAmapDisable.setOnClickListener(v -> putService("AMAP", "disable"));
        binding.btnLlmDisable.setOnClickListener(v -> putService("LLM", "disable"));
        binding.btnMapSdkSave.setOnClickListener(v -> saveMapSdk());
        binding.btnMapSdkClear.setOnClickListener(v -> putService("MAPSDK", "clear"));
        binding.btnMapSdkDisable.setOnClickListener(v -> putService("MAPSDK", "disable"));
        binding.btnWecomSave.setOnClickListener(v -> saveWecom());
        binding.btnWecomClear.setOnClickListener(v -> putService("WECOM", "clear"));
        binding.btnWecomDisable.setOnClickListener(v -> putService("WECOM", "disable"));
        binding.btnDingtalkSave.setOnClickListener(v -> saveDingtalk());
        binding.btnDingtalkClear.setOnClickListener(v -> putService("DINGTALK", "clear"));
        binding.btnDingtalkDisable.setOnClickListener(v -> putService("DINGTALK", "disable"));
        binding.btnFeishuSave.setOnClickListener(v -> saveFeishu());
        binding.btnFeishuClear.setOnClickListener(v -> putService("FEISHU", "clear"));
        binding.btnFeishuDisable.setOnClickListener(v -> putService("FEISHU", "disable"));
        // 本页经 replace() 进入无 backstack，系统返回键默认会直接退出 App——拦截回主界面
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        if (getActivity() instanceof MainActivity main) {
                            main.showMain();
                        }
                    }
                });
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        loadStatus();
    }

    private void loadStatus() {
        if (binding == null) {
            return;
        }
        PrefsByokSource byok = new PrefsByokSource(requireContext());
        // AMAP：key 有值 → 你的配置生效中；禁用 → 已禁用；否则未启用（单机版无服务端默认层）
        boolean amapActive = byok.amapKey() != null;
        if (amapActive) {
            binding.txtAmapStatus.setText(getString(R.string.settings_source_label, "你的配置生效中"));
            binding.btnAmapDisable.setText(R.string.settings_disable);
            binding.btnAmapDisable.setEnabled(true);
        } else {
            binding.txtAmapStatus.setText(getString(R.string.settings_source_label, "未启用或已禁用"));
            binding.btnAmapDisable.setText(R.string.settings_disabled_now);
            binding.btnAmapDisable.setEnabled(false);
        }
        // 地图 SDK key：有值 → 生效中；否则未启用或已禁用
        boolean mapSdkActive = byok.mapSdkKey() != null;
        if (mapSdkActive) {
            binding.txtMapSdkStatus.setText(getString(R.string.settings_source_label, "你的配置生效中"));
            binding.btnMapSdkDisable.setText(R.string.settings_disable);
            binding.btnMapSdkDisable.setEnabled(true);
        } else {
            binding.txtMapSdkStatus.setText(getString(R.string.settings_source_label, "未启用或已禁用"));
            binding.btnMapSdkDisable.setText(R.string.settings_disabled_now);
            binding.btnMapSdkDisable.setEnabled(false);
        }
        // 企微打卡：三元组完整 → 生效中；否则未启用或已禁用
        boolean wecomActive = byok.wecomCredential().complete();
        if (wecomActive) {
            binding.txtWecomStatus.setText(getString(R.string.settings_source_label, "你的配置生效中"));
            binding.btnWecomDisable.setText(R.string.settings_disable);
            binding.btnWecomDisable.setEnabled(true);
        } else {
            binding.txtWecomStatus.setText(getString(R.string.settings_source_label, "未启用或已禁用"));
            binding.btnWecomDisable.setText(R.string.settings_disabled_now);
            binding.btnWecomDisable.setEnabled(false);
        }
        // 钉钉/飞书打卡：三元组完整 → 生效中；否则未启用或已禁用
        boolean dingtalkActive = byok.dingtalkCredential().complete();
        if (dingtalkActive) {
            binding.txtDingtalkStatus.setText(getString(R.string.settings_source_label, "你的配置生效中"));
            binding.btnDingtalkDisable.setText(R.string.settings_disable);
            binding.btnDingtalkDisable.setEnabled(true);
        } else {
            binding.txtDingtalkStatus.setText(getString(R.string.settings_source_label, "未启用或已禁用"));
            binding.btnDingtalkDisable.setText(R.string.settings_disabled_now);
            binding.btnDingtalkDisable.setEnabled(false);
        }
        boolean feishuActive = byok.feishuCredential().complete();
        if (feishuActive) {
            binding.txtFeishuStatus.setText(getString(R.string.settings_source_label, "你的配置生效中"));
            binding.btnFeishuDisable.setText(R.string.settings_disable);
            binding.btnFeishuDisable.setEnabled(true);
        } else {
            binding.txtFeishuStatus.setText(getString(R.string.settings_source_label, "未启用或已禁用"));
            binding.btnFeishuDisable.setText(R.string.settings_disabled_now);
            binding.btnFeishuDisable.setEnabled(false);
        }
        // LLM：端点完整 → 你的配置生效中；否则未启用或已禁用
        LlmEndpoint llm = byok.llmEndpoint();
        if (llm.complete()) {
            binding.txtLlmStatus.setText(getString(R.string.settings_source_label, "你的配置生效中"));
            binding.btnLlmDisable.setText(R.string.settings_disable);
            binding.btnLlmDisable.setEnabled(true);
            binding.txtLlmDetail.setVisibility(View.VISIBLE);
            binding.txtLlmDetail.setText(llm.baseUrl() + " · " + llm.model());
        } else {
            binding.txtLlmStatus.setText(getString(R.string.settings_source_label, "未启用或已禁用"));
            binding.btnLlmDisable.setText(R.string.settings_disabled_now);
            binding.btnLlmDisable.setEnabled(false);
            binding.txtLlmDetail.setVisibility(View.GONE);
        }
    }

    private void saveAmap() {
        String key = text(binding.inputAmapKey);
        if (key.isEmpty()) {
            Toast.makeText(requireContext(), R.string.error_fill_all, Toast.LENGTH_SHORT).show();
            return;
        }
        putService("AMAP", "key:" + key);
    }

    private void saveDingtalk() {
        String appKey = text(binding.inputDingtalkAppkey);
        String appSecret = text(binding.inputDingtalkSecret);
        String userid = text(binding.inputDingtalkUserid);
        if (appKey.isEmpty() || appSecret.isEmpty() || userid.isEmpty()) {
            Toast.makeText(requireContext(), R.string.settings_dingtalk_partial, Toast.LENGTH_SHORT).show();
            return;
        }
        putService("DINGTALK", "ding:" + appKey + "\u0000" + appSecret + "\u0000" + userid);
    }

    private void saveFeishu() {
        String appId = text(binding.inputFeishuAppid);
        String appSecret = text(binding.inputFeishuSecret);
        String userId = text(binding.inputFeishuUserid);
        if (appId.isEmpty() || appSecret.isEmpty() || userId.isEmpty()) {
            Toast.makeText(requireContext(), R.string.settings_feishu_partial, Toast.LENGTH_SHORT).show();
            return;
        }
        putService("FEISHU", "fei:" + appId + "\u0000" + appSecret + "\u0000" + userId);
    }

    private void saveWecom() {
        String corpid = text(binding.inputWecomCorpid);
        String secret = text(binding.inputWecomSecret);
        String userid = text(binding.inputWecomUserid);
        if (corpid.isEmpty() || secret.isEmpty() || userid.isEmpty()) {
            Toast.makeText(requireContext(), R.string.settings_wecom_partial, Toast.LENGTH_SHORT).show();
            return;
        }
        putService("WECOM", "wecom:" + corpid + "\u0000" + secret + "\u0000" + userid);
    }

    private void saveMapSdk() {
        String key = text(binding.inputMapSdkKey);
        if (key.isEmpty()) {
            Toast.makeText(requireContext(), R.string.error_fill_all, Toast.LENGTH_SHORT).show();
            return;
        }
        putService("MAPSDK", "key:" + key);
    }

    private void saveLlm() {
        String baseUrl = text(binding.inputLlmBaseUrl);
        String apiKey = text(binding.inputLlmApiKey);
        String model = text(binding.inputLlmModel);
        if (baseUrl.isEmpty() || apiKey.isEmpty() || model.isEmpty()) {
            Toast.makeText(requireContext(), R.string.settings_llm_partial, Toast.LENGTH_SHORT).show();
            return;
        }
        putService("LLM", "llm:" + baseUrl + "\u0000" + apiKey + "\u0000" + model);
    }

    /** action: "clear" / "disable" / "key:<amapKey>" / "llm:<base>\0<key>\0<model>"。 */
    private void putService(String service, String action) {
        Async.run(() -> {
            PrefsByokSource byok = new PrefsByokSource(requireContext());
            int successMsg = R.string.settings_saved;
            if ("clear".equals(action)) {
                if ("AMAP".equals(service)) {
                    byok.clearAmap();
                } else if ("MAPSDK".equals(service)) {
                    byok.clearMapSdk();
                } else if ("WECOM".equals(service)) {
                    byok.clearWecom();
                } else if ("DINGTALK".equals(service)) {
                    byok.clearDingtalk();
                } else if ("FEISHU".equals(service)) {
                    byok.clearFeishu();
                } else {
                    byok.clearLlm();
                }
                successMsg = R.string.settings_cleared;
            } else if ("disable".equals(action)) {
                if ("AMAP".equals(service)) {
                    byok.disableAmap();
                } else if ("MAPSDK".equals(service)) {
                    byok.disableMapSdk();
                } else if ("WECOM".equals(service)) {
                    byok.disableWecom();
                } else if ("DINGTALK".equals(service)) {
                    byok.disableDingtalk();
                } else if ("FEISHU".equals(service)) {
                    byok.disableFeishu();
                } else {
                    byok.disableLlm();
                }
            } else if ("AMAP".equals(service)) {
                byok.saveAmapKey(action.substring("key:".length()));
            } else if ("MAPSDK".equals(service)) {
                byok.saveMapSdkKey(action.substring("key:".length()));
            } else if ("WECOM".equals(service)) {
                String[] parts = action.substring("wecom:".length()).split("\u0000", -1);
                byok.saveWecom(parts[0], parts.length > 1 ? parts[1] : "",
                        parts.length > 2 ? parts[2] : "");
            } else if ("DINGTALK".equals(service)) {
                String[] parts = action.substring("ding:".length()).split("\u0000", -1);
                byok.saveDingtalk(parts[0], parts.length > 1 ? parts[1] : "",
                        parts.length > 2 ? parts[2] : "");
            } else if ("FEISHU".equals(service)) {
                String[] parts = action.substring("fei:".length()).split("\u0000", -1);
                byok.saveFeishu(parts[0], parts.length > 1 ? parts[1] : "",
                        parts.length > 2 ? parts[2] : "");
            } else {
                String[] parts = action.substring("llm:".length()).split("\u0000", -1);
                byok.saveLlm(parts[0], parts.length > 1 ? parts[1] : "",
                        parts.length > 2 ? parts[2] : "");
            }
            int finalSuccessMsg = successMsg;
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                Toast.makeText(requireContext(), finalSuccessMsg, Toast.LENGTH_SHORT).show();
                // key 不回显：保存成功即清空输入
                if ("AMAP".equals(service)) {
                    binding.inputAmapKey.setText("");
                } else if ("MAPSDK".equals(service)) {
                    binding.inputMapSdkKey.setText("");
                } else if ("WECOM".equals(service)) {
                    binding.inputWecomCorpid.setText("");
                    binding.inputWecomSecret.setText("");
                    binding.inputWecomUserid.setText("");
                } else if ("DINGTALK".equals(service)) {
                    binding.inputDingtalkAppkey.setText("");
                    binding.inputDingtalkSecret.setText("");
                    binding.inputDingtalkUserid.setText("");
                } else if ("FEISHU".equals(service)) {
                    binding.inputFeishuAppid.setText("");
                    binding.inputFeishuSecret.setText("");
                    binding.inputFeishuUserid.setText("");
                } else {
                    binding.inputLlmBaseUrl.setText("");
                    binding.inputLlmApiKey.setText("");
                    binding.inputLlmModel.setText("");
                }
                loadStatus();
            });
        });
    }

    private static String text(com.google.android.material.textfield.TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
