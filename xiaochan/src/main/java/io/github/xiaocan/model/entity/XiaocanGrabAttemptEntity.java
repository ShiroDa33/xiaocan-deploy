package io.github.xiaocan.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * Persistent claim/idempotency ledger for one active auto-grab monitor.
 * Keeping the request id in the database makes retries stable across JVMs.
 */
@Data
@ToString
@TableName("xiaocan_grab_attempt")
public class XiaocanGrabAttemptEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Integer monitorConfigId;
    private Integer userId;
    private String requestId;
    private Integer promotionId;
    private Integer platform;
    private String status;
    private Long promotionOrderId;
    private String leaseToken;
    private LocalDateTime leaseUntil;
    private String message;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
