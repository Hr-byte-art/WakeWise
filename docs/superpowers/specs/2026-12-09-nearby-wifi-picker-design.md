# 附近 WiFi 列表点选 设计

> 2026-12-09。小改动。用户提出：WiFi 判出门/到达的 SSID 配置不该靠手打，应该能直接选。

## 意图与为什么

`2026-12-09-wifi-departure-detection-design.md` 让家/公司 SSID 靠手填。用户指出手打容易错（SSID 大小写、中文名、带空格），要求直接选。

用户最初想要「拉设备已保存的所有 WiFi 让用户选」。**这条路被 Android 封死**：`WifiManager.getConfiguredNetworks()` 官方文档原文——targetSdk ≥ Q 的普通应用「always fail and return an empty list」，只有 Device Owner / Profile Owner / 系统应用 / 运营商特权应用能拿到。

替代观察：**设家 WiFi 时人就在家里，设公司 WiFi 时人就在公司**——「附近」和「想选的」几乎总是重合。故改为扫附近。

## 目标 / 非目标 / 反目标

- **目标**：家/公司 SSID 两行各加「选择」按钮，弹出附近 WiFi 列表点选；顶部快捷项「用当前连接的 WiFi」。手填保留作兜底。
- **非目标**：不拉已保存网络列表（无公开 API，见上）；不做 WiFi 密码相关操作；不改出门/到达判定逻辑；不改设置页（用户正在手工配置 LLM）。
- **反目标**：权限被拒/扫描失败时阻塞用户——必须静默回落到手填。

## 权限决策（已核实官方文档）

`getScanResults()` 与 `startScan()` **即使 targetSdk ≥ 33 也仍要求 `ACCESS_FINE_LOCATION`**（官方 wi-fi-permissions 页明文列举这两个方法）。`NEARBY_WIFI_DEVICES` 不覆盖它们。

因此：
- Manifest 加 `ACCESS_FINE_LOCATION`（保留已有的 `ACCESS_COARSE_LOCATION`）
- **不给 `NEARBY_WIFI_DEVICES` 标 `neverForLocation`**——本应用确实用 WiFi 推导「离家/到达」，标 neverForLocation 是虚假声明。不使用该权限即可，不声明。
- 权限弹窗时机：点「选择」时请求，不在进页时。弹窗前用一句说明文案（Android 11+ 的 rationale）解释「用于扫描附近 Wi-Fi 名字供你选择，以及判断是否离开家」。

## 方案

**新增 `alarm/NearbyWifiScanner`**（薄包装，失败归空列表，与 `CurrentSsidProbe` 同款容错风格）：
- `scan(Context)` → `List<String>`：读 `getScanResults()`（最近一次扫描结果，快）；去重 SSID、剔除空串/`<unknown ssid>`/隐藏网络（SSID 为空）；按信号强度 `level` 降序；为空时 `startScan()` 触发一次后再读一次。
- 预检查：无 FINE 权限 / 系统定位开关关闭 → 直接返回空（调用方据此提示手填）。

**`MeFragment` 两行各加按钮**：`btnPickHomeSsid` / `btnPickWorkSsid`（布局 `fragment_me.xml` 出门检测卡片内）。点击 → 检查权限 → 扫描 → `AlertDialog` 列表：
- 首项：「用当前连接的 WiFi（<当前 SSID>）」（`CurrentSsidProbe` 读到才显示）
- 其后：扫描到的 SSID 列表
- 选中即写 `WifiPrefs.setHomeSsid/setWorkSsid` 并回显输入框

**兜底文案**：扫描为空 → Toast「读不到附近 Wi-Fi（需开启定位和 Wi-Fi），请手动填写」，对话框不弹。

## 已知限制（写进 README）

- ColorOS 等 OEM 前台 30 秒内最多 4 次扫描，连续点第二次起可能拿不到新结果（仍会返回上次缓存结果）。
- 系统定位总开关关闭时列表必为空（Android 10+ 硬性要求）。
- 扫描列表只含「周围能听到的」SSID，不保证是用户连接过的。

## 验收

- 有权限 + 定位开 + 附近有 WiFi：点「选择」出列表，含当前连接快捷项；选中后输入框显示该 SSID、`WifiPrefs` 落库（拉 prefs 核对）。
- 拒绝权限：不弹列表，Toast 提示手填，手填路径不受影响。
- 定位开关关闭：同上降级。
- 扫描空列表：不弹对话框、Toast 提示。
- 既有测试全绿 + assembleDebug 通过（本改动无纯逻辑单元可测；`NearbyWifiScanner` 的过滤逻辑抽成纯函数 `filterAndSort(List<ScanResultLike>)` 可测）。
