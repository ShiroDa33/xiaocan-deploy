package io.github.xiaocan.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import io.github.xiaocan.mapper.NotifyConfigMapper;
import io.github.xiaocan.mapper.XiaocanGrabAttemptMapper;
import io.github.xiaocan.model.XiaocanGrabResult;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.XiaocanGrabAttemptEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import io.github.xiaocan.utils.AutoGrabRequestId;
import io.github.xiaocan.utils.SchedulerTime;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

/** Default transactional implementation of the auto-grab ledger. */
@Slf4j
@Service
public class XiaocanGrabAttemptServiceImpl extends ServiceImpl<XiaocanGrabAttemptMapper, XiaocanGrabAttemptEntity>
        implements XiaocanGrabAttemptService {

    private static final int LEASE_MINUTES = 5;

    @Resource
    private NotifyConfigMapper notifyConfigMapper;

    @Override
    @Transactional
    public Claim claim(Integer configId, Integer userId, Integer promotionId, Integer platform, String requestId) {
        LocalDateTime now = SchedulerTime.now();
        XiaocanGrabAttemptEntity current = getBaseMapper().selectForUpdate(configId);
        if (current != null && STATUS_SUCCESS.equals(current.getStatus())) {
            return Claim.success(current);
        }
        if (current != null && STATUS_UNKNOWN.equals(current.getStatus())) {
            return Claim.unknown(current);
        }
        if (current != null && current.getLeaseUntil() != null
                && current.getLeaseUntil().isAfter(now)
                && STATUS_PENDING.equals(current.getStatus())) {
            return Claim.busy("已有抢单请求正在执行");
        }

        String leaseToken = UUID.randomUUID().toString();
        if (current == null) {
            current = new XiaocanGrabAttemptEntity();
            current.setMonitorConfigId(configId);
            current.setCreateTime(now);
        }
        current.setUserId(userId);
        current.setRequestId(requestId);
        current.setPromotionId(promotionId);
        current.setPlatform(platform);
        current.setStatus(STATUS_PENDING);
        current.setPromotionOrderId(null);
        current.setLeaseToken(leaseToken);
        current.setLeaseUntil(now.plusMinutes(LEASE_MINUTES));
        current.setMessage(null);
        current.setUpdateTime(now);
        saveOrUpdate(current);
        return new Claim(true, false, false, requestId, leaseToken, null, null);
    }

    @Override
    @Transactional
    public void complete(Integer configId, Integer userId, String requestId, String leaseToken,
                         String runId, XiaocanGrabResult result) {
        XiaocanGrabAttemptEntity current = getBaseMapper().selectForUpdate(configId);
        if (current == null || !requestId.equals(current.getRequestId())
                || !leaseToken.equals(current.getLeaseToken())) {
            return;
        }

        LocalDateTime now = SchedulerTime.now();
        current.setLeaseUntil(null);
        current.setUpdateTime(now);
        current.setMessage(result == null ? "抢单结果为空" : result.getMessage());
        if (result != null && result.isOutcomeUnknown()) {
            current.setStatus(STATUS_UNKNOWN);
            current.setPromotionOrderId(result.getPromotionOrderId());
            if (current.getMessage() == null || current.getMessage().isBlank()) {
                current.setMessage(UNKNOWN_REVIEW_MESSAGE);
            }
            saveOrUpdate(current);
            try {
                if (!stopMonitor(configId, userId, runId, false, UNKNOWN_REVIEW_MESSAGE)) {
                    log.error("UNKNOWN 抢单账本已保存，但监控停用条件未匹配 configId={}, runId={}",
                            configId, runId);
                }
            } catch (Exception stopError) {
                // Preserve UNKNOWN whenever the ledger write itself can still
                // commit. The scheduler's independent fallback retries only
                // the local stop transition and never the real bridge call.
                log.error("UNKNOWN 抢单账本已保存，但监控停用失败 configId={}, runId={}",
                        configId, runId, stopError);
            }
        } else if (result != null && result.isOrderCreated()) {
            current.setStatus(STATUS_SUCCESS);
            current.setPromotionOrderId(result.getPromotionOrderId());
            saveOrUpdate(current);

            // Stop the monitor in the same transaction as the SUCCESS ledger
            // write. A later scheduler run can never re-submit this attempt.
            stopMonitor(configId, userId, runId, true, "自动抢单成功，任务已停止");
        } else {
            current.setStatus(STATUS_FAILED);
            current.setPromotionOrderId(null);
            saveOrUpdate(current);
        }
    }

    @Override
    @Transactional
    public void reset(Integer configId) {
        remove(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<XiaocanGrabAttemptEntity>()
                .eq("monitor_config_id", configId));
    }

    @Override
    public XiaocanGrabAttemptEntity findSuccessful(Integer configId) {
        return lambdaQuery()
                .eq(XiaocanGrabAttemptEntity::getMonitorConfigId, configId)
                .eq(XiaocanGrabAttemptEntity::getStatus, STATUS_SUCCESS)
                .oneOpt().orElse(null);
    }

    private void applyRunCondition(
            com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<MonitorConfigEntity> update,
            String runId) {
        if (runId == null || runId.isBlank() || AutoGrabRequestId.LEGACY_RUN_ID.equals(runId)) {
            update.and(wrapper -> wrapper.isNull("grab_run_id").or().eq("grab_run_id", ""));
        } else {
            update.eq("grab_run_id", runId);
        }
    }

    private boolean stopMonitor(Integer configId, Integer userId, String runId,
                                boolean autoStopped, String remark) {
        var stopUpdate = new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<MonitorConfigEntity>()
                .eq("id", configId)
                .eq("user_id", userId)
                .eq("status", MonitorConfigStatusEnums.ENABLE.name());
        applyRunCondition(stopUpdate, runId);
        stopUpdate.set("status", MonitorConfigStatusEnums.DISABLE.name())
                .set("auto_stopped", autoStopped)
                .set("next_run_at", null)
                .set("remark", remark);
        return notifyConfigMapper.update(null, stopUpdate) > 0;
    }
}
