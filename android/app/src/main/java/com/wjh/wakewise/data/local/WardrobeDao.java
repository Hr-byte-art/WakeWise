package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;

import java.util.List;

/** 衣橱单品 + 穿搭反馈读写（本地手动录入，无网络）。 */
@Dao
public interface WardrobeDao {

    @Query("SELECT * FROM wardrobe_item ORDER BY createdAt ASC, id ASC")
    List<WardrobeEntities.WardrobeItemEntity> listItems();

    @Insert
    long insertItem(WardrobeEntities.WardrobeItemEntity item);

    @Query("DELETE FROM wardrobe_item WHERE id = :id")
    int deleteItem(long id);

    @Query("SELECT * FROM outfit_feedback ORDER BY createdAt DESC")
    List<WardrobeEntities.OutfitFeedbackEntity> listFeedback();

    @Insert
    long insertFeedback(WardrobeEntities.OutfitFeedbackEntity feedback);
}
