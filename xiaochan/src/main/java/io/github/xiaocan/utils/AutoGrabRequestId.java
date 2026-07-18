package io.github.xiaocan.utils;

/** Stable bridge request-id contract for one automatic-grab activation. */
public final class AutoGrabRequestId {

    public static final String LEGACY_RUN_ID = "legacy";

    private AutoGrabRequestId() {
    }

    public static String build(Integer configId, Integer promotionId, Integer platform, String runId) {
        String base = "monitor-" + configId + ":" + promotionId + ":" + platform;
        if (runId == null || runId.isBlank() || LEGACY_RUN_ID.equals(runId)) {
            return base;
        }
        return base + ":" + runId;
    }

    /** Older request ids had three components and belong to the legacy run. */
    public static String extractRunId(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return LEGACY_RUN_ID;
        }
        String[] parts = requestId.split(":", 4);
        return parts.length == 4 && !parts[3].isBlank() ? parts[3] : LEGACY_RUN_ID;
    }
}
