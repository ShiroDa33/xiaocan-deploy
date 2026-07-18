package io.github.xiaocan.tasks;

import com.alibaba.fastjson2.JSON;
import io.github.xiaocan.model.StoreExtNotifyConfig;
import io.github.xiaocan.model.StoreInfo;
import io.github.xiaocan.model.StoreKeywordExtNotifyConfig;
import io.github.xiaocan.model.XiaocanGrabResult;
import io.github.xiaocan.model.entity.LocationEntity;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.StorePushedHistoryEntity;
import io.github.xiaocan.model.entity.TaskExecHistoryEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.model.enums.MonitorTypeEnums;
import io.github.xiaocan.service.MonitoryConfigService;
import io.github.xiaocan.service.XiaocanGrabAttemptService;
import io.github.xiaocan.service.StorePushedHistoryService;
import io.github.xiaocan.service.XiaoChanService;
import io.github.xiaocan.http.XiaocanMcpClient;
import io.github.xiaocan.utils.AutoGrabRequestId;
import io.github.xiaocan.utils.SchedulerTime;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;

/**
 * @author wangxiaodong
 * @date 2026/4/17
 */
@Component
@Slf4j
public class StoreTask extends BaseTask {


    @Resource
    private XiaoChanService xiaoChanService;
    @Resource
    private MonitoryConfigService monitoryConfigService;
    @Resource
    private StorePushedHistoryService storePushedHistoryService;
    @Resource
    private XiaocanMcpClient xiaocanMcpClient;
    @Resource
    private XiaocanGrabAttemptService xiaocanGrabAttemptService;

    /** 防止静态调度与动态 cron 并发命中同一配置时重复调用真实抢单接口。 */
    private final Map<Integer, Object> autoGrabLocks = new ConcurrentHashMap<>();


    /**
     * 指定门店活动定时任务（静态兜底调度，仅处理未配置 cron 的配置）
     */
    @Scheduled(cron = "0 0/30 * * * ? ", zone = "Asia/Shanghai")
    public void start(){
        try {
            List<MonitorConfigEntity> all = monitoryConfigService.listWithoutCron(
                    List.of(MonitorTypeEnums.STORE_ACTIVITY, MonitorTypeEnums.STORE_KEYWORD), MonitorConfigStatusEnums.ENABLE);
            long storeActivityCount = all.stream().filter(c -> c.getType() == MonitorTypeEnums.STORE_ACTIVITY).count();
            long storeKeywordCount = all.stream().filter(c -> c.getType() == MonitorTypeEnums.STORE_KEYWORD).count();
            log.info("开始执行 门店活动定时任务 STORE_ACTIVITY:{}个，STORE_KEYWORD:{}个", storeActivityCount, storeKeywordCount);

            for (MonitorConfigEntity notifyConfig : all.stream()
                    .filter(config -> !isAutoGrabConfig(config))
                    .toList()) {
                execute(notifyConfig, false);
            }
        }catch (Exception e){
            log.error("执行门店活动定时任务时发生异常", e);
        }
    }

    /**
     * 按配置执行任务入口
     *
     * @param cronDriven true 表示由 cron 动态调度器触发，跳过时间窗口和静默期检查
     */
    public TaskExecutionResult execute(MonitorConfigEntity notifyConfig, boolean cronDriven) {
        if (notifyConfig.getType() == MonitorTypeEnums.STORE_KEYWORD) {
            // STORE_KEYWORD：不做整体防重复，由 filterStoreInfos 内部按门店ID过滤
            return runSingle(notifyConfig, cronDriven);
        } else {
            if (isAutoGrabConfig(notifyConfig) || !checkRepeat(notifyConfig)) {
                return runSingle(notifyConfig, cronDriven);
            }
            return TaskExecutionResult.skipped("今天已经通知过");
        }
    }

    public boolean isAutoGrabConfig(MonitorConfigEntity config) {
        if (config == null || config.getType() != MonitorTypeEnums.STORE_ACTIVITY
                || config.getExtConfig() == null || config.getExtConfig().isBlank()) {
            return false;
        }
        try {
            StoreExtNotifyConfig ext = JSON.parseObject(config.getExtConfig(), StoreExtNotifyConfig.class);
            return ext != null && Boolean.TRUE.equals(ext.getAutoGrab());
        } catch (Exception e) {
            log.warn("解析自动抢单配置失败 configId={}", config.getId());
            return false;
        }
    }



