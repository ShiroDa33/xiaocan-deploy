package io.github.xiaocan.tasks;

import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import io.github.xiaocan.service.MonitoryConfigService;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import io.github.xiaocan.utils.AutoGrabRequestId;
import io.github.xiaocan.utils.SchedulerTime;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/**
 * 监控配置 cron 动态调度器
 */
@Slf4j
@Component
public class MonitorCronScheduler {

    private static final int DEFAULT_AUTO_GRAB_INTERVAL_MINUTES = 30;

    @Resource
    private TaskScheduler taskScheduler;
    @Resource
    private MonitoryConfigService monitoryConfigService;
    @Resource
    private StoreTask storeTask;
    @Resource
    private MinimumPayService minimumPayService;
    @Resource
    private XiaocanGrabAttemptService xiaocanGrabAttemptService;

    private final Map<Integer, ScheduledFuture<?>> scheduledFutureMap = new ConcurrentHashMap<>();
    private final Set<Integer> runningAutoGrabIds = ConcurrentHashMap.newKeySet();

    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        refreshAll();
    }

    /**
     * 全量刷新：启动时加载 legacy cron 和持久化的自动抢单配置。
     */
    public void refreshAll() {
        log.info("开始初始化监控动态调度任务");
        for (Integer configId : scheduledFutureMap.keySet().toArray(Integer[]::new)) {
            cancel(configId);
        }
        monitoryConfigService.listAllWithCron(MonitorConfigStatusEnums.ENABLE)
                .forEach(this::schedule);
        monitoryConfigService.listAutoGrab(MonitorConfigStatusEnums.ENABLE)
                .forEach(this::schedule);
        log.info("监控动态调度任务初始化完成，共 {} 个", scheduledFutureMap.size());
    }

    /**
     * 刷新单个配置的调度任务
     */
    public void refresh(Integer configId) {
        if (configId == null) {
            return;
        }
        cancel(configId);
        MonitorConfigEntity config = monitoryConfigService.getById(configId);
        if (config != null) {
            schedule(config);
        }
    }

    /**
     * 根据配置注册 legacy cron 或一次性自动抢单任务。
     */
    public void schedule(MonitorConfigEntity config) {
        if (config == null || config.getId() == null) {
            return;
        }
        if (storeTask.isAutoGrabConfig(config)) {
            scheduleAutoGrab(config);
            return;
        }
        scheduleCron(config);
    }

    /**
     * Recover an enabled auto-grab row when a one-shot registration failed or
     * a transient scheduler error removed its future. The persisted next run
     * remains the source of truth; this sweep never performs an extra RPC by
     * itself because {@link #scheduleAutoGrab(MonitorConfigEntity)} still
     * checks the successful-attempt ledger first.
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void sweepAutoGrabSchedules() {
        monitoryConfigService.listAutoGrab(MonitorConfigStatusEnums.ENABLE)
                .stream()
                .filter(config -> !Boolean.TRUE.equals(config.getAutoStopped()))
                .filter(config -> config.getId() != null)
                .filter(config -> {
                    ScheduledFuture<?> future = scheduledFutureMap.get(config.getId());
                    return future == null || future.isDone() || future.isCancelled();
                })
                .filter(config -> !runningAutoGrabIds.contains(config.getId()))
                .forEach(this::scheduleAutoGrab);
    }

    private void scheduleCron(MonitorConfigEntity config) {
        String cron = config.getCron();
        if (!StringUtils.hasText(cron)) {
            return;
        }
        if (config.getStatus() != MonitorConfigStatusEnums.ENABLE) {
            return;
        }
        // 避免重复调度
        cancel(config.getId());
        try {
            CronTrigger trigger = new CronTrigger(cron.trim(), SchedulerTime.ZONE);
            ScheduledFuture<?> future = taskScheduler.schedule(() -> executeCron(config.getId()), trigger);
            if (future != null) {
                scheduledFutureMap.put(config.getId(), future);
                log.info("已注册 cron 调度任务 configId: {}, type: {}, cron: {}", config.getId(), config.getType(), cron);
            }
        } catch (Exception e) {
            log.error("注册 cron 调度任务失败 configId: {}, cron: {}", config.getId(), cron, e);
        }
    }

    private void scheduleAutoGrab(MonitorConfigEntity config) {
        if (config.getStatus() != MonitorConfigStatusEnums.ENABLE
                || Boolean.TRUE.equals(config.getAutoStopped())) {
            return;
        }
        var successfulAttempt = xiaocanGrabAttemptService.findSuccessful(config.getId());
        if (successfulAttempt != null) {
            // Repair a partially persisted stop without ever calling the real
            // grab RPC again.
            String successfulRunId = AutoGrabRequestId.extractRunId(successfulAttempt.getRequestId());
            String currentRunId = monitoryConfigService.getAutoGrabRunId(config);
            if (!successfulRunId.equals(currentRunId)) {
                log.warn("清理旧自动抢单成功记录 configId={}, successfulRunId={}, currentRunId={}",
                        config.getId(), successfulRunId, currentRunId);
                try {
                    xiaocanGrabAttemptService.reset(config.getId());
                } catch (Exception e) {
                    log.error("清理旧自动抢单成功记录失败 configId={}", config.getId(), e);
                    return;
                }
            } else {
                try {
                    monitoryConfigService.markAutoGrabSucceeded(config.getId(), currentRunId);
                } catch (Exception e) {
                    log.error("修复自动抢单成功状态失败 configId={}", config.getId(), e);
                }
                return;
            }
        }
        LocalDateTime now = SchedulerTime.nowMinute();
        LocalDateTime nextRunAt = config.getNextRunAt();
        if (nextRunAt == null) {
            nextRunAt = config.getStartAt() == null ? now : config.getStartAt();
        }
        Instant runAt = (nextRunAt.isAfter(now) ? nextRunAt : now)
                .atZone(SchedulerTime.ZONE)
                .toInstant();

        cancel(config.getId());
        try {
            ScheduledFuture<?> future = taskScheduler.schedule(
                    () -> executeAutoGrab(config.getId()), runAt);
            if (future != null) {
                scheduledFutureMap.put(config.getId(), future);
                log.info("已注册自动抢单任务 configId={}, nextRunAt={}", config.getId(), nextRunAt);
            }
        } catch (Exception e) {
            log.error("注册自动抢单任务失败 configId={}, nextRunAt={}",
                    config.getId(), nextRunAt, e);
        }
    }

    /**
     * 取消单个配置的调度任务
     */
    public void cancel(Integer configId) {
        ScheduledFuture<?> future = scheduledFutureMap.remove(configId);
        if (future != null && !future.isCancelled()) {
            future.cancel(false);
            log.info("已取消 cron 调度任务 configId: {}", configId);
        }
    }

    /**
     * 执行单个配置
     */
    private void executeCron(Integer configId) {
        // 重新查询最新配置，确保状态/cron 是最新的
        MonitorConfigEntity latest = monitoryConfigService.getById(configId);
        if (latest == null
                || latest.getStatus() != MonitorConfigStatusEnums.ENABLE
                || !StringUtils.hasText(latest.getCron())
                || storeTask.isAutoGrabConfig(latest)) {
            log.info("configId: {} 当前状态不允许执行 cron，取消调度", configId);
            cancel(configId);
            return;
        }
        try {
            if (latest.getType() == MonitorTypeEnums.MINIMUM_PAY) {
                minimumPayService.execute(latest, true);
            } else {
                storeTask.execute(latest, true);
            }
        } catch (Exception e) {
            log.error("cron 动态调度任务执行异常 configId: {}", latest.getId(), e);
        }
    }

    private void executeAutoGrab(Integer configId) {
        if (!runningAutoGrabIds.add(configId)) {
            log.info("自动抢单任务已在执行，跳过重复调度 configId={}", configId);
            return;
        }
        try {
            executeAutoGrabOnce(configId);
        } finally {
            runningAutoGrabIds.remove(configId);
        }
    }

    private void executeAutoGrabOnce(Integer configId) {
        MonitorConfigEntity latest = monitoryConfigService.getById(configId);
        if (latest == null
                || latest.getStatus() != MonitorConfigStatusEnums.ENABLE
                || Boolean.TRUE.equals(latest.getAutoStopped())
                || !storeTask.isAutoGrabConfig(latest)) {
            cancel(configId);
            return;
        }
        String executingRunId = monitoryConfigService.getAutoGrabRunId(latest);

        TaskExecutionResult outcome;
        try {
            outcome = storeTask.execute(latest, true);
        } catch (Exception e) {
            outcome = TaskExecutionResult.failed(e.getMessage());
            log.error("自动抢单监控执行异常 configId={}", configId, e);
        }

        if (outcome.outcomeUnknown()) {
            stopAutoGrabForUnknownOutcome(configId, outcome);
            return;
        }

        if (outcome.orderCreated()) {
            MonitorConfigEntity afterSuccess = monitoryConfigService.getById(configId);
            if (afterSuccess == null
                    || afterSuccess.getStatus() != MonitorConfigStatusEnums.ENABLE
                    || Boolean.TRUE.equals(afterSuccess.getAutoStopped())
                    || !storeTask.isAutoGrabConfig(afterSuccess)) {
                cancel(configId);
                return;
            }
            // A user may edit/re-arm the monitor while the bridge call is in
            // flight. Only the current activation cycle is allowed to stop
            // the current configuration; a stale order result must not turn
            // the newly selected target off.
            String actionRunId = outcome.actionRunId();
            String currentRunId = monitoryConfigService.getAutoGrabRunId(afterSuccess);
            if (actionRunId != null && !actionRunId.equals(currentRunId)) {
                log.warn("忽略旧自动抢单结果 configId={}, actionRunId={}, currentRunId={}",
                        configId, actionRunId, currentRunId);
                scheduleAutoGrab(afterSuccess);
                return;
            }
            try {
                // The attempt ledger normally performs this transition in the
                // same transaction as its SUCCESS write. Keep this idempotent
                // fallback for older rows and transient ledger failures.
                String stopRunId = actionRunId == null ? currentRunId : actionRunId;
                if (!monitoryConfigService.markAutoGrabSucceeded(configId, stopRunId)) {
                    MonitorConfigEntity current = monitoryConfigService.getById(configId);
                    if (current != null
                            && current.getStatus() == MonitorConfigStatusEnums.ENABLE
                            && !Boolean.TRUE.equals(current.getAutoStopped())
                            && storeTask.isAutoGrabConfig(current)) {
                        scheduleAutoGrab(current);
                    }
                }
            } catch (Exception e) {
                log.error("自动抢单成功但任务停用状态写入失败 configId={}", configId, e);
            }
            return;
        }

        MonitorConfigEntity afterRun = monitoryConfigService.getById(configId);
        if (afterRun == null
                || afterRun.getStatus() != MonitorConfigStatusEnums.ENABLE
                || Boolean.TRUE.equals(afterRun.getAutoStopped())
                || !storeTask.isAutoGrabConfig(afterRun)) {
            cancel(configId);
            return;
        }
        String currentRunId = monitoryConfigService.getAutoGrabRunId(afterRun);
        if (!executingRunId.equals(currentRunId)) {
            log.info("旧自动抢单周期已结束，保留新周期调度 configId={}, executingRunId={}, currentRunId={}",
                    configId, executingRunId, currentRunId);
            scheduleAutoGrab(afterRun);
            return;
        }

        int interval = afterRun.getIntervalMinutes() == null
                ? DEFAULT_AUTO_GRAB_INTERVAL_MINUTES
                : Math.max(1, afterRun.getIntervalMinutes());
        LocalDateTime nextRunAt = SchedulerTime.nowMinute().plusMinutes(interval);
        if (!monitoryConfigService.updateNextRunAt(configId, nextRunAt, executingRunId)) {
            MonitorConfigEntity current = monitoryConfigService.getById(configId);
            if (current != null
                    && current.getStatus() == MonitorConfigStatusEnums.ENABLE
                    && !Boolean.TRUE.equals(current.getAutoStopped())
                    && storeTask.isAutoGrabConfig(current)) {
                scheduleAutoGrab(current);
            }
            return;
        }
        MonitorConfigEntity scheduled = monitoryConfigService.getById(configId);
        if (scheduled != null && scheduled.getStatus() == MonitorConfigStatusEnums.ENABLE) {
            log.info("自动抢单本轮未成功，等待下次检测 configId={}, matched={}, attempted={}, nextRunAt={}, message={}",
                    configId, outcome.matched(), outcome.actionAttempted(), nextRunAt, outcome.message());
            scheduleAutoGrab(scheduled);
        }
    }

    private void stopAutoGrabForUnknownOutcome(Integer configId, TaskExecutionResult outcome) {
        MonitorConfigEntity current = monitoryConfigService.getById(configId);
        if (current == null
                || current.getStatus() != MonitorConfigStatusEnums.ENABLE
                || Boolean.TRUE.equals(current.getAutoStopped())
                || !storeTask.isAutoGrabConfig(current)) {
            cancel(configId);
            return;
        }

        String actionRunId = outcome.actionRunId();
        String currentRunId = monitoryConfigService.getAutoGrabRunId(current);
        if (actionRunId != null && !actionRunId.equals(currentRunId)) {
            log.warn("忽略旧自动抢单 UNKNOWN 结果 configId={}, actionRunId={}, currentRunId={}",
                    configId, actionRunId, currentRunId);
            scheduleAutoGrab(current);
            return;
        }

        String stopRunId = actionRunId == null ? currentRunId : actionRunId;
        try {
            if (!monitoryConfigService.markAutoGrabOutcomeUnknown(configId, stopRunId)) {
                // Do not schedule a same-run retry here. The persisted UNKNOWN
                // claim blocks the bridge even if the recovery sweep sees an
                // enabled row before the fail-stop update can be retried.
                log.error("自动抢单结果未知但停用状态未写入 configId={}, runId={}", configId, stopRunId);
                cancel(configId);
            }
        } catch (Exception e) {
            log.error("自动抢单结果未知但停用状态写入失败 configId={}, runId={}",
                    configId, stopRunId, e);
            cancel(configId);
        }
    }
}
