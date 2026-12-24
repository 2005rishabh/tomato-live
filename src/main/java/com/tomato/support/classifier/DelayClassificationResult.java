package com.tomato.support.classifier;

import java.util.List;

public record DelayClassificationResult(
        DelayReason reason,
        String explanation,
        List<String> evidenceEventIds,
        boolean aiAssisted
) {
}
