package com.wjh.wakewise.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.amap.api.maps.AMap;
import com.amap.api.maps.CameraUpdateFactory;
import com.amap.api.maps.MapView;
import com.amap.api.maps.MapsInitializer;
import com.amap.api.maps.model.CameraPosition;
import com.amap.api.maps.model.LatLng;
import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.AmapClient;
import com.wjh.wakewise.core.travel.AmapPoiSearch;
import com.wjh.wakewise.core.travel.MapSdkKey;
import com.wjh.wakewise.databinding.ActivityMapPickerBinding;
import com.wjh.wakewise.domain.Wiring;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 地图选点页（高德 Android 地图 SDK）：
 * 全屏地图 + 中心固定图钉，拖动/缩放后以地图中心为准；顶部可搜地点直接跳转；
 * 停止移动时逆地理编码出地址；确认后回传坐标 + 名称。
 *
 * 依赖用户在 设置 → 外部服务 配置的高德 Android 地图 SDK Key；
 * 未配置时调用方不会进入本页（回落文字搜索选点）。
 */
public class MapPickerActivity extends AppCompatActivity {

    public static final String EXTRA_INITIAL_LAT = "initial_lat";
    public static final String EXTRA_INITIAL_LNG = "initial_lng";
    public static final String EXTRA_INITIAL_NAME = "initial_name";
    public static final String EXTRA_RESULT_NAME = "result_name";
    public static final String EXTRA_RESULT_LAT = "result_lat";
    public static final String EXTRA_RESULT_LNG = "result_lng";

    private static final float DEFAULT_ZOOM = 15f;

    private ActivityMapPickerBinding binding;
    private MapView mapView;
    private AMap aMap;
    private final PoiAdapter poiAdapter = new PoiAdapter();