    private boolean checkRepeat(MonitorConfigEntity notifyConfig) {
        //检查今天是否通知过了
        return storePushedHistoryService.lambdaQuery()
                .eq(StorePushedHistoryEntity::getNotifyConfigId, notifyConfig.getId())
                .ge(StorePushedHistoryEntity::getCreateTime, SchedulerTime.startOfToday())
                .last("limit 1")
                .oneOpt().isPresent();

    }

    /**
     * 获取门店活动信息
     */
    @Override
    protected List<StoreInfo> fetchStoreInfos(MonitorConfigEntity notifyConfig, TaskExecHistoryEntity execHistory, LocationEntity location) {
        String keyword;
        if (notifyConfig.getType() == MonitorTypeEnums.STORE_ACTIVITY) {
            execHistory.setNotifyType(MonitorTypeEnums.STORE_ACTIVITY);
            StoreExtNotifyConfig storeExtNotifyConfig = JSON.parseObject(notifyConfig.getExtConfig(), StoreExtNotifyConfig.class);
            if (storeExtNotifyConfig == null || storeExtNotifyConfig.getStoreInfo() == null
                    || storeExtNotifyConfig.getStoreInfo().getName() == null
                    || storeExtNotifyConfig.getStoreInfo().getName().isBlank()) {
                log.warn("指定门店监控配置缺少门店名称 configId={}", notifyConfig.getId());
                return List.of();
            }
            keyword = storeExtNotifyConfig.getStoreInfo().getName();
        } else {
            execHistory.setNotifyType(MonitorTypeEnums.STORE_KEYWORD);
            StoreKeywordExtNotifyConfig storeKeywordExtNotifyConfig = JSON.parseObject(notifyConfig.getExtConfig(), StoreKeywordExtNotifyConfig.class);
            keyword = storeKeywordExtNotifyConfig.getKeyword();
        }
        return xiaoChanService.searchList(keyword, location.getCityCode(), location.getLongitude(), location.getLatitude());
    }

    /**
     * 过滤指定门店活动
     */
    @Override
    protected List<StoreInfo> filterStoreInfos(MonitorConfigEntity notifyConfig, List<StoreInfo> storeInfos) {
        if (notifyConfig.getType() == MonitorTypeEnums.STORE_ACTIVITY) {
            StoreExtNotifyConfig storeExtNotifyConfig = JSON.parseObject(notifyConfig.getExtConfig(), StoreExtNotifyConfig.class);
            if (storeExtNotifyConfig == null || storeExtNotifyConfig.getStoreInfo() == null) {
                log.warn("指定门店监控配置缺少门店信息 configId={}", notifyConfig.getId());
                return List.of();
            }
            Integer targetPlatform = resolvePlatform(storeExtNotifyConfig);
            boolean autoGrab = storeExtNotifyConfig != null && Boolean.TRUE.equals(storeExtNotifyConfig.getAutoGrab());
            return storeInfos
                    .stream()
                    //同一个门店
                    .filter(storeInfo -> storeExtNotifyConfig != null
                            && storeExtNotifyConfig.getStoreInfo() != null
                            && storeExtNotifyConfig.getStoreInfo().getStoreId().equals(storeInfo.getStoreId()))
                    // 只有显式开启自动抢单时才限制候选平台；旧的普通通知仍保留原有多平台结果。
                    .filter(storeInfo -> !autoGrab || targetPlatform == null || targetPlatform.equals(storeInfo.getType()))
                    .filter(storeInfo -> storeInfo.getLeftNumber() != null && storeInfo.getLeftNumber() > 0)
                    .filter(storeInfo -> !autoGrab || isInActiveTime(storeInfo))
                    //返现金额必须大于等于之前的返现金额
                    .filter(storeInfo -> storeInfo.getRebatePrice() != null
                            && storeExtNotifyConfig.getStoreInfo().getRebatePrice() != null
                            && storeInfo.getRebatePrice().compareTo(storeExtNotifyConfig.getStoreInfo().getRebatePrice()) >= 0)
                    //价格必须小于等于之前的价格
                    .filter(storeInfo -> storeInfo.getPrice() != null
                            && storeExtNotifyConfig.getStoreInfo().getPrice() != null
                            && storeInfo.getPrice().compareTo(storeExtNotifyConfig.getStoreInfo().getPrice()) <= 0)
                    .toList();
        } else {
            // STORE_KEYWORD：过滤有库存 + 排除已通知过的门店（按配置ID + 门店ID）
            StoreKeywordExtNotifyConfig storeKeywordExtNotifyConfig = JSON.parseObject(notifyConfig.getExtConfig(), StoreKeywordExtNotifyConfig.class);
            return storeInfos.stream()
                    .filter(storeInfo -> storeInfo.getLeftNumber() > 0)
                    .filter(storeInfo -> storeKeywordExtNotifyConfig.getLimitDistance() == null
                            || !storeKeywordExtNotifyConfig.getLimitDistance()
                            || (storeInfo.getDistance() != null && Long.parseLong(storeInfo.getDistance()) <= 3500))
                    .filter(storeInfo -> storePushedHistoryService
                            .findByNotifyIdAndStoreIdAll(notifyConfig.getId(), storeInfo.getStoreId()) == null)
                    .toList();
        }
    }

