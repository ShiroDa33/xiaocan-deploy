package io.github.xiaocan.tasks;

/** Result of an optional action performed after a monitor finds candidates. */
public record TaskActionResult(boolean attempted, boolean orderCreated, boolean outcomeUnknown,
                               String message, String runId) {

    public static TaskActionResult none() {
        return new TaskActionResult(false, false, false, null, null);
    }

    public static TaskActionResult failure(String message) {
        return new TaskActionResult(true, false, false, message, null);
    }

    public static TaskActionResult failure(String message, String runId) {
        return new TaskActionResult(true, false, false, message, runId);
    }

    public static TaskActionResult unknown(String message, String runId) {
        return new TaskActionResult(true, false, true, message, runId);
    }

    public static TaskActionResult success(String message) {
        return new TaskActionResult(true, true, false, message, null);
    }

    public static TaskActionResult success(String message, String runId) {
        return new TaskActionResult(true, true, false, message, runId);
    }
}
