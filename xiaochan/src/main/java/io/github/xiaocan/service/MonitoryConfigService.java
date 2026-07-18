package io.github.xiaocan.service;

import com.baomidou.mybatisplus.extension.service.IService;
import io.github.xiaocan.model.dto.monitorConfigDTO;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import io.github.xiaocan.model.vo.NotifyConfigVO;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 通知服务接口
 *
 * @author xiaochan
 */
public interface MonitoryConfigService extends IService<MonitorConfigEntity> {


    List<NotifyConfigVO> listByUserId();

    List<MonitorConfigEntity> list(MonitorTypeEnums type, MonitorConfigStatusEnums enums);

    /**
     * 查询指定状态下所有配置了 cron 的配置（不区分类型，一次性查询）
     */
    List<MonitorConfigEntity> listAllWithCron(MonitorConfigStatusEnums status);

    /**
     * 查询指定类型和状态下未配置 cron 的配置
     */
    List<MonitorConfigEntity> listWithoutCron(MonitorTypeEnums type, MonitorConfigStatusEnums enums);

    /**
     * 查询多个类型和状态下未配置 cron 的配置（一次查询）
     */
    List<MonitorConfigEntity> listWithoutCron(List<MonitorTypeEnums> types, MonitorConfigStatusEnums enums);

    /** Enabled/disabled specified-store rows whose ext config has autoGrab=true. */
    List<MonitorConfigEntity> listAutoGrab(MonitorConfigStatusEnums status);

    /** Stable activation-cycle identifier used for automatic-grab idempotency. */
    String getAutoGrabRunId(MonitorConfigEntity config);

    void addUpdateConfig(monitorConfigDTO dto);

    void updateConfig(int id, MonitorConfigStatusEnums statusEnums, String remark);

    void deleteById(Integer configId);

    void deleteByLocationId(Integer locationId);

    void toggleStatus(Integer configId, MonitorConfigStatusEnums status);

    /**
     * HTTP-facing status toggle with current-user ownership verification.
     */
    void toggleStatusForCurrentUser(Integer configId, MonitorConfigStatusEnums status);

    /** Persist the next one-shot run calculated by the auto-grab scheduler. */
    boolean updateNextRunAt(Integer configId, LocalDateTime nextRunAt, String runId);

    /** Stop an auto-grab configuration only if the activation cycle still matches. */
    boolean markAutoGrabSucceeded(Integer configId, String runId);

    /** Fail-stop an ambiguous grab so it cannot create a duplicate order on retry. */
    boolean markAutoGrabOutcomeUnknown(Integer configId, String runId);
}