    @Override
    protected TaskActionResult beforeSuccess(MonitorConfigEntity notifyConfig,
                                             List<StoreInfo> availableStores,
                                             LocationEntity location) {
        if (notifyConfig.getType() != MonitorTypeEnums.STORE_ACTIVITY || availableStores.isEmpty()) {
            return TaskActionResult.none();
        }

        StoreExtNotifyConfig ext = JSON.parseObject(notifyConfig.getExtConfig(), StoreExtNotifyConfig.class);
        if (ext == null || !Boolean.TRUE.equals(ext.getAutoGrab())) {
            return TaskActionResult.none();
        }

        Integer platform = resolvePlatform(ext);
        if (platform == null) {
            log.warn("自动抢单跳过：未配置有效平台 configId={}", notifyConfig.getId());
            return TaskActionResult.failure("未配置有效平台");
        }

        // 过滤阶段已按平台筛选；这里再选一次是为了让动作边界显式，且保证每次最多一单。
        StoreInfo candidate = availableStores.stream()
                .filter(store -> platform.equals(store.getType()))
                .findFirst()
                .orElse(null);
        if (candidate == null) {
            log.info("自动抢单跳过：没有平台匹配的候选 configId={}, platform={}", notifyConfig.getId(), platform);
            return TaskActionResult.failure("没有平台匹配的候选");
        }

        Object lock = autoGrabLocks.computeIfAbsent(notifyConfig.getId(), ignored -> new Object());
        synchronized (lock) {
            // Keep the bridge id stable across retry and JVM restart. A
            // timestamp here would turn an upstream timeout into a second
            // real GrabPromotionQuota request. The run id changes only when
            // the user starts a new activation cycle or edits the target.
            String runId = monitoryConfigService.getAutoGrabRunId(notifyConfig);
            if (runId == null || runId.isBlank()) {
                runId = "legacy";
            }
            String requestId = AutoGrabRequestId.build(
                    notifyConfig.getId(), candidate.getPromotionId(), platform, runId);
            XiaocanGrabAttemptService.Claim claim = xiaocanGrabAttemptService.claim(
                    notifyConfig.getId(), notifyConfig.getUserId(), candidate.getPromotionId(), platform, requestId);
            if (claim.alreadySucceeded()) {
                log.info("自动抢单已完成，跳过重复请求 configId={}, promotionId={}, orderId={}",
                        notifyConfig.getId(), candidate.getPromotionId(), claim.promotionOrderId());
                return TaskActionResult.success("抢单已完成，跳过重复请求", runId);
            }
            if (claim.outcomeUnknown()) {
                log.warn("自动抢单结果仍未知，阻止重复请求 configId={}, promotionId={}",
                        notifyConfig.getId(), candidate.getPromotionId());
                return TaskActionResult.unknown(claim.message(), runId);
            }
            if (!claim.acquired()) {
                log.info("自动抢单请求正在执行，跳过本轮 configId={}, promotionId={}, message={}",
                        notifyConfig.getId(), candidate.getPromotionId(), claim.message());
                return TaskActionResult.failure(claim.message(), runId);
            }
            XiaocanGrabResult result = xiaocanMcpClient.grabOrder(
                    requestId, candidate, location, platform, notifyConfig.getUserId());
            try {
                xiaocanGrabAttemptService.complete(notifyConfig.getId(), notifyConfig.getUserId(),
                        claim.requestId(), claim.leaseToken(), runId, result);
            } catch (Exception stateError) {
                // Preserve the external outcome. The scheduler has a
                // defensive stop fallback, and the stable request id lets the
                // bridge return its cached result if persistence is retried.
                log.error("自动抢单结果持久化失败 configId={}, promotionId={}",
                        notifyConfig.getId(), candidate.getPromotionId(), stateError);
                if (result.isOutcomeUnknown()) {
                    return TaskActionResult.unknown(buildUnknownOutcomeMessage(result), runId);
                }
                if (!result.isOrderCreated()) {
                    return TaskActionResult.failure("抢单结果持久化失败：" + stateError.getMessage(), runId);
                }
            }
            if (result.isOutcomeUnknown()) {
                String message = buildUnknownOutcomeMessage(result);
                log.error("自动抢单结果未知，停止自动重试 configId={}, promotionId={}, platform={}, message={}",
                        notifyConfig.getId(), candidate.getPromotionId(), platform, result.getMessage());
                return TaskActionResult.unknown(message, runId);
            } else if (result.isOrderCreated()) {
                log.info("自动抢单已创建 configId={}, promotionId={}, platform={}, promotionOrderId={}, warning={}",
                        notifyConfig.getId(), candidate.getPromotionId(), platform,
                        result.getPromotionOrderId(), result.getWarning());
                sendAutoGrabMessage(notifyConfig, candidate, location, result);
                return TaskActionResult.success(result.getMessage(), runId);
            } else {
                log.warn("自动抢单未创建订单 configId={}, promotionId={}, platform={}, message={}",
                        notifyConfig.getId(), candidate.getPromotionId(), platform, result.getMessage());
                return TaskActionResult.failure(result.getMessage(), runId);
            }
        }
    }

