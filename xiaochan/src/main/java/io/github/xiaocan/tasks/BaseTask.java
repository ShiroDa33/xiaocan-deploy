package io.github.xiaocan.tasks;

import io.github.xiaocan.constant.StorePlatformEnum;
import io.github.xiaocan.http.MessageHttp;
import io.github.xiaocan.model.StoreInfo;
import io.github.xiaocan.model.XiaocanGrabResult;
import io.github.xiaocan.model.entity.TaskExecHistoryEntity;
import io.github.xiaocan.model.entity.LocationEntity;
import io.github.xiaocan.model.entity.MonitorConfigEntity;
import io.github.xiaocan.model.entity.StorePushedHistoryEntity;
import io.github.xiaocan.model.entity.UserEntity;
import io.github.xiaocan.model.enums.MonitorConfigStatusEnums;
import io.github.xiaocan.service.*;
import io.github.xiaocan.utils.SchedulerTime;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * @author wangxiaodong
 * @date 2026/4/17
 */
@Slf4j
@Component
public class BaseTask {

    @Resource
    private MonitoryConfigService monitoryConfigService;
    @Resource
    private TaskExecHistoryService taskExecHistoryService;
    @Resource
    private LocationService locationService;
    @Resource
    private StorePushedHistoryService storePushedHistoryService;
    @Resource
    private UserService userService;


    TaskExecutionResult runSingle(MonitorConfigEntity notifyConfig) {
        return runSingle(notifyConfig, false);
    }

