package io.github.xiaocan.model;

import lombok.Data;

/**
 * Minimal result returned by the local Xiaocan MCP bridge.
 */
@Data
public class XiaocanGrabResult {

    private boolean success;
    private String code;
    private boolean outcomeUnknown;
    private String requestId;
    private Integer promotionId;
    private Long promotionOrderId;
    private String orderId;
    private Long timeout;
    private String warning;
    private String message;

    public boolean isOrderCreated() {
        return !isOutcomeUnknown() && success && promotionOrderId != null && promotionOrderId > 0;
    }

    public boolean isOutcomeUnknown() {
        return outcomeUnknown || "GRAB_OUTCOME_UNKNOWN".equals(code);
    }
}
