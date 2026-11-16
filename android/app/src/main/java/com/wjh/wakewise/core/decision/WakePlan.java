package com.wjh.wakewise.core.decision;

import java.time.Instant;
import java.util.List;

/**
 * 一次晨间唤醒计划（自 backend/domain/decision 移植）。planId/status 为空表示仅预览，未落库。
 */
public record WakePlan(
        String planId,
        String alarmId,
        String status,
        Instant baselineWakeAt,
        Instant recommendedWakeAt,
        int deltaMinutes,
        Instant targetArrivalAt,
        double lateProbabilityBefore,
        double lateProbabilityAfter,
        double riskScore,
        double confidence,
        List<Factor> topFactors,
        String reasonCode,
        String explanation,
        boolean requiresConfirmation,
        String modelVersion) {

    public record Factor(String code, int impactMinutes, String label) {
    }
}