    TaskExecutionResult runSingle(MonitorConfigEntity notifyConfig, boolean ignoreTimeWindow) {
        TaskExecHistoryEntity execHistory = new TaskExecHistoryEntity();
        execHistory.setUserId(notifyConfig.getUserId());
        execHistory.setNotifyType(notifyConfig.getType());
        execHistory.setNotifyConfigId(notifyConfig.getId());
        execHistory.setStartTime(SchedulerTime.now());
        execHistory.setSuccess(true);
        log.info("开始执行type is {}, config id is {}", notifyConfig.getType().getDescription(), notifyConfig.getId());

        if (!ignoreTimeWindow && !StringUtils.hasText(notifyConfig.getCron())) {
            if (notifyConfig.getStartHour() == null || notifyConfig.getEndHour() == null || !StringUtils.hasText(notifyConfig.getWeeks())) {
                log.info("configId: {} 未配置 cron 且时间字段不完整，跳过执行", notifyConfig.getId());
                return TaskExecutionResult.skipped("时间字段不完整");
            }
            int currentHour = SchedulerTime.now().getHour();
            if (currentHour < notifyConfig.getStartHour() || currentHour >= notifyConfig.getEndHour()) {
                log.info("当前时间{}不在运行时间范围{}-{}内，跳过执行 config id is {}", currentHour, notifyConfig.getStartHour(), notifyConfig.getEndHour(), notifyConfig.getId());
                return TaskExecutionResult.skipped("不在运行时间范围内");
            }
            // 判断星期
            int currentDayOfWeek = SchedulerTime.now().getDayOfWeek().getValue();
            Set<Integer> weekSet = Arrays.stream(notifyConfig.getWeeks().split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(Integer::parseInt)
                    .collect(Collectors.toSet());
            if (!weekSet.contains(currentDayOfWeek)) {
                log.info("当前星期{}不在运行星期{}内，跳过执行 config id is {}", currentDayOfWeek, notifyConfig.getWeeks(), notifyConfig.getId());
                return TaskExecutionResult.skipped("不在运行星期内");
            }
        }

        TaskExecutionResult result = TaskExecutionResult.failed("执行失败");
        try {
            //获取地址
            Optional<LocationEntity> optionalLocation = locationService.getOptById(notifyConfig.getLocationId());
            if (optionalLocation.isEmpty()) {
                log.error("位置信息不存在 {} {}", notifyConfig.getId(), notifyConfig.getLocationId());
                monitoryConfigService.updateConfig(notifyConfig.getId(), MonitorConfigStatusEnums.DISABLE, "位置信息不存在");
                execHistory.setSuccess(false);
                execHistory.setRemark("执行失败：位置信息不存在");
                result = TaskExecutionResult.failed("位置信息不存在");
                return result;
            }
            LocationEntity location = optionalLocation.get();
            if (!Objects.equals(notifyConfig.getUserId(), location.getUserId())) {
                log.error("监控配置与位置用户不一致 configId={}, configUserId={}, locationId={}, locationUserId={}",
                        notifyConfig.getId(), notifyConfig.getUserId(), notifyConfig.getLocationId(), location.getUserId());
                monitoryConfigService.updateConfig(notifyConfig.getId(), MonitorConfigStatusEnums.DISABLE,
                        "监控配置与位置用户不一致");
                execHistory.setSuccess(false);
                execHistory.setRemark("执行失败：监控配置与位置用户不一致");
                result = TaskExecutionResult.failed("监控配置与位置用户不一致");
                return result;
            }
            List<StoreInfo> storeInfos = fetchStoreInfos(notifyConfig, execHistory, location);
            List<StoreInfo> availableStores = filterStoreInfos(notifyConfig, storeInfos);
            if(availableStores.isEmpty()){
                log.info("configId: {} 没有满足条件的门店活动", notifyConfig.getId());
                execHistory.setRemark("没有满足条件的门店活动");
                execHistory.setNotifyStoreCount(0);
                result = TaskExecutionResult.noMatch("没有满足条件的门店活动");
                return result;
            }
            execHistory.setNotifyStoreCount(availableStores.size());
            log.info("configId: {} 找到{}个满足条件的门店活动", notifyConfig.getId(), availableStores.size());
            // 先写入已有通知历史，再执行可选外部动作。这样调度重入时
            // 仍会被现有的一次性配置语义拦住，避免重复占用真实名额。
            savePushedHistory(notifyConfig, availableStores);
            TaskActionResult actionResult = TaskActionResult.none();
            try {
                actionResult = beforeSuccess(notifyConfig, availableStores, location);
            } catch (Exception actionError) {
                // 外部动作失败不能改变原有通知任务的成功路径。
                log.error("命中后的可选动作执行失败 configId={}", notifyConfig.getId(), actionError);
                execHistory.setRemark("可选动作失败：" + actionError.getMessage());
                actionResult = TaskActionResult.failure(actionError.getMessage());
            }
            if (actionResult.attempted() && StringUtils.hasText(actionResult.message())) {
                // Keep the normal availability notification successful while
                // making the optional grab outcome visible in execution
                // history. This is the first place the UI can diagnose a
                // missing owner allowlist, expired token, or bridge error.
                String actionLabel = actionResult.orderCreated()
                        ? "自动抢单成功："
                        : actionResult.outcomeUnknown() ? "自动抢单结果未知：" : "自动抢单失败：";
                execHistory.setRemark(actionLabel + actionResult.message());
            }
            result = TaskExecutionResult.matched(availableStores.size(), actionResult, null);
            try {
                afterSuccess(notifyConfig, availableStores, actionResult);
            } catch (Exception postActionError) {
                // The external action may already have created a real order.
                // A persistence/cleanup failure must not turn that outcome
                // into a retryable grab attempt.
                log.error("命中后的状态更新失败 configId={}", notifyConfig.getId(), postActionError);
                execHistory.setRemark("状态更新失败：" + postActionError.getMessage());
            }
            //通知
            sendMessage(notifyConfig, availableStores, location);
        }catch (Exception e){
            log.error("执行异常 type {} config id is {}", notifyConfig.getType(), notifyConfig.getId(), e);
            execHistory.setSuccess(false);
            execHistory.setRemark("执行异常："+e.getMessage());
            result = TaskExecutionResult.failed("执行异常：" + e.getMessage());
        }finally {
            execHistory.setEndTime(SchedulerTime.now());
            taskExecHistoryService.save(execHistory);
        }
        return result;
    }

    protected List<StoreInfo> fetchStoreInfos(MonitorConfigEntity notifyConfig,
                                              TaskExecHistoryEntity execHistory,
                                              LocationEntity locationEntity){
        throw new UnsupportedOperationException("不支持的调用");
    }

    protected List<StoreInfo> filterStoreInfos(MonitorConfigEntity notifyConfig,
                                               List<StoreInfo> storeInfos){
        throw new UnsupportedOperationException("不支持的调用");
    }

    /**
     * 执行成功后的操作
     * @param notifyConfig
     */
    protected void afterSuccess(MonitorConfigEntity notifyConfig,
                                List<StoreInfo> availableStores,
                                TaskActionResult actionResult){
        //默认为空
    }

    /**
     * 命中门店后的可选动作。默认不做任何事情。
     */
    protected TaskActionResult beforeSuccess(MonitorConfigEntity notifyConfig,
                                             List<StoreInfo> availableStores,
                                             LocationEntity locationEntity) {
        return TaskActionResult.none();
    }

    /**
     * 发送独立的自动抢单结果通知，不复用普通门店命中摘要。
     */
    protected void sendAutoGrabMessage(MonitorConfigEntity notifyConfig,
                                       StoreInfo storeInfo,
                                       LocationEntity locationEntity,
                                       XiaocanGrabResult result) {
        if (result == null || !result.isOrderCreated()) {
            return;
        }
        try {
            UserEntity userEntity = userService.getById(locationEntity.getUserId());
            if (userEntity == null) {
                log.warn("自动抢单通知跳过：用户不存在 configId={}", notifyConfig.getId());
                return;
            }
            String platform = StorePlatformEnum.getByType(storeInfo.getType()).name;
            String deadline = result.getTimeout() == null
                    ? "未知"
                    : java.time.Instant.ofEpochSecond(result.getTimeout())
                    .atZone(java.time.ZoneId.of("Asia/Shanghai"))
                    .toLocalDateTime()
                    .toString()
                    .replace('T', ' ');
            StringBuilder body = new StringBuilder()
                    .append("地点：").append(locationEntity.getName()).append("<br/>")
                    .append("店铺：").append(storeInfo.getName()).append("<br/>")
                    .append("平台：").append(platform).append("<br/>")
                    .append("活动ID：").append(storeInfo.getPromotionId()).append("<br/>")
                    .append("小蚕订单：").append(result.getPromotionOrderId()).append("<br/>")
                    .append("截止时间：").append(deadline);
            if (result.getWarning() != null && !result.getWarning().isBlank()) {
                body.append("<br/>提示：").append(result.getWarning());
            }
            MessageHttp.sendMessage(userEntity.getSpt(), body.toString(),
                    locationEntity.getName() + ": 自动抢单成功");
        } catch (Exception e) {
            log.error("发送自动抢单通知失败 configId={}, promotionId={}",
                    notifyConfig.getId(), storeInfo.getPromotionId(), e);
        }
    }

    private void savePushedHistory(MonitorConfigEntity notifyConfig, List<StoreInfo> storeInfos){
        List<StorePushedHistoryEntity> entities = storeInfos.stream().map(storeInfo -> {
            StorePushedHistoryEntity entity = new StorePushedHistoryEntity();
            BeanUtils.copyProperties(storeInfo, entity);
            entity.setId(null);
            entity.setUserId(notifyConfig.getUserId());
            entity.setNotifyConfigId(notifyConfig.getId());
            entity.setNotifyType(notifyConfig.getType());
            return entity;
        }).toList();
        storePushedHistoryService.saveBatch(entities);
    }


    /**
     * 默认 body 模板
     */
    private static final String DEFAULT_BODY_TEMPLATE =
            "地点：${地点}<br/>" +
            "平台：${平台}<br/>" +
            "店铺：${店铺}<br/>" +
            "时间范围：${开始时间}-${结束时间}<br/>" +
            "距离：${距离}米<br/>" +
            "库存：${库存}<br/>" +
            "规则：满${满}返${返}<br/>" +
            "是否需要评价：${评价条件}";

    /**
     * 不同类型监控的默认 summary 模板
     */
    private static final String DEFAULT_SUMMARY_STORE_ACTIVITY = "${地点}: 指定门店有${数量}个新返现活动";
    private static final String DEFAULT_SUMMARY_STORE_KEYWORD = "${地点}: 关键字匹配到${数量}个新返现活动";
    private static final String DEFAULT_SUMMARY_MINIMUM_PAY = "${地点}: 最小实付匹配到${数量}个新返现活动";


    public void sendMessage(MonitorConfigEntity notifyConfig, List<StoreInfo> storeInfos, LocationEntity locationEntity) {
        String body = storeInfos.stream()
                .map(storeInfo -> buildMessage(storeInfo, locationEntity))
                .collect(Collectors.joining("<br/><br/>"));
        UserEntity userEntity = userService.getById(locationEntity.getUserId());
        try {
            log.info("发送消息:{}", body);
            String summary = buildSummary(notifyConfig, storeInfos, locationEntity);
            MessageHttp.sendMessage(userEntity.getSpt(), body, summary);
        }catch (Exception e){
            log.error("发送消息失败", e);
        }
    }

    private String buildSummary(MonitorConfigEntity notifyConfig, List<StoreInfo> storeInfos, LocationEntity locationEntity) {
        String summaryTemplate = switch (notifyConfig.getType()) {
            case STORE_ACTIVITY -> DEFAULT_SUMMARY_STORE_ACTIVITY;
            case STORE_KEYWORD -> DEFAULT_SUMMARY_STORE_KEYWORD;
            case MINIMUM_PAY -> DEFAULT_SUMMARY_MINIMUM_PAY;
        };
        return summaryTemplate
                .replace("${地点}", locationEntity.getName())
                .replace("${数量}", String.valueOf(storeInfos.size()))
                .replace("${类型}", notifyConfig.getType().getDescription());
    }

    private String buildMessage(StoreInfo storeInfo, LocationEntity locationEntity) {
        String rebateConditionText = storeInfo.getRebateCondition() == null ? "未知"
                : (storeInfo.getRebateCondition() != 99 ? "是" : "否");
        return BaseTask.DEFAULT_BODY_TEMPLATE
                .replace("${地点}", locationEntity.getName())
                .replace("${平台}", StorePlatformEnum.getByType(storeInfo.getType()).name)
                .replace("${店铺}", storeInfo.getName())
                .replace("${开始时间}", storeInfo.getStartTime())
                .replace("${结束时间}", storeInfo.getEndTime())
                .replace("${距离}", String.valueOf(storeInfo.getDistance()))
                .replace("${库存}", String.valueOf(storeInfo.getLeftNumber()))
                .replace("${满}", storeInfo.getPrice().toPlainString())
                .replace("${返}", storeInfo.getRebatePrice().toPlainString())
                .replace("${评价条件}", rebateConditionText);
    }
}