    private double currentLat;
    private double currentLng;
    private String currentName;
    /** 逆地理请求序号：只接受最后一次请求的回包，避免拖动时旧回包覆盖新地址。 */
    private int geocodeSeq = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMapPickerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        String sdkKey = Wiring.get(this).byok.mapSdkKey();
        if (!MapSdkKey.isUsable(sdkKey)) {
            Toast.makeText(this, R.string.map_picker_no_key, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        try {
            MapsInitializer.updatePrivacyShow(this, true, true);
            MapsInitializer.updatePrivacyAgree(this, true);
            MapsInitializer.setApiKey(sdkKey.trim());
            MapsInitializer.initialize(getApplicationContext());
        } catch (Throwable ignored) {
            // SDK 初始化失败：仍尝试创建 MapView，失败时地图空白，用户可返回
        }

        mapView = binding.mapView;
        mapView.onCreate(savedInstanceState);

        initMap();
        initSearch();
        binding.btnBack.setOnClickListener(v -> finish());
        binding.btnConfirm.setOnClickListener(v -> confirmSelection());
    }

    private void initMap() {
        aMap = mapView.getMap();
        if (aMap == null) {
            Toast.makeText(this, R.string.map_picker_unavailable, Toast.LENGTH_LONG).show();
            return;
        }
        aMap.getUiSettings().setZoomControlsEnabled(false);
        aMap.getUiSettings().setCompassEnabled(true);
        aMap.getUiSettings().setRotateGesturesEnabled(false);
        aMap.getUiSettings().setTiltGesturesEnabled(false);
        aMap.setOnMapClickListener(latLng ->
                aMap.animateCamera(CameraUpdateFactory.newLatLng(latLng)));
        aMap.setOnCameraChangeListener(new AMap.OnCameraChangeListener() {
            @Override
            public void onCameraChange(CameraPosition position) {
            }

            @Override
            public void onCameraChangeFinish(CameraPosition position) {
                if (position == null || position.target == null) {
                    return;
                }
                currentLat = position.target.latitude;
                currentLng = position.target.longitude;
                currentName = null;
                reverseGeocode(currentLat, currentLng);
            }
        });

        double lat = getIntent().getDoubleExtra(EXTRA_INITIAL_LAT, Double.NaN);
        double lng = getIntent().getDoubleExtra(EXTRA_INITIAL_LNG, Double.NaN);
        String name = getIntent().getStringExtra(EXTRA_INITIAL_NAME);
        if (!Double.isNaN(lat) && !Double.isNaN(lng)) {
            moveTo(lat, lng, name);
            return;
        }
        // 未传初始坐标：尝试家地址坐标 → 当前定位 → 城市中心 → 全国视野
        UserProfile profile = Wiring.get(this).loadProfile(this);
        if (profile.getHomeLat() != null && profile.getHomeLng() != null) {
            moveTo(profile.getHomeLat().doubleValue(), profile.getHomeLng().doubleValue(), null);
            return;
        }
        Location located = lastKnownLocation();
        if (located != null) {
            moveTo(located.getLatitude(), located.getLongitude(), null);
            return;
        }
        String city = profile.getCity();
        String webKey = Wiring.get(this).byok.amapKey();
        if (city != null && !city.isBlank() && webKey != null) {
            Async.run(() -> {
                Optional<String> geo = new AmapClient().geocode(city, webKey);
                Async.main(() -> {
                    if (binding == null) {
                        return;
                    }
                    java.math.BigDecimal[] loc = geo.map(AmapClient::parseLocation).orElse(null);
                    if (loc != null && loc.length == 2) {
                        moveTo(loc[1].doubleValue(), loc[0].doubleValue(), city);
                    } else {
                        moveTo(34.3, 108.9, null);
                    }
                });
            });
        } else {
            aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(34.3, 108.9), 4f));
        }
    }

    private Location lastKnownLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm == null) {
                return null;
            }
            Location best = null;
            for (String provider : new String[]{LocationManager.NETWORK_PROVIDER,
                    LocationManager.GPS_PROVIDER}) {
                Location l = lm.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getTime() > best.getTime())) {
                    best = l;
                }
            }
            return best;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void moveTo(double lat, double lng, String name) {
        currentLat = lat;
        currentLng = lng;
        currentName = name;
        if (name != null && !name.isBlank()) {
            binding.txtCenterAddress.setText(name);
        } else {
            binding.txtCenterAddress.setText(R.string.map_picker_regeocode);
        }
        if (aMap != null) {
            aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(lat, lng), DEFAULT_ZOOM));
        }
        reverseGeocode(lat, lng);
    }

    /** 中心点逆地理编码（高德 Web 服务 key；失败只保留「点击确认」提示，不阻塞选点）。 */
    private void reverseGeocode(double lat, double lng) {
        String webKey = Wiring.get(this).byok.amapKey();
        if (webKey == null) {
            if (TextUtils.isEmpty(currentName)) {
                binding.txtCenterAddress.setText(R.string.map_picker_center_top);
            }
            return;
        }
        final int seq = ++geocodeSeq;
        String location = lng + "," + lat;
        Async.run(() -> {
            Optional<String> address = new AmapClient().reGeocode(location, webKey);
            Async.main(() -> {
                if (binding == null || seq != geocodeSeq) {
                    return;
                }
                if (address.isPresent()) {
                    currentName = address.get();
                    binding.txtCenterAddress.setText(currentName);
                } else if (TextUtils.isEmpty(currentName)) {
                    binding.txtCenterAddress.setText(R.string.map_picker_center_top);
                }
            });
        });
    }

    private void initSearch() {
        binding.recyclerResults.setLayoutManager(new LinearLayoutManager(this));
        binding.recyclerResults.setAdapter(poiAdapter);
        binding.inputSearch.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchKeyword();
                return true;
            }
            return false;
        });
    }

    private void searchKeyword() {
        String keyword = binding.inputSearch.getText() == null
                ? "" : binding.inputSearch.getText().toString().trim();
        if (keyword.isEmpty()) {
            return;
        }
        String webKey = Wiring.get(this).byok.amapKey();
        if (webKey == null) {
            Toast.makeText(this, R.string.poi_search_no_key, Toast.LENGTH_LONG).show();
            return;
        }
        String city = Wiring.get(this).loadProfile(this).getCity();
        Async.run(() -> {
            Optional<List<AmapPoiSearch.Poi>> result =
                    new AmapPoiSearch().search(keyword, city, webKey);
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                if (result.isEmpty()) {
                    Toast.makeText(this, R.string.poi_search_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                List<AmapPoiSearch.Poi> pois = result.get();
                if (pois.isEmpty()) {
                    Toast.makeText(this, R.string.poi_search_no_result, Toast.LENGTH_SHORT).show();
                    return;
                }
                poiAdapter.submit(pois);
                binding.cardResults.setVisibility(View.VISIBLE);
            });
        });
    }

    private void confirmSelection() {
        if (TextUtils.isEmpty(currentName)) {
            Toast.makeText(this, R.string.map_picker_center_top, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent data = new Intent();
        data.putExtra(EXTRA_RESULT_NAME, currentName);
        data.putExtra(EXTRA_RESULT_LAT, currentLat);
        data.putExtra(EXTRA_RESULT_LNG, currentLng);
        setResult(RESULT_OK, data);
        finish();
    }

    private class PoiAdapter extends RecyclerView.Adapter<PoiAdapter.Holder> {

        private final List<AmapPoiSearch.Poi> items = new ArrayList<>();

        void submit(List<AmapPoiSearch.Poi> pois) {
            items.clear();
            items.addAll(pois);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_map_poi, parent, false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            AmapPoiSearch.Poi poi = items.get(position);
            holder.name.setText(poi.name());
            String address = poi.address() == null ? "" : poi.address();
            holder.address.setText(address);
            holder.address.setVisibility(address.isBlank() ? View.GONE : View.VISIBLE);
            holder.itemView.setOnClickListener(v -> {
                binding.cardResults.setVisibility(View.GONE);
                binding.inputSearch.clearFocus();
                try {
                    double lat = Double.parseDouble(poi.lat());
                    double lng = Double.parseDouble(poi.lng());
                    moveTo(lat, lng, poi.displayText());
                } catch (NumberFormatException ignored) {
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final TextView name;
            final TextView address;

            Holder(@NonNull View itemView) {
                super(itemView);
                name = itemView.findViewById(R.id.txt_poi_name);
                address = itemView.findViewById(R.id.txt_poi_address);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mapView != null) {
            mapView.onResume();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mapView != null) {
            mapView.onPause();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mapView != null) {
            mapView.onDestroy();
        }
        binding = null;
    }
}
