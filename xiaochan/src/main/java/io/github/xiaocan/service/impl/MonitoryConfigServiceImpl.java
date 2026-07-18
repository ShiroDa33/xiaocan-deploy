package io.github.xiaocan.service.impl;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import io.github.xiaocan.config.BusinessException;
import io.github.xiaocan.mapper.NotifyConfigMapper;
import io.github.xiaocan.model.MinimumPayExtNotifyConfig;
import io.github.xiaocan.model.StoreExtNotifyConfig;
import io.github.xiaocan.model.StoreKeywordExtNotifyConfig;
import io.github.xiaocan.constant.StorePlatformEnum;
import io.github.xiaocan.model.dto.monitorConfigDTO;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.UserEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import io.github.xiaocan.model.vo.NotifyConfigVO;
import io.github.xiaocan.service.MonitoryConfigService;
import io.github.xiaocan.service.LocationService;
import io.github.xiaocan.service.UserService;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import io.github.xiaocan.utils.SchedulerTime;
import io.github.xiaocan.utils.AutoGrabRequestId;
import io.github.xiaocan.tasks.MonitorCronScheduler;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * 通知服务实现类
 *
 * @author xiaochan
 */
@Slf4j
@Service
public class MonitoryConfigServiceImpl extends ServiceImpl<NotifyConfigMapper, MonitorConfigEntity> implements MonitoryConfigService {

    private static final int DEFAULT_AUTO_GRAB_INTERVAL_MINUTES = 30;
    private static final int MAX_AUTO_GRAB_INTERVAL_MINUTES = 1440;

    @Resource
    private UserService userService;
    @Resource
    private LocationService locationService;
    @Resource
    @Lazy
    private MonitorCronScheduler monitorCronScheduler;
    @Resource
    private XiaocanGrabAttemptService xiaocanGrabAttemptService;

    @Override
    public List<NotifyConfigVO> listByUserId() {
        return this.lambdaQuery()
                .eq(MonitorConfigEntity::getUserId, userService.getByCurrentRequest().getId())
                .list().stream().map(entity->{
                    NotifyConfigVO vo = new NotifyConfigVO();
                    BeanUtils.copyProperties(entity, vo);
                    if (entity.getType() == MonitorTypeEnums.STORE_ACTIVITY) {
                        StoreExtNotifyConfig ext = normalizeStoreExtConfig(
                                JSONObject.parseObject(entity.getExtConfig(), StoreExtNotifyConfig.class));
                        vo.setStoreExtNotifyConfig(ext);
                    } else if (entity.getType() == MonitorTypeEnums.STORE_KEYWORD) {
                        vo.setStoreKeywordExtNotifyConfig(JSONObject.parseObject(entity.getExtConfig(), StoreKeywordExtNotifyConfig.class));
                    } else {
                        vo.setMinimumPayExtNotifyConfig(JSONObject.parseObject(entity.getExtConfig(), MinimumPayExtNotifyConfig.class));
                    }
                    return vo;
        }).toList();
    }

    @Override
    public List<MonitorConfigEntity> list(MonitorTypeEnums type, MonitorConfigStatusEnums enums) {
        return this.lambdaQuery()
                .eq(MonitorConfigEntity::getType, type)
                .eq(MonitorConfigEntity::getStatus, enums)
                .list();
    }

    @Override
    public List<MonitorConfigEntity> listAllWithCron(MonitorConfigStatusEnums status) {
        return this.lambdaQuery()
                .eq(MonitorConfigEntity::getStatus, status)
                .isNotNull(MonitorConfigEntity::getCron)
                .ne(MonitorConfigEntity::getCron, "")
                .list().stream()
                .filter(config -> !isAutoGrabConfig(config))
                .toList();
    }

    @Override
    public List<MonitorConfigEntity> listWithoutCron(MonitorTypeEnums type, MonitorConfigStatusEnums enums) {
        return this.lambdaQuery()
                .eq(MonitorConfigEntity::getType, type)
                .eq(MonitorConfigEntity::getStatus, enums)
                .apply("(cron IS NULL OR cron = '')")
                .list();
    }

    @Override
    public List<MonitorConfigEntity> listWithoutCron(List<MonitorTypeEnums> types, MonitorConfigStatusEnums enums) {
        return this.lambdaQuery()
                .in(MonitorConfigEntity::getType, types)
                .eq(MonitorConfigEntity::getStatus, enums)
                .apply("(cron IS NULL OR cron = '')")
                .list();
    }

