package com.wjh.wakewise.ui;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.core.weather.ColorHarmony;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.WardrobeEntities;

import java.util.List;

/**
 * 我的衣橱（手动录入一期）：录入单品的颜色与类别，穿搭建议会从已有单品里挑、
 * 配色建议会落到已有单品上。无拍照/抠图——录入靠类别+颜色两步选择。
 */
public class WardrobeActivity extends AppCompatActivity {

    private static final String[] CATEGORY_CODES = {"TOP", "BOTTOM", "OUTER", "SHOES", "ACCESSORY"};
    private static final String[] CATEGORY_NAMES = {"上装", "下装", "外套", "鞋", "配饰"};

    private LinearLayout listContainer;
    private TextView emptyHint;
    private View listCard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wardrobe);
        setTitle("我的衣橱");
        listContainer = findViewById(R.id.wardrobe_list);
        emptyHint = findViewById(R.id.wardrobe_empty);
        listCard = findViewById(R.id.wardrobe_list_card);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_add_item).setOnClickListener(v -> promptCategory());
        refresh();
    }

    private void refresh() {
        Async.run(() -> {
            List<WardrobeEntities.WardrobeItemEntity> items =
                    LocalAlarmStore.get(WardrobeActivity.this).wardrobeDao().listItems();
            Async.main(() -> {
                if (isFinishing()) {
                    return;
                }
                listContainer.removeAllViews();
                emptyHint.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                listCard.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
                for (int i = 0; i < items.size(); i++) {
                    if (i > 0) {
                        View divider = new View(WardrobeActivity.this);
                        divider.setBackgroundColor(ContextCompat.getColor(
                                WardrobeActivity.this, R.color.line));
                        listContainer.addView(divider, new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, 1));
                    }
                    listContainer.addView(rowView(items.get(i)));
                }
            });
        });
    }

    private View rowView(WardrobeEntities.WardrobeItemEntity item) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = (int) (10 * getResources().getDisplayMetrics().density);
        int padV = (int) (13 * getResources().getDisplayMetrics().density);
        row.setPadding(0, padV, 0, padV);

        TextView label = new TextView(this);
        String color = item.color == null || item.color.isBlank() ? "不限色" : item.color + "色";
        label.setText(color + " · " + categoryName(item.category));
        label.setTextSize(15);
        label.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        label.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(label);

        TextView delete = new TextView(this);
        delete.setText("删除");
        delete.setTextSize(13);
        delete.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        delete.setPadding(pad, pad / 2, pad, pad / 2);
        delete.setBackgroundResource(android.R.drawable.list_selector_background);
        delete.setClickable(true);
        delete.setOnClickListener(v -> {
            Async.run(() -> {
                LocalAlarmStore.get(WardrobeActivity.this).wardrobeDao().deleteItem(item.id);
                Async.main(this::refresh);
            });
        });
        row.addView(delete);
        return row;
    }

    private static String categoryName(String code) {
        for (int i = 0; i < CATEGORY_CODES.length; i++) {
            if (CATEGORY_CODES[i].equals(code)) {
                return CATEGORY_NAMES[i];
            }
        }
        return code == null ? "单品" : code;
    }

    /** 第一步：选类别。 */
    private void promptCategory() {
        int[] selected = {0};
        new MaterialAlertDialogBuilder(this)
                .setTitle("选择类别")
                .setSingleChoiceItems(CATEGORY_NAMES, 0, (d, which) -> selected[0] = which)
                .setPositiveButton(R.string.confirm,
                        (d, w) -> promptColor(CATEGORY_CODES[selected[0]]))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 第二步：选颜色（调色板 + 不限色）。 */
    private void promptColor(String category) {
        List<String> palette = ColorHarmony.paletteInOrder();
        String[] labels = new String[palette.size() + 1];
        labels[0] = "不限色";
        for (int i = 0; i < palette.size(); i++) {
            labels[i + 1] = palette.get(i);
        }
        int[] selected = {0};
        new MaterialAlertDialogBuilder(this)
                .setTitle("选择颜色")
                .setSingleChoiceItems(labels, 0, (d, which) -> selected[0] = which)
                .setPositiveButton(R.string.confirm, (d, w) -> saveItem(
                        category, selected[0] == 0 ? "" : palette.get(selected[0] - 1)))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void saveItem(String category, String color) {
        Async.run(() -> {
            WardrobeEntities.WardrobeItemEntity item = new WardrobeEntities.WardrobeItemEntity();
            item.category = category;
            item.color = color;
            item.createdAt = System.currentTimeMillis();
            LocalAlarmStore.get(WardrobeActivity.this).wardrobeDao().insertItem(item);
            Async.main(() -> {
                Toast.makeText(this, "已录入衣橱", Toast.LENGTH_SHORT).show();
                refresh();
            });
        });
    }
}
