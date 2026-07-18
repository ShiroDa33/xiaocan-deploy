package io.github.xiaocan.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * Per-application-user Xiaocan credentials used by the MCP bridge.
 *
 * <p>The Xiaocan token is deliberately excluded from {@code toString}; this
 * entity must never be logged as part of a request or validation failure.</p>
 */
@Data
@ToString(exclude = "xiaocanToken")
@TableName("xiaocan_account")
public class XiaocanAccountEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** Local application user id, unique. */
    private Integer userId;

    /** X-Sivir JWT token. */
    private String xiaocanToken;

    /** X-Vayne user id. */
    private Integer xiaocanUserId;

    /** x-Teemo silk/device id. */
    private Integer silkId;

    /** Default Xiaocan city code. */
    private Integer cityCode;

    /** Optional fallback coordinates for bridge calls. */
    private String latitude;
    private String longitude;

    /** Disabled accounts are ignored by automatic grabbing. */
    private Boolean enabled;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