    @Override
    public List<MonitorConfigEntity> listAutoGrab(MonitorConfigStatusEnums status) {
        return this.lambdaQuery()
                .eq(MonitorConfigEntity::getType, MonitorTypeEnums.STORE_ACTIVITY)
                .eq(MonitorConfigEntity::getStatus, status)
                .list().stream()
                .filter(this::isAutoGrabConfig)
                .toList();
    }

    @Override
    public synchronized void addUpdateConfig(monitorConfigDTO dto) {
        log.info("保存通知配置 user request, configId={}, type={}", dto.getId(), dto.getType());
        UserEntity user = userService.getByCurrentRequest();
        var location = locationService.getOptById(dto.getLocationId())
                .orElseThrow(() -> new BusinessException("位置信息不存在"));
        if (!user.getId().equals(location.getUserId())) {
            throw new BusinessException("无权使用该位置信息");
        }
        MonitorConfigEntity entity;
        boolean creating = dto.getId() == null;
        boolean previouslyAutoGrab = false;
        if (dto.getId() != null) {
            entity = getById(dto.getId());
            if (entity == null || !entity.getUserId().equals(user.getId())) {
                throw new BusinessException("无权修改该通知配置");
            }
            previouslyAutoGrab = isAutoGrabConfig(entity);
        }else{
            entity = new MonitorConfigEntity();
            entity.setUserId(user.getId());
            entity.setStatus(MonitorConfigStatusEnums.ENABLE);
        }

        StoreExtNotifyConfig storeExt = null;
        boolean autoGrabTargetChanged = false;
        if (dto.getType() == MonitorTypeEnums.STORE_ACTIVITY) {
            storeExt = normalizeStoreExtConfig(dto.getStoreExtNotifyConfig());
            validateStoreExtConfig(storeExt);
            autoGrabTargetChanged = previouslyAutoGrab && isAutoGrabTargetChanged(entity, storeExt);
        }
        boolean autoGrab = storeExt != null && Boolean.TRUE.equals(storeExt.getAutoGrab());

        if (autoGrab) {
            ensureAutoGrabRunId(entity, creating, previouslyAutoGrab, autoGrabTargetChanged);
            rejectDuplicateAutoGrab(user.getId(), entity.getId(), storeExt);
            normalizeAutoGrabSchedule(dto, entity, creating, previouslyAutoGrab);
        } else {
            validateLegacySchedule(dto);
        }

        BeanUtils.copyProperties(dto, entity, "id");
        if (autoGrab) {
            // Automatic grabbing owns a one-shot start + retry interval schedule.
            entity.setCron(null);
            entity.setStartHour(null);
            entity.setEndHour(null);
            entity.setWeeks(null);
        } else {
            entity.setStartAt(null);
            entity.setNextRunAt(null);
            entity.setAutoStopped(false);
            entity.setGrabRunId(null);
        }

        if (dto.getType() == MonitorTypeEnums.STORE_ACTIVITY) {
            entity.setExtConfig(JSONObject.toJSONString(storeExt));
        } else if (dto.getType() == MonitorTypeEnums.STORE_KEYWORD) {
            entity.setExtConfig(JSONObject.toJSONString(dto.getStoreKeywordExtNotifyConfig()));
        } else {
            entity.setExtConfig(JSONObject.toJSONString(dto.getMinimumPayExtNotifyConfig()));
        }
        saveOrUpdate(entity);
        if (autoGrab && (creating || !previouslyAutoGrab || autoGrabTargetChanged)) {
            xiaocanGrabAttemptService.reset(entity.getId());
        } else if (!autoGrab) {
            // Do not carry a stale SUCCESS ledger through a later conversion
            // back to automatic grabbing.
            xiaocanGrabAttemptService.reset(entity.getId());
        }
        // 配置变更后刷新 cron 调度
        monitorCronScheduler.refresh(entity.getId());
    }

