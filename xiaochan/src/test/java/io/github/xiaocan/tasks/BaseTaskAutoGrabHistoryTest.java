package io.github.xiaocan.tasks;

import io.github.xiaocan.model.StoreInfo;
import io.github.xiaocan.model.entity.LocationEntity;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.TaskExecHistoryEntity;
import io.github.xiaocan.model.entity.UserEntity;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import io.github.xiaocan.service.LocationService;
import io.github.xiaocan.service.StorePushedHistoryService;
import io.github.xiaocan.service.TaskExecHistoryService;
import io.github.xiaocan.service.UserService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BaseTaskAutoGrabHistoryTest {

    @Test
    void failedAutoGrabRemainsVisibleAlongsideSuccessfulAvailabilityNotification() {
        TaskExecHistoryService historyService = mock(TaskExecHistoryService.class);
        LocationService locationService = mock(LocationService.class);
        StorePushedHistoryService pushedHistoryService = mock(StorePushedHistoryService.class);
        UserService userService = mock(UserService.class);

        MonitorConfigEntity config = new MonitorConfigEntity();
        config.setId(42);
        config.setUserId(7);
        config.setLocationId(9L);
        config.setType(MonitorTypeEnums.STORE_ACTIVITY);

        LocationEntity location = new LocationEntity();
        location.setId(9L);
        location.setUserId(7);
        when(locationService.getOptById(9L)).thenReturn(Optional.of(location));

        UserEntity user = new UserEntity();
        user.setId(7);
        when(userService.getById(7)).thenReturn(user);

        StoreInfo candidate = new StoreInfo();
        candidate.setStoreId(100);
        candidate.setPromotionId(200);
        candidate.setName("测试门店");

        BaseTask task = new BaseTask() {
            @Override
            protected List<StoreInfo> fetchStoreInfos(MonitorConfigEntity ignoredConfig,
                                                      TaskExecHistoryEntity ignoredHistory,
                                                      LocationEntity ignoredLocation) {
                return List.of(candidate);
            }

            @Override
            protected List<StoreInfo> filterStoreInfos(MonitorConfigEntity ignoredConfig,
                                                       List<StoreInfo> ignoredStores) {
                return List.of(candidate);
            }

            @Override
            protected TaskActionResult beforeSuccess(MonitorConfigEntity ignoredConfig,
                                                     List<StoreInfo> ignoredStores,
                                                     LocationEntity ignoredLocation) {
                return TaskActionResult.failure("自动抢单未授权当前用户", "run-1");
            }

            @Override
            public void sendMessage(MonitorConfigEntity ignoredConfig,
                                    List<StoreInfo> ignoredStores,
                                    LocationEntity ignoredLocation) {
                // Keep this test read-only: WxPusher is outside the history contract.
            }
        };
        ReflectionTestUtils.setField(task, "taskExecHistoryService", historyService);
        ReflectionTestUtils.setField(task, "locationService", locationService);
        ReflectionTestUtils.setField(task, "storePushedHistoryService", pushedHistoryService);
        ReflectionTestUtils.setField(task, "userService", userService);

        TaskExecutionResult result = task.runSingle(config, true);

        assertTrue(result.matched());
        assertTrue(result.actionAttempted());
        assertEquals("自动抢单未授权当前用户", result.message());
        verify(pushedHistoryService).saveBatch(anyList());

        ArgumentCaptor<TaskExecHistoryEntity> history =
                ArgumentCaptor.forClass(TaskExecHistoryEntity.class);
        verify(historyService).save(history.capture());
        assertTrue(history.getValue().getSuccess());
        assertEquals("自动抢单失败：自动抢单未授权当前用户", history.getValue().getRemark());
    }
}