    private String buildUnknownOutcomeMessage(XiaocanGrabResult result) {
        if (result == null || result.getMessage() == null || result.getMessage().isBlank()) {
            return XiaocanGrabAttemptService.UNKNOWN_REVIEW_MESSAGE;
        }
        return result.getMessage() + "；" + XiaocanGrabAttemptService.UNKNOWN_REVIEW_MESSAGE;
    }

    private Integer resolvePlatform(StoreExtNotifyConfig ext) {
        if (ext == null) {
            return null;
        }
        if (ext.getPlatform() != null
                && ext.getPlatform() >= 1
                && ext.getPlatform() <= 3) {
            return ext.getPlatform();
        }
        Integer legacyPlatform = ext.getStoreInfo() == null ? null : ext.getStoreInfo().getType();
        return legacyPlatform != null && legacyPlatform >= 1 && legacyPlatform <= 3
                ? legacyPlatform
                : null;
    }

    private boolean isInActiveTime(StoreInfo storeInfo) {
        if (storeInfo == null || storeInfo.getStartTime() == null || storeInfo.getEndTime() == null
                || storeInfo.getStartTime().isBlank() || storeInfo.getEndTime().isBlank()) {
            log.warn("自动抢单跳过：活动缺少有效开始/结束时间 promotionId={}",
                    storeInfo == null ? null : storeInfo.getPromotionId());
            return false;
        }
        try {
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("HH:mm");
            LocalTime now = SchedulerTime.localTime();
            LocalTime start = LocalTime.parse(storeInfo.getStartTime(), formatter);
            LocalTime end = LocalTime.parse(storeInfo.getEndTime(), formatter);
            if (end.isBefore(start)) {
                return !now.isBefore(start) || !now.isAfter(end);
            }
            return !now.isBefore(start) && !now.isAfter(end);
        } catch (DateTimeParseException e) {
            log.warn("自动抢单跳过时间校验：活动时间格式不正确 promotionId={}, start={}, end={}",
                    storeInfo.getPromotionId(), storeInfo.getStartTime(), storeInfo.getEndTime());
            return false;
        }
    }

    @Override
    protected void afterSuccess(MonitorConfigEntity notifyConfig,
                                List<StoreInfo> availableStores,
                                TaskActionResult actionResult) {
        super.afterSuccess(notifyConfig, availableStores, actionResult);
        // 仅 STORE_ACTIVITY 通知后停用，STORE_KEYWORD 继续运行
        if (!availableStores.isEmpty() && notifyConfig.getType() == MonitorTypeEnums.STORE_ACTIVITY) {
            if (isAutoGrabConfig(notifyConfig)) {
                // MonitorCronScheduler owns the persisted success transition
                // so an external order result has exactly one stop path.
            } else {
                monitoryConfigService.toggleStatus(notifyConfig.getId(), MonitorConfigStatusEnums.DISABLE);
            }
        }
    }
}
