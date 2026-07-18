package io.github.xiaocan.model.vo;

import lombok.Data;

import java.math.BigDecimal;

/**
 * Safe projection of a Xiaocan promotion order returned by the MCP bridge.
 * Raw RPC payloads and account credentials are intentionally not exposed.
 */
@Data
public class XiaocanOrderVO {

    private Long promotionOrderId;
    private String orderIdStr;
    private String storeName;
    private Integer status;
    /** ISO-8601 timestamp normalized by the MCP bridge. */
    private String createdAt;
    /** Upstream epoch seconds, retained for clients that need sorting. */
    private Long createTime;
    private BigDecimal orderAmount;
    private BigDecimal cashbackAmount;
    private Integer promotionId;
    private Integer platform;
}
