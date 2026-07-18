package io.github.xiaocan.tasks;

import io.github.xiaocan.model.StoreExtNotifyConfig;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import io.github.xiaocan.service.MonitoryConfigService;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import io.github.xiaocan.utils.SchedulerTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MonitorCronSchedulerTest {

    private MonitorCronScheduler scheduler;
    private MonitoryConfigService configService;
    private StoreTask storeTask;
    private TaskScheduler taskScheduler;
    private XiaocanGrabAttemptService attemptService;

    @BeforeEach
    void setUp() {
        scheduler = new MonitorCronScheduler();
        configService = mock(MonitoryConfigService.class);
        storeTask = mock(StoreTask.class);
        taskScheduler = mock(TaskScheduler.class);
        attemptService = mock(XiaocanGrabAttemptService.class);
        ReflectionTestUtils.setField(scheduler, "monitoryConfigService", configService);
        ReflectionTestUtils.setField(scheduler, "storeTask", storeTask);
        ReflectionTestUtils.setField(scheduler, "taskScheduler", taskScheduler);
        ReflectionTestUtils.setField(scheduler, "xiaocanGrabAttemptService", attemptService);
    }

    @Test
    void failedRunPersistsIntervalAndSchedulesAnotherOneShot() {
        MonitorConfigEntity config = autoGrabConfig();
        when(configService.getById(42)).thenReturn(config);
        when(configService.getAutoGrabRunId(config)).thenReturn("run-1");
        when(storeTask.isAutoGrabConfig(config)).thenReturn(true);
        when(storeTask.execute(config, true)).thenReturn(TaskExecutionResult.noMatch("not available"));
        doAnswer(invocation -> {
            config.setNextRunAt(invocation.getArgument(1));
            return true;
        }).when(configService).updateNextRunAt(eq(42), any(LocalDateTime.class), eq("run-1"));
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        when(taskScheduler.schedule(any(Runnable.class), any(Instant.class)))
                .thenAnswer(invocation -> future);
        LocalDateTime before = SchedulerTime.nowMinute().plusMinutes(30);

        ReflectionTestUtils.invokeMethod(scheduler, "executeAutoGrab", 42);

        ArgumentCaptor<LocalDateTime> nextRun = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(configService).updateNextRunAt(eq(42), nextRun.capture(), eq("run-1"));
        assertFalse(nextRun.getValue().isBefore(before));
        assertFalse(nextRun.getValue().isAfter(SchedulerTime.nowMinute().plusMinutes(30)));
        verify(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        verify(configService, never()).markAutoGrabSucceeded(eq(42), any());
    }

    @Test
    void createdOrderStopsWithoutSchedulingAnotherRun() {
        MonitorConfigEntity config = autoGrabConfig();
        when(configService.getById(42)).thenReturn(config);
        when(storeTask.isAutoGrabConfig(config)).thenReturn(true);
        when(storeTask.execute(config, true)).thenReturn(
                TaskExecutionResult.matched(1, TaskActionResult.success("created", "run-1"), null));
        when(configService.getAutoGrabRunId(config)).thenReturn("run-1");
        when(configService.markAutoGrabSucceeded(42, "run-1")).thenReturn(true);

        ReflectionTestUtils.invokeMethod(scheduler, "executeAutoGrab", 42);

        verify(configService).markAutoGrabSucceeded(42, "run-1");
        verify(configService, never()).updateNextRunAt(eq(42), any(LocalDateTime.class), any());
        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void unknownOutcomeFailStopsWithoutSchedulingAnotherRun() {
        MonitorConfigEntity config = autoGrabConfig();
        when(configService.getById(42)).thenReturn(config);
        when(storeTask.isAutoGrabConfig(config)).thenReturn(true);
        when(storeTask.execute(config, true)).thenReturn(
                TaskExecutionResult.matched(1,
                        TaskActionResult.unknown("check recent orders", "run-1"), null));
        when(configService.getAutoGrabRunId(config)).thenReturn("run-1");
        when(configService.markAutoGrabOutcomeUnknown(42, "run-1")).thenReturn(true);

        ReflectionTestUtils.invokeMethod(scheduler, "executeAutoGrab", 42);

        verify(configService).markAutoGrabOutcomeUnknown(42, "run-1");
        verify(configService, never()).updateNextRunAt(eq(42), any(LocalDateTime.class), any());
        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void staleOrderFromPreviousRunCannotStopRearmedConfiguration() {
        MonitorConfigEntity previousRun = autoGrabConfig();
        MonitorConfigEntity currentRun = autoGrabConfig();
        currentRun.setGrabRunId("run-2");
        currentRun.setNextRunAt(SchedulerTime.nowMinute());
        when(configService.getById(42)).thenReturn(previousRun, currentRun);
        when(configService.getAutoGrabRunId(currentRun)).thenReturn("run-2");
        when(storeTask.isAutoGrabConfig(any(MonitorConfigEntity.class))).thenReturn(true);
        when(storeTask.execute(previousRun, true)).thenReturn(
                TaskExecutionResult.matched(1, TaskActionResult.success("created", "run-1"), null));
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        when(taskScheduler.schedule(any(Runnable.class), any(Instant.class)))
                .thenAnswer(invocation -> future);

        ReflectionTestUtils.invokeMethod(scheduler, "executeAutoGrab", 42);

        verify(configService, never()).markAutoGrabSucceeded(eq(42), any());
        verify(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void staleFailureCannotPostponeRearmedConfiguration() {
        MonitorConfigEntity previousRun = autoGrabConfig();
        MonitorConfigEntity currentRun = autoGrabConfig();
        currentRun.setGrabRunId("run-2");
        currentRun.setNextRunAt(SchedulerTime.nowMinute());
        when(configService.getById(42)).thenReturn(previousRun, currentRun);
        when(configService.getAutoGrabRunId(previousRun)).thenReturn("run-1");
        when(configService.getAutoGrabRunId(currentRun)).thenReturn("run-2");
        when(storeTask.isAutoGrabConfig(any(MonitorConfigEntity.class))).thenReturn(true);
        when(storeTask.execute(previousRun, true)).thenReturn(TaskExecutionResult.noMatch("old failure"));
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        when(taskScheduler.schedule(any(Runnable.class), any(Instant.class)))
                .thenAnswer(invocation -> future);

        ReflectionTestUtils.invokeMethod(scheduler, "executeAutoGrab", 42);

        verify(configService, never()).updateNextRunAt(eq(42), any(LocalDateTime.class), any());
        verify(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
    }

    private MonitorConfigEntity autoGrabConfig() {
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setAutoGrab(true);
        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setId(42);
        config.setUserId(7);
        config.setType(MonitorTypeEnums.STORE_ACTIVITY);
        config.setStatus(MonitorConfigStatusEnums.ENABLE);
        config.setIntervalMinutes(30);
        config.setAutoStopped(false);
        config.setGrabRunId("run-1");
        config.setExtConfig(com.alibaba.fastjson2.JSON.toJSONString(ext));
        return config;
    }
}
