package io.github.xiaocan.model.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of the authenticated recent-order diagnostic request.
 *
 * <p>{@code success} describes the upstream order query, while
 * {@code configured} and {@code authenticated} make credential problems
 * distinguishable from an empty order list. No token or raw RPC response is
 * included.</p>
 */
@Data
public class XiaocanOrdersVO {

    private boolean success;
    private boolean configured;
    private boolean authenticated;
    /** Whether this deployment allows the current local user to place grabs. */
    private boolean autoGrabAuthorized;
    /** Stable diagnostic code, never includes the configured owner id. */
    private String autoGrabBlockReason;
    private String code;
    private String message;
    private String source;
    private Integer total = 0;
    private List<XiaocanOrderVO> orders = new ArrayList<>();
}
