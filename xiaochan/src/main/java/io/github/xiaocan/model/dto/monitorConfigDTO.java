package io.github.xiaocan.model.dto;

import io.github.xiaocan.model.MinimumPayExtNotifyConfig;
import io.github.xiaocan.model.StoreExtNotifyConfig;
import io.github.xiaocan.model.StoreKeywordExtNotifyConfig;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 通知配置
 */
@Data
public class monitorConfigDTO {
    /**
     * id
     */
    private Integer id;
    /**
     * 提醒规则
     */
    @NotNull
    private MonitorTypeEnums type;
    /**
     * 位置信息
     */
    @NotNull
    private Long locationId;
    /**
     * 运行时间
     */
    private Integer startHour;
    /**
     * 结束时间
     */
    private Integer endHour;
    /**
     * 运行星期内配置,从1开始，多个以,分隔
     */
    private String weeks;
    /**
     * 自定义 cron 表达式（6位，含秒）
     */
    private String cron;
    /**
     * 自动抢单首次启动时间，精确到分钟。仅自动抢单配置使用。
     */
    private LocalDateTime startAt;
    /**
     * 自动抢单检测间隔（分钟），默认30。
     */
    @Min(value = 1, message = "检测间隔必须大于0分钟")
    private Integer intervalMinutes;
    /**
     * 门店提醒扩展配置
     */
    @Valid
    private StoreExtNotifyConfig storeExtNotifyConfig;
    /**
     * 金额差提醒扩展配置
     */
    @Valid
    private MinimumPayExtNotifyConfig minimumPayExtNotifyConfig;

    /**
     * 门店关键字提醒扩展配置
     */
    @Valid
    private StoreKeywordExtNotifyConfig storeKeywordExtNotifyConfig;

}
