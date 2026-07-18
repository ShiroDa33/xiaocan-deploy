package io.github.xiaocan.model.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Public, masked view of a Xiaocan account. */
@Data
public class XiaocanAccountVO {
    private boolean configured;
    private boolean hasCredentials;
    private boolean hasToken;
    private String tokenMasked;
    private Integer userId;
    private Integer silkId;
    private Integer cityCode;
    private BigDecimal latitude;
    private BigDecimal longitude;
    private Boolean enabled;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    /** Frontend-friendly alias for updateTime. */
    private LocalDateTime updatedAt;
}
