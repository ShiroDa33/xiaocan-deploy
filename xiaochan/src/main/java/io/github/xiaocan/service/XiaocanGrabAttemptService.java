package io.github.xiaocan.service;

import io.github.xiaocan.model.XiaocanGrabResult;
import io.github.xiaocan.model.entity.XiaocanGrabAttemptEntity;

/** Database-backed claim and idempotency operations for auto-grab runs. */
public interface XiaocanGrabAttemptService {

    String STATUS_PENDING = "PENDING";
    String STATUS_FAILED = "FAILED";
    String STATUS_SUCCESS = "SUCCESS";
    String STATUS_UNKNOWN = "UNKNOWN";
    String UNKNOWN_REVIEW_MESSAGE = "抢单结果未知，已停止自动重试；请先查看最近订单确认后再手动启用";

    Claim claim(Integer configId, Integer userId, Integer promotionId, Integer platform, String requestId);

    void complete(Integer configId, Integer userId, String requestId, String leaseToken,
                  String runId, XiaocanGrabResult result);

    void reset(Integer configId);

    XiaocanGrabAttemptEntity findSuccessful(Integer configId);

    record Claim(boolean acquired, boolean alreadySucceeded, boolean outcomeUnknown,
                 String requestId, String leaseToken,
                 Long promotionOrderId, String message) {
        public static Claim busy(String message) {
            return new Claim(false, false, false, null, null, null, message);
        }

        public static Claim success(XiaocanGrabAttemptEntity attempt) {
            return new Claim(false, true, false, attempt.getRequestId(), attempt.getLeaseToken(),
                    attempt.getPromotionOrderId(), attempt.getMessage());
        }

        public static Claim unknown(XiaocanGrabAttemptEntity attempt) {
            String message = attempt.getMessage() == null || attempt.getMessage().isBlank()
                    ? UNKNOWN_REVIEW_MESSAGE
                    : attempt.getMessage().contains(UNKNOWN_REVIEW_MESSAGE)
                        ? attempt.getMessage()
                        : attempt.getMessage() + "；" + UNKNOWN_REVIEW_MESSAGE;
            return new Claim(false, false, true, attempt.getRequestId(), attempt.getLeaseToken(),
                    attempt.getPromotionOrderId(), message);
        }
    }
}
