package io.github.xiaocan.model;

import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 通知配置
 */
@EqualsAndHashCode(callSuper = true)
@Data
public class StoreExtNotifyConfig extends AbstractExtNotifyConfig{
    /**
     * 门店活动信息
     */
    private StoreInfo storeInfo;

    /**
     * 是否在命中活动后通过 MCP 自动抢单，默认关闭。
     */
    private Boolean autoGrab = false;

    /**
     * 自动抢单平台：1 美团，2 饿了么，3 京东。
     * 未填写时兼容旧配置，回退到 storeInfo.type。
     */
    private Integer platform;

}
