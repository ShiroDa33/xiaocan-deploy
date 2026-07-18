package io.github.xiaocan.tasks;

/** Outcome consumed by the persisted auto-grab scheduler. */
public record TaskExecutionResult(
        boolean executed,
        boolean matched,
        boolean actionAttempted,
        boolean orderCreated,
        boolean outcomeUnknown,
        int matchCount,
        String message,
        String actionRunId
) {

    public static TaskExecutionResult skipped(String message) {
        return new TaskExecutionResult(false, false, false, false, false, 0, message, null);
    }

    public static TaskExecutionResult noMatch(String message) {
        return new TaskExecutionResult(true, false, false, false, false, 0, message, null);
    }

    public static TaskExecutionResult matched(int count, TaskActionResult action, String message) {
        return new TaskExecutionResult(true, true, action.attempted(), action.orderCreated(),
                action.outcomeUnknown(), count,
                message == null ? action.message() : message, action.runId());
    }

    public static TaskExecutionResult failed(String message) {
        return new TaskExecutionResult(true, false, false, false, false, 0, message, null);
    }
}
