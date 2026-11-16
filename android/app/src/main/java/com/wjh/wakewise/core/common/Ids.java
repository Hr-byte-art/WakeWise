package com.wjh.wakewise.core.common;

import com.github.f4b6a3.ulid.UlidCreator;

/**
 * ULID 生成（自 backend/common 移植，免服务器单机版 A 类纯函数）。
 */
public final class Ids {

    private Ids() {
    }

    public static String newId() {
        return UlidCreator.getUlid().toString();
    }
}
