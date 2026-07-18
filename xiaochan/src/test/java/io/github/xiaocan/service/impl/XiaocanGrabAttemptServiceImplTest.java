package io.github.xiaocan.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import io.github.xiaocan.mapper.NotifyConfigMapper;
import io.github.xiaocan.mapper.XiaocanGrabAttemptMapper;
import io.github.xiaocan.model.XiaocanGrabResult;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.XiaocanGrabAttemptEntity;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class XiaocanGrabAttemptServiceImplTest {

    private XiaocanGrabAttemptServiceImpl service;
    private XiaocanGrabAttemptMapper attemptMapper;
    private NotifyConfigMapper configMapper;

    @BeforeEach
    void setUp() {
        service = new XiaocanGrabAttemptServiceImpl();
        attemptMapper = mock(XiaocanGrabAttemptMapper.class);
        configMapper = mock(NotifyConfigMapper.class);
        ReflectionTestUtils.setField(service, "baseMapper", attemptMapper);
        ReflectionTestUtils.setField(service, "notifyConfigMapper", configMapper);
        when(attemptMapper.updateById(any(XiaocanGrabAttemptEntity.class))).thenReturn(1);
        when(configMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void createdOrderPersistsSuccessAndStopsMonitor() {
        XiaocanGrabAttemptEntity current = pendingAttempt();
        current.setRequestId("monitor-42:123:2:run-1");
        when(attemptMapper.selectForUpdate(42)).thenReturn(current);
        XiaocanGrabResult result = new XiaocanGrabResult();
        result.setSuccess(true);
        result.setPromotionOrderId(9001L);
        result.setMessage("created");

        service.complete(42, 7, "monitor-42:123:2:run-1", "lease", "run-1", result);

        assertEquals(XiaocanGrabAttemptService.STATUS_SUCCESS, current.getStatus());
        assertEquals(9001L, current.getPromotionOrderId());
        assertNull(current.getLeaseUntil());
        ArgumentCaptor<Wrapper<MonitorConfigEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(configMapper).update(isNull(), captor.capture());
        UpdateWrapper<MonitorConfigEntity> update = (UpdateWrapper<MonitorConfigEntity>) captor.getValue();
        String sqlSet = update.getSqlSet();
        assertTrue(sqlSet.contains("status"));
        assertTrue(sqlSet.contains("auto_stopped"));
        assertTrue(sqlSet.contains("next_run_at"));
        assertTrue(update.getSqlSegment().contains("grab_run_id"));
        assertTrue(update.getParamNameValuePairs().containsValue("run-1"));
        assertTrue(update.getParamNameValuePairs().containsValue(true));
    }

    @Test
    void failedAttemptRemainsRetryableAndDoesNotStopMonitor() {
        XiaocanGrabAttemptEntity current = pendingAttempt();
        when(attemptMapper.selectForUpdate(42)).thenReturn(current);
        XiaocanGrabResult result = new XiaocanGrabResult();
        result.setSuccess(false);
        result.setMessage("no quota");

        service.complete(42, 7, "monitor-42:123:2", "lease", "legacy", result);

        assertEquals(XiaocanGrabAttemptService.STATUS_FAILED, current.getStatus());
        assertNull(current.getPromotionOrderId());
        assertNull(current.getLeaseUntil());
        verify(configMapper, never()).update(isNull(), any(Wrapper.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownOutcomePersistsFailStopStateAndDisablesMonitor() {
        XiaocanGrabAttemptEntity current = pendingAttempt();
        current.setRequestId("monitor-42:123:2:run-1");
        when(attemptMapper.selectForUpdate(42)).thenReturn(current);
        XiaocanGrabResult result = new XiaocanGrabResult();
        result.setCode("GRAB_OUTCOME_UNKNOWN");
        result.setOutcomeUnknown(true);
        result.setMessage("bridge timed out after dispatch");

        service.complete(42, 7, "monitor-42:123:2:run-1", "lease", "run-1", result);

        assertEquals(XiaocanGrabAttemptService.STATUS_UNKNOWN, current.getStatus());
        assertNull(current.getLeaseUntil());
        assertEquals("bridge timed out after dispatch", current.getMessage());
        ArgumentCaptor<Wrapper<MonitorConfigEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(configMapper).update(isNull(), captor.capture());
        UpdateWrapper<MonitorConfigEntity> update = (UpdateWrapper<MonitorConfigEntity>) captor.getValue();
        assertTrue(update.getSqlSet().contains("status"));
        assertTrue(update.getSqlSet().contains("next_run_at"));
        assertTrue(update.getSqlSet().contains("remark"));
        assertTrue(update.getParamNameValuePairs().containsValue(false));
        assertTrue(update.getParamNameValuePairs().containsValue(
                XiaocanGrabAttemptService.UNKNOWN_REVIEW_MESSAGE));
    }

    @Test
    void unknownAttemptCannotBeClaimedAgain() {
        XiaocanGrabAttemptEntity current = pendingAttempt();
        current.setStatus(XiaocanGrabAttemptService.STATUS_UNKNOWN);
        current.setMessage("previous outcome unavailable");
        when(attemptMapper.selectForUpdate(42)).thenReturn(current);

        XiaocanGrabAttemptService.Claim claim = service.claim(
                42, 7, 123, 2, "monitor-42:123:2:run-1");

        assertFalse(claim.acquired());
        assertFalse(claim.alreadySucceeded());
        assertTrue(claim.outcomeUnknown());
        assertTrue(claim.message().contains("最近订单"));
        verify(attemptMapper, never()).updateById(any(XiaocanGrabAttemptEntity.class));
        verify(configMapper, never()).update(isNull(), any(Wrapper.class));
    }

    private XiaocanGrabAttemptEntity pendingAttempt() {
        XiaocanGrabAttemptEntity current = new XiaocanGrabAttemptEntity();
        current.setId(1L);
        current.setMonitorConfigId(42);
        current.setUserId(7);
        current.setRequestId("monitor-42:123:2");
        current.setPromotionId(123);
        current.setPlatform(2);
        current.setStatus(XiaocanGrabAttemptService.STATUS_PENDING);
        current.setLeaseToken("lease");
        return current;
    }
}
