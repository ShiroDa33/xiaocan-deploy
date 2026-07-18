package io.github.xiaocan.tasks;

import com.alibaba.fastjson2.JSON;
import io.github.xiaocan.model.StoreExtNotifyConfig;
import io.github.xiaocan.model.StoreInfo;
import io.github.xiaocan.model.XiaocanGrabResult;
import io.github.xiaocan.model.entity.LocationEntity;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.XiaocanGrabAttemptEntity;
import io.github.xiaocan.http.XiaocanMcpClient;
import io.github.xiaocan.service.MonitoryConfigService;
import io.github.xiaocan.service.UserService;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoreTaskTest {

    @Test
    void autoGrabFiltersOnlyTheConfiguredPlatform() {
        StoreTask task = new StoreTask();

        StoreInfo configured = store(1, 2, 20, 10);
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setStoreInfo(configured);
        ext.setAutoGrab(true);
        ext.setPlatform(2);

        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setType(io.github.xiaocan.model.enums.MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(JSON.toJSONString(ext));

        List<StoreInfo> result = task.filterStoreInfos(config, List.of(
                store(1, 1, 20, 10),
                store(1, 2, 20, 10)
        ));

        assertEquals(1, result.size());
        assertEquals(2, result.get(0).getType());
    }

    @Test
    void legacyMonitorKeepsExistingMultiPlatformMatching() {
        StoreTask task = new StoreTask();
        StoreInfo configured = store(1, 2, 20, 10);
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setStoreInfo(configured);
        ext.setAutoGrab(false);

        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setType(io.github.xiaocan.model.enums.MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(JSON.toJSONString(ext));

        List<StoreInfo> result = task.filterStoreInfos(config, List.of(
                store(1, 1, 20, 10),
                store(1, 2, 20, 10)
        ));

        assertEquals(2, result.size());
    }

    @Test
    void autoGrabOnlyStopsAfterAnOrderIsCreated() {
        StoreTask task = new StoreTask();
        MonitoryConfigService configService = mock(MonitoryConfigService.class);
        ReflectionTestUtils.setField(task, "monitoryConfigService", configService);

        StoreInfo configured = store(1, 2, 20, 10);
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setStoreInfo(configured);
        ext.setAutoGrab(true);
        ext.setPlatform(2);

        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setId(42);
        config.setType(io.github.xiaocan.model.enums.MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(JSON.toJSONString(ext));

        task.afterSuccess(config, List.of(configured), TaskActionResult.failure("bridge unavailable"));
        verify(configService, never()).markAutoGrabSucceeded(eq(42), anyString());

        task.afterSuccess(config, List.of(configured), TaskActionResult.success("created"));
        verify(configService, never()).markAutoGrabSucceeded(eq(42), anyString());
    }

    @Test
    void autoGrabRejectsActivitiesWithoutAUsableWindow() {
        StoreTask task = new StoreTask();
        StoreInfo configured = store(1, 2, 20, 10);
        configured.setStartTime("");
        configured.setEndTime("");
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setStoreInfo(configured);
        ext.setAutoGrab(true);
        ext.setPlatform(2);

        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setType(io.github.xiaocan.model.enums.MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(JSON.toJSONString(ext));

        assertTrue(task.filterStoreInfos(config, List.of(configured)).isEmpty());
    }

    @Test
    void autoGrabUsesOneStableClaimAndOneMcpCallPerCandidate() {
        StoreTask task = new StoreTask();
        XiaocanMcpClient mcp = mock(XiaocanMcpClient.class);
        XiaocanGrabAttemptService attempts = mock(XiaocanGrabAttemptService.class);
        UserService users = mock(UserService.class);
        MonitoryConfigService configService = mock(MonitoryConfigService.class);
        ReflectionTestUtils.setField(task, "xiaocanMcpClient", mcp);
        ReflectionTestUtils.setField(task, "xiaocanGrabAttemptService", attempts);
        ReflectionTestUtils.setField(task, "userService", users);
        ReflectionTestUtils.setField(task, "monitoryConfigService", configService);

        StoreInfo candidate = store(1, 2, 20, 10);
        candidate.setPromotionId(123);
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setStoreInfo(candidate);
        ext.setAutoGrab(true);
        ext.setPlatform(2);
        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setId(42);
        config.setUserId(7);
        config.setType(io.github.xiaocan.model.enums.MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(JSON.toJSONString(ext));
        when(configService.getAutoGrabRunId(config)).thenReturn("run-1");
        LocationEntity location = new LocationEntity();
        location.setUserId(7);

        XiaocanGrabAttemptService.Claim claim = new XiaocanGrabAttemptService.Claim(
                true, false, false, "monitor-42:123:2:run-1", "lease", null, null);
        when(attempts.claim(42, 7, 123, 2, "monitor-42:123:2:run-1")).thenReturn(claim);
        XiaocanGrabResult grab = new XiaocanGrabResult();
        grab.setSuccess(true);
        grab.setPromotionId(123);
        grab.setPromotionOrderId(99L);
        when(mcp.grabOrder("monitor-42:123:2:run-1", candidate, location, 2, 7)).thenReturn(grab);

        TaskActionResult result = task.beforeSuccess(config, List.of(candidate), location);

        assertTrue(result.orderCreated());
        assertEquals("run-1", result.runId());
        verify(mcp).grabOrder("monitor-42:123:2:run-1", candidate, location, 2, 7);
        verify(attempts).complete(42, 7, "monitor-42:123:2:run-1", "lease", "run-1", grab);
    }

    @Test
    void unknownClaimNeverCallsTheRealBridgeAgain() {
        StoreTask task = new StoreTask();
        XiaocanMcpClient mcp = mock(XiaocanMcpClient.class);
        XiaocanGrabAttemptService attempts = mock(XiaocanGrabAttemptService.class);
        MonitoryConfigService configService = mock(MonitoryConfigService.class);
        ReflectionTestUtils.setField(task, "xiaocanMcpClient", mcp);
        ReflectionTestUtils.setField(task, "xiaocanGrabAttemptService", attempts);
        ReflectionTestUtils.setField(task, "monitoryConfigService", configService);

        StoreInfo candidate = store(1, 2, 20, 10);
        candidate.setPromotionId(123);
        StoreExtNotifyConfig ext = new StoreExtNotifyConfig();
        ext.setStoreInfo(candidate);
        ext.setAutoGrab(true);
        ext.setPlatform(2);
        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setId(42);
        config.setUserId(7);
        config.setType(io.github.xiaocan.model.enums.MonitorTypeEnums.STORE_ACTIVITY);
        config.setExtConfig(JSON.toJSONString(ext));
        when(configService.getAutoGrabRunId(config)).thenReturn("run-1");
        LocationEntity location = new LocationEntity();
        location.setUserId(7);
        XiaocanGrabAttemptEntity unknown = new XiaocanGrabAttemptEntity();
        unknown.setRequestId("monitor-42:123:2:run-1");
        unknown.setStatus(XiaocanGrabAttemptService.STATUS_UNKNOWN);
        when(attempts.claim(42, 7, 123, 2, "monitor-42:123:2:run-1"))
                .thenReturn(XiaocanGrabAttemptService.Claim.unknown(unknown));

        TaskActionResult result = task.beforeSuccess(config, List.of(candidate), location);

        assertTrue(result.outcomeUnknown());
        assertTrue(result.message().contains("最近订单"));
        verify(mcp, never()).grabOrder(anyString(), eq(candidate), eq(location), eq(2), eq(7));
    }

    private StoreInfo store(int storeId, int type, int price, int rebate) {
        StoreInfo info = new StoreInfo();
        info.setStoreId(storeId);
        info.setType(type);
        info.setName("测试门店");
        info.setLeftNumber(1);
        info.setPrice(BigDecimal.valueOf(price));
        info.setRebatePrice(BigDecimal.valueOf(rebate));
        info.setStartTime("00:00");
        info.setEndTime("23:59");
        return info;
    }
}
