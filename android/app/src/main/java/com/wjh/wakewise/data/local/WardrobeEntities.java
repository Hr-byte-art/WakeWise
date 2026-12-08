package com.wjh.wakewise.data.local;

import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * 衣橱与穿搭反馈（v9）：单机版本地数据，用户手动录入单品颜色/类别，
 * 及「今天穿这套」反馈（公式沉淀的数据源）。无照片/抠图（手动录入一期）。
 */
public final class WardrobeEntities {

    private WardrobeEntities() {
    }

    /** 衣橱单品：category 为 TOP/BOTTOM/OUTER/SHOES/ACCESSORY，color 为调色板中文名。 */
    @Entity(tableName = "wardrobe_item")
    public static class WardrobeItemEntity {
        @PrimaryKey(autoGenerate = true)
        public long id;
        public String category;
        public String color;
        public long createdAt;
    }

    /** 穿搭反馈：signature = 档位标题|成套摘要；date 为记录日（yyyy-MM-dd）。 */
    @Entity(tableName = "outfit_feedback")
    public static class OutfitFeedbackEntity {
        @PrimaryKey(autoGenerate = true)
        public long id;
        public String date;
        public String signature;
        public String title;
        public long createdAt;
    }
}