    private void normalizeAutoGrabSchedule(monitorConfigDTO dto,
                                           MonitorConfigEntity entity,
                                           boolean creating,
                                           boolean previouslyAutoGrab) {
        int interval = dto.getIntervalMinutes() == null
                ? (entity.getIntervalMinutes() == null
                    ? DEFAULT_AUTO_GRAB_INTERVAL_MINUTES
                    : entity.getIntervalMinutes())
                : dto.getIntervalMinutes();
        if (interval < 1 || interval > MAX_AUTO_GRAB_INTERVAL_MINUTES) {
            throw new BusinessException("检测间隔必须在1到1440分钟之间");
        }

        LocalDateTime now = SchedulerTime.nowMinute();
        LocalDateTime startAt = dto.getStartAt();
        if (startAt == null) {
            // Null has one consistent API meaning: start immediately. The UI
            // sends the existing value when it wants to preserve a future
            // start, and sends null when the user clears it.
            startAt = now;
        }
        startAt = startAt.truncatedTo(ChronoUnit.MINUTES);
        dto.setStartAt(startAt);
        dto.setIntervalMinutes(interval);

        if (creating || !previouslyAutoGrab) {
            entity.setAutoStopped(false);
            entity.setNextRunAt(startAt.isAfter(now) ? startAt : now);
        } else if (entity.getStatus() == MonitorConfigStatusEnums.ENABLE) {
            // An explicit changed start time re-arms the next run; otherwise keep
            // an already-persisted retry deadline.
            if (dto.getStartAt() != null && !startAt.equals(entity.getStartAt())) {
                entity.setNextRunAt(startAt.isAfter(now) ? startAt : now);
            } else if (entity.getNextRunAt() == null) {
                entity.setNextRunAt(startAt.isAfter(now) ? startAt : now);
            }
        } else {
            entity.setNextRunAt(null);
        }
    }

    private void ensureAutoGrabRunId(MonitorConfigEntity entity,
                                     boolean creating,
                                     boolean previouslyAutoGrab,
                                     boolean targetChanged) {
        if (entity == null) {
            return;
        }
        if (creating || !previouslyAutoGrab || targetChanged
                || !StringUtils.hasText(entity.getGrabRunId())) {
            entity.setGrabRunId(UUID.randomUUID().toString());
        }
    }

    private void validateLegacySchedule(monitorConfigDTO dto) {
        String cron = dto.getCron();
        if (StringUtils.hasText(cron)) {
            String trimmedCron = cron.trim();
            if (!CronExpression.isValidExpression(trimmedCron)) {
                throw new BusinessException("cron 表达式格式不正确");
            }
            dto.setCron(trimmedCron);
            return;
        }
        dto.setCron(null);
        if (dto.getStartHour() == null || dto.getEndHour() == null || !StringUtils.hasText(dto.getWeeks())) {
            throw new BusinessException("未填写 cron 表达式时，开始时间、结束时间、运行星期必须填写");
        }
    }

    private StoreExtNotifyConfig normalizeStoreExtConfig(StoreExtNotifyConfig ext) {
        if (ext == null) {
            return null;
        }
        if (ext.getAutoGrab() == null) {
            ext.setAutoGrab(false);
        }
        if (ext.getPlatform() == null && ext.getStoreInfo() != null) {
            ext.setPlatform(ext.getStoreInfo().getType());
        }
        return ext;
    }

    private Integer resolveConfiguredPlatform(StoreExtNotifyConfig ext) {
        if (ext == null) {
            return null;
        }
        return ext.getPlatform() != null
                ? ext.getPlatform()
                : ext.getStoreInfo() == null ? null : ext.getStoreInfo().getType();
    }

    private boolean isAutoGrabConfig(MonitorConfigEntity config) {
        if (config == null || config.getType() != MonitorTypeEnums.STORE_ACTIVITY
                || !StringUtils.hasText(config.getExtConfig())) {
            return false;
        }
        try {
            StoreExtNotifyConfig ext = JSONObject.parseObject(config.getExtConfig(), StoreExtNotifyConfig.class);
            return ext != null && Boolean.TRUE.equals(ext.getAutoGrab());
        } catch (Exception e) {
            log.warn("解析自动抢单配置失败 configId={}", config.getId());
            return false;
        }
    }

    /**
     * Returns the activation-cycle identifier used by the scheduler and the
     * MCP idempotency key. Old rows without the optional JSON field use a
     * stable legacy value until the user edits or re-enables them.
     */
    public String getAutoGrabRunId(MonitorConfigEntity config) {
        return config != null && StringUtils.hasText(config.getGrabRunId())
                ? config.getGrabRunId()
                : "legacy";
    }

    private boolean isAutoGrabTargetChanged(MonitorConfigEntity entity, StoreExtNotifyConfig next) {
        if (entity == null || next == null || next.getStoreInfo() == null) {
            return true;
        }
        try {
            StoreExtNotifyConfig previous = JSONObject.parseObject(entity.getExtConfig(), StoreExtNotifyConfig.class);
            if (previous == null || previous.getStoreInfo() == null) {
                return true;
            }
            return !java.util.Objects.equals(previous.getStoreInfo().getPromotionId(), next.getStoreInfo().getPromotionId())
                    || !java.util.Objects.equals(previous.getStoreInfo().getStoreId(), next.getStoreInfo().getStoreId())
                    || !java.util.Objects.equals(resolveConfiguredPlatform(previous), resolveConfiguredPlatform(next));
        } catch (Exception e) {
            return true;
        }
    }

