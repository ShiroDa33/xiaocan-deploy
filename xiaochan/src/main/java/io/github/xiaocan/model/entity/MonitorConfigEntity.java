package io.github.xiaocan.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import lombok.Data;

import java.time.LocalDateTime;

/**
 *监控配置
 */
@Data
@TableName("monitor_config")
public class MonitorConfigEntity {
    /**
     * id
     */
    @TableId(type = IdType.AUTO)
    private Integer id;
    /**
     * 提醒规则
     */
    private MonitorTypeEnums type;
    /**
     * 用户id
     */
    private Integer userId;
    /**
     * 位置信息
     */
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
     * 自动抢单首次启动时间。仅 STORE_ACTIVITY + autoGrab 使用。
     */
    private LocalDateTime startAt;
    /**
     * 自动抢单失败后的检测间隔（分钟）。
     */
    private Integer intervalMinutes;
    /**
     * 下一次执行时间。由后端调度器维护。
     */
    private LocalDateTime nextRunAt;
    /**
     * 是否因抢单成功自动停用。手动启用时清除。
     */
    private Boolean autoStopped;
    /**
     * Stable identifier for one automatic-grab activation cycle. A user
     * re-enable or target change assigns a new value.
     */
    private String grabRunId;
    /**
     * 门店提醒扩展配置
     */
    private String extConfig;
    /**
     * 状态
     */
    private MonitorConfigStatusEnums status;
    /**
     * 备注
     */
    private String remark;
    /**
     * 创建时间
     */
    private LocalDateTime createTime;
    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

    @TableLogic
    private Boolean deleted;


}
