package io.github.xiaocan.service.impl;

import com.baomidou.mybatisplus.extension.conditions.update.LambdaUpdateChainWrapper;
import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import io.github.xiaocan.model.StoreExtNotifyConfig;
import io.github.xiaocan.model.StoreInfo;
import io.github.xiaocan.model.dto.monitorConfigDTO;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.UserEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import io.github.xiaocan.config.BusinessException;
import io.github.xiaocan.service.UserService;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import io.github.xiaocan.tasks.MonitorCronScheduler;
import io.github.xiaocan.utils.SchedulerTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;

class MonitoryConfigServiceImplTest {

    private MonitoryConfigServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new MonitoryConfigServiceImpl();
    }

    @Test
    void autoGrabWithoutCronStartsNowAndDefaultsToThirtyMinutes() {
        monitorConfigDTO dto = autoGrabDto();
        dto.setCron(null);
        dto.setStartAt(null);
        dto.setIntervalMinutes(null);
        LocalDateTime before = SchedulerTime.nowMinute();

        MonitorConfigEntity saved = new MonitorConfigEntity();
        saved.setStatus(MonitorConfigStatusEnums.ENABLE);
        ReflectionTestUtils.invokeMethod(service, "normalizeAutoGrabSchedule", dto, saved, true, false);
        LocalDateTime after = SchedulerTime.nowMinute();
        assertNull(dto.getCron());
        assertEquals(30, dto.getIntervalMinutes());
        assertFalse(saved.getNextRunAt().isBefore(before));
        assertFalse(saved.getNextRunAt().isAfter(after));
        assertEquals(dto.getStartAt(), saved.getNextRunAt());
        assertFalse(Boolean.TRUE.equals(saved.getAutoStopped()));
    }

    @Test
    void autoGrabFutureStartIsTruncatedToTheConfiguredMinute() {
        monitorConfigDTO dto = autoGrabDto();
        LocalDateTime future = SchedulerTime.now().plusHours(2).withSecond(47).withNano(123);
        dto.setStartAt(future);
        dto.setIntervalMinutes(5);

        MonitorConfigEntity saved = new MonitorConfigEntity();
        saved.setStatus(MonitorConfigStatusEnums.ENABLE);
        ReflectionTestUtils.invokeMethod(service, "normalizeAutoGrabSchedule", dto, saved, true, false);
        LocalDateTime expected = future.truncatedTo(ChronoUnit.MINUTES);
        assertEquals(expected, dto.getStartAt());
        assertEquals(expected, saved.getNextRunAt());
        assertEquals(5, dto.getIntervalMinutes());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void manuallyEnablingStoppedAutoGrabClearsLedgerAndSchedulesNow() {
        MonitoryConfigServiceImpl service = spy(new MonitoryConfigServiceImpl());
        UserService userService = mock(UserService.class);
        XiaocanGrabAttemptService attemptService = mock(XiaocanGrabAttemptService.class);
        MonitorCronScheduler scheduler = mock(MonitorCronScheduler.class);
        LambdaUpdateChainWrapper<MonitorConfigEntity> update = mock(LambdaUpdateChainWrapper.class);
        LambdaQueryChainWrapper<MonitorConfigEntity> query = mock(LambdaQueryChainWrapper.class);
        ReflectionTestUtils.setField(service, "userService", userService);
        ReflectionTestUtils.setField(service, "xiaocanGrabAttemptService", attemptService);
        ReflectionTestUtils.setField(service, "monitorCronScheduler", scheduler);
        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setId(42);
        config.setUserId(7);
        config.setStatus(MonitorConfigStatusEnums.DISABLE);
        config.setAutoStopped(true);
        config.setGrabRunId("run-1");
        config.setType(MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(com.alibaba.fastjson2.JSON.toJSONString(autoGrabDto().getStoreExtNotifyConfig()));
        UserEntity user = new UserEntity();
        user.setId(7);
        when(userService.getByCurrentRequest()).thenReturn(user);
        doReturn(config).when(service).getById(42);
        doReturn(update).when(service).lambdaUpdate();
        doReturn(query).when(service).lambdaQuery();
        when(update.eq(any(), any())).thenReturn(update);
        when(update.set(any(), any())).thenReturn(update);
        when(update.update()).thenReturn(true);
        when(query.eq(any(), any())).thenReturn(query);
        when(query.list()).thenReturn(List.of());
        LocalDateTime before = SchedulerTime.nowMinute();

        service.toggleStatusForCurrentUser(42, MonitorConfigStatusEnums.ENABLE);

        verify(attemptService).reset(42);
        verify(update).set(any(), eq(false));
        ArgumentCaptor<Object> values = ArgumentCaptor.forClass(Object.class);
        verify(update, org.mockito.Mockito.atLeast(3)).set(any(), values.capture());
        assertTrue(values.getAllValues().stream()
                .filter(LocalDateTime.class::isInstance)
                .map(LocalDateTime.class::cast)
                .anyMatch(value -> !value.isBefore(before) && !value.isAfter(SchedulerTime.nowMinute())));
        assertTrue(values.getAllValues().stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .anyMatch(value -> value.length() == 36 && !"run-1".equals(value)));
        verify(update).update();
        verify(scheduler).refresh(42);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void manuallyEnablingRejectsSameStoreAndPlatformWhenPromotionChanged() {
        MonitoryConfigServiceImpl service = spy(new MonitoryConfigServiceImpl());
        UserService userService = mock(UserService.class);
        XiaocanGrabAttemptService attemptService = mock(XiaocanGrabAttemptService.class);
        MonitorCronScheduler scheduler = mock(MonitorCronScheduler.class);
        LambdaUpdateChainWrapper<MonitorConfigEntity> update = mock(LambdaUpdateChainWrapper.class);
        LambdaQueryChainWrapper<MonitorConfigEntity> query = mock(LambdaQueryChainWrapper.class);
        ReflectionTestUtils.setField(service, "userService", userService);
        ReflectionTestUtils.setField(service, "xiaocanGrabAttemptService", attemptService);
        ReflectionTestUtils.setField(service, "monitorCronScheduler", scheduler);

        MonitorConfigEntity disabled = autoGrabEntity(42, MonitorConfigStatusEnums.DISABLE);
        MonitorConfigEntity duplicate = autoGrabEntity(43, MonitorConfigStatusEnums.ENABLE);
        StoreExtNotifyConfig duplicateExt = com.alibaba.fastjson2.JSON.parseObject(
                duplicate.getExtConfig(), StoreExtNotifyConfig.class);
        duplicateExt.getStoreInfo().setPromotionId(3003);
        duplicate.setExtConfig(com.alibaba.fastjson2.JSON.toJSONString(duplicateExt));
        UserEntity user = new UserEntity();
        user.setId(7);
        when(userService.getByCurrentRequest()).thenReturn(user);
        doReturn(disabled).when(service).getById(42);
        doReturn(update).when(service).lambdaUpdate();
        doReturn(query).when(service).lambdaQuery();
        when(update.eq(any(), any())).thenReturn(update);
        when(update.set(any(), any())).thenReturn(update);
        when(query.eq(any(), any())).thenReturn(query);
        when(query.list()).thenReturn(List.of(duplicate));

        assertThrows(BusinessException.class,
                () -> service.toggleStatusForCurrentUser(42, MonitorConfigStatusEnums.ENABLE));

        verify(attemptService, never()).reset(42);
        verify(update, never()).update();
        verify(scheduler, never()).refresh(42);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void deletingConfigNotOwnedByCurrentUserDoesNotCancelItsSchedule() {
        MonitoryConfigServiceImpl service = spy(new MonitoryConfigServiceImpl());
        UserService userService = mock(UserService.class);
        MonitorCronScheduler scheduler = mock(MonitorCronScheduler.class);
        LambdaUpdateChainWrapper<MonitorConfigEntity> update = mock(LambdaUpdateChainWrapper.class);
        ReflectionTestUtils.setField(service, "userService", userService);
        ReflectionTestUtils.setField(service, "monitorCronScheduler", scheduler);

        UserEntity user = new UserEntity();
        user.setId(7);
        when(userService.getByCurrentRequest()).thenReturn(user);
        doReturn(update).when(service).lambdaUpdate();
        when(update.eq(any(), any())).thenReturn(update);
        when(update.remove()).thenReturn(false);

        assertThrows(BusinessException.class, () -> service.deleteById(42));

        verify(update).eq(any(), eq(7));
        verify(scheduler, never()).cancel(42);
    }

    private MonitorConfigEntity autoGrabEntity(int id, MonitorConfigStatusEnums status) {
        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setId(id);
        config.setUserId(7);
        config.setStatus(status);
        config.setAutoStopped(status == MonitorConfigStatusEnums.DISABLE);
        config.setType(MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(com.alibaba.fastjson2.JSON.toJSONString(autoGrabDto().getStoreExtNotifyConfig()));
        return config;
    }

    private monitorConfigDTO autoGrabDto() {
        StoreInfo store = new StoreInfo();
        store.setStoreId(1001);
        store.setPromotionId(2002);
        store.setType(2);
        store.setName("测试门店");
        store.setPrice(BigDecimal.valueOf(20));
        store.setRebatePrice(BigDecimal.TEN);
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setStoreInfo(store);
        ext.setAutoGrab(true);
        ext.setPlatform(2);

        monitorConfigDTO dto = new monitorConfigDTO();
        dto.setType(MonitorTypeEnums.STORE_ACTIVITY);
        dto.setLocationId(9L);
        dto.setStoreExtNotifyConfig(ext);
        return dto;
    }
}