    private void validateStoreExtConfig(StoreExtNotifyConfig ext) {
        if (ext == null || !Boolean.TRUE.equals(ext.getAutoGrab())) {
            return;
        }
        if (ext.getStoreInfo() == null) {
            throw new BusinessException("自动抢单需要指定门店活动");
        }
        if (ext.getStoreInfo().getStoreId() == null || ext.getStoreInfo().getStoreId() <= 0) {
            throw new BusinessException("自动抢单需要有效的门店ID");
        }
        if (ext.getStoreInfo().getPromotionId() == null || ext.getStoreInfo().getPromotionId() <= 0) {
            throw new BusinessException("自动抢单需要有效的活动ID");
        }
        if (StorePlatformEnum.getByType(ext.getPlatform() == null ? 0 : ext.getPlatform())
                == StorePlatformEnum.UNKNOWN) {
                throw new BusinessException("自动抢单平台不正确");
        }
    }

    private void rejectDuplicateAutoGrab(Integer userId, Integer editingId, StoreExtNotifyConfig next) {
        if (next == null || next.getStoreInfo() == null) {
            return;
        }
        boolean duplicate = lambdaQuery()
                .eq(MonitorConfigEntity::getUserId, userId)
                .eq(MonitorConfigEntity::getType, MonitorTypeEnums.STORE_ACTIVITY)
                .eq(MonitorConfigEntity::getStatus, MonitorConfigStatusEnums.ENABLE)
                .list().stream()
                .filter(config -> !java.util.Objects.equals(config.getId(), editingId))
                .filter(this::isAutoGrabConfig)
                .map(config -> JSONObject.parseObject(config.getExtConfig(), StoreExtNotifyConfig.class))
                .filter(existing -> existing != null && existing.getStoreInfo() != null)
                .anyMatch(existing -> java.util.Objects.equals(existing.getStoreInfo().getStoreId(), next.getStoreInfo().getStoreId())
                        && java.util.Objects.equals(resolveConfiguredPlatform(existing), resolveConfiguredPlatform(next)));
        if (duplicate) {
            throw new BusinessException("该门店活动的平台已经存在启用中的自动抢单任务");
        }
    }

    @Override
    public void updateConfig(int id, MonitorConfigStatusEnums statusEnums, String remark) {
        var update = this.lambdaUpdate()
                .eq(MonitorConfigEntity::getId, id)
                .set(MonitorConfigEntity::getStatus, statusEnums)
                .set(MonitorConfigEntity::getRemark, remark);
        if (statusEnums == MonitorConfigStatusEnums.DISABLE) {
            update.set(MonitorConfigEntity::getNextRunAt, null);
        }
        update.update();
        monitorCronScheduler.refresh(id);
    }

    @Override
    public void deleteById(Integer configId) {
        Integer currentUserId = userService.getByCurrentRequest().getId();
        boolean removed = this.lambdaUpdate()
                .eq(MonitorConfigEntity::getId, configId)
                .eq(MonitorConfigEntity::getUserId, currentUserId)
                .remove();
        if (!removed) {
            throw new BusinessException("无权删除该通知配置");
        }
        monitorCronScheduler.cancel(configId);
    }

    @Override
    public void deleteByLocationId(Integer locationId) {
        // 先取消相关调度任务
        this.lambdaQuery()
                .eq(MonitorConfigEntity::getLocationId, locationId)
                .list()
                .forEach(config -> monitorCronScheduler.cancel(config.getId()));
        this.lambdaUpdate()
                .eq(MonitorConfigEntity::getLocationId, locationId)
                .remove();
    }

    @Override
    public void toggleStatus(Integer configId, MonitorConfigStatusEnums status) {
        this.lambdaUpdate()
                .eq(MonitorConfigEntity::getId, configId)
                .set(MonitorConfigEntity::getStatus, status)
                .update();
        monitorCronScheduler.refresh(configId);
    }

    @Override
    public synchronized void toggleStatusForCurrentUser(Integer configId, MonitorConfigStatusEnums status) {
        UserEntity user = userService.getByCurrentRequest();
        MonitorConfigEntity config = getById(configId);
        if (config == null || !user.getId().equals(config.getUserId())) {
            throw new BusinessException("无权操作该通知配置");
        }

        var update = this.lambdaUpdate()
                .eq(MonitorConfigEntity::getId, configId)
                .eq(MonitorConfigEntity::getUserId, user.getId())
                .set(MonitorConfigEntity::getStatus, status);
        if (isAutoGrabConfig(config)) {
            if (status == MonitorConfigStatusEnums.ENABLE) {
                StoreExtNotifyConfig ext = normalizeStoreExtConfig(
                        JSONObject.parseObject(config.getExtConfig(), StoreExtNotifyConfig.class));
                validateStoreExtConfig(ext);
                rejectDuplicateAutoGrab(user.getId(), configId, ext);
                xiaocanGrabAttemptService.reset(configId);
                update.set(MonitorConfigEntity::getAutoStopped, false)
                        .set(MonitorConfigEntity::getNextRunAt,
                                SchedulerTime.nowMinute())
                        .set(MonitorConfigEntity::getRemark, "用户手动启用")
                        .set(MonitorConfigEntity::getGrabRunId, UUID.randomUUID().toString());
            } else {
                update.set(MonitorConfigEntity::getNextRunAt, null)
                        .set(MonitorConfigEntity::getRemark, "用户手动停用");
            }
        }
        boolean updated = update.update();
        if (!updated) {
            throw new BusinessException("无权操作该通知配置");
        }
        monitorCronScheduler.refresh(configId);
    }

    @Override
    public boolean updateNextRunAt(Integer configId, LocalDateTime nextRunAt, String runId) {
        var update = this.lambdaUpdate()
                .eq(MonitorConfigEntity::getId, configId)
                .eq(MonitorConfigEntity::getStatus, MonitorConfigStatusEnums.ENABLE);
        if (runId == null || runId.isBlank() || AutoGrabRequestId.LEGACY_RUN_ID.equals(runId)) {
            update.and(wrapper -> wrapper.isNull(MonitorConfigEntity::getGrabRunId)
                    .or().eq(MonitorConfigEntity::getGrabRunId, ""));
        } else {
            update.eq(MonitorConfigEntity::getGrabRunId, runId);
        }
        return update
                .set(MonitorConfigEntity::getNextRunAt, nextRunAt)
                .update();
    }

    @Override
    public boolean markAutoGrabSucceeded(Integer configId, String runId) {
        var update = this.lambdaUpdate()
                .eq(MonitorConfigEntity::getId, configId)
                .eq(MonitorConfigEntity::getStatus, MonitorConfigStatusEnums.ENABLE);
        if (runId == null || runId.isBlank() || AutoGrabRequestId.LEGACY_RUN_ID.equals(runId)) {
            update.and(wrapper -> wrapper.isNull(MonitorConfigEntity::getGrabRunId)
                    .or().eq(MonitorConfigEntity::getGrabRunId, ""));
        } else {
            update.eq(MonitorConfigEntity::getGrabRunId, runId);
        }
        boolean updated = update
                .set(MonitorConfigEntity::getStatus, MonitorConfigStatusEnums.DISABLE)
                .set(MonitorConfigEntity::getAutoStopped, true)
                .set(MonitorConfigEntity::getNextRunAt, null)
                .set(MonitorConfigEntity::getRemark, "自动抢单成功，任务已停止")
                .update();
        if (updated) {
            monitorCronScheduler.cancel(configId);
        }
        return updated;
    }

    @Override
    public boolean markAutoGrabOutcomeUnknown(Integer configId, String runId) {
        var update = this.lambdaUpdate()
                .eq(MonitorConfigEntity::getId, configId)
                .eq(MonitorConfigEntity::getStatus, MonitorConfigStatusEnums.ENABLE);
        if (runId == null || runId.isBlank() || AutoGrabRequestId.LEGACY_RUN_ID.equals(runId)) {
            update.and(wrapper -> wrapper.isNull(MonitorConfigEntity::getGrabRunId)
                    .or().eq(MonitorConfigEntity::getGrabRunId, ""));
        } else {
            update.eq(MonitorConfigEntity::getGrabRunId, runId);
        }
        boolean updated = update
                .set(MonitorConfigEntity::getStatus, MonitorConfigStatusEnums.DISABLE)
                .set(MonitorConfigEntity::getAutoStopped, false)
                .set(MonitorConfigEntity::getNextRunAt, null)
                .set(MonitorConfigEntity::getRemark, XiaocanGrabAttemptService.UNKNOWN_REVIEW_MESSAGE)
                .update();
        if (updated) {
            monitorCronScheduler.cancel(configId);
        }
        return updated;
    }
}
