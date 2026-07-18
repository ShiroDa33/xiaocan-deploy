-- Non-destructive upgrade for existing Xiaocan installations.
-- Run this once against the application database before deploying the
-- automatic-grab build. Unlike ddl.sql, this file never drops user data.

SET NAMES utf8mb4;

DELIMITER $$
DROP PROCEDURE IF EXISTS `xiaocan_add_auto_grab_columns`$$
CREATE PROCEDURE `xiaocan_add_auto_grab_columns`()
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'monitor_config' AND column_name = 'cron') THEN
        ALTER TABLE `monitor_config` ADD COLUMN `cron` VARCHAR(50) NULL DEFAULT NULL COMMENT 'legacy自定义 cron 表达式' AFTER `weeks`;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'monitor_config' AND column_name = 'start_at') THEN
        ALTER TABLE `monitor_config` ADD COLUMN `start_at` DATETIME NULL DEFAULT NULL COMMENT '自动抢单首次启动时间' AFTER `cron`;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'monitor_config' AND column_name = 'interval_minutes') THEN
        ALTER TABLE `monitor_config` ADD COLUMN `interval_minutes` INT NOT NULL DEFAULT 30 COMMENT '自动抢单检测间隔(分钟)' AFTER `start_at`;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'monitor_config' AND column_name = 'next_run_at') THEN
        ALTER TABLE `monitor_config` ADD COLUMN `next_run_at` DATETIME NULL DEFAULT NULL COMMENT '自动抢单下一次执行时间' AFTER `interval_minutes`;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'monitor_config' AND column_name = 'auto_stopped') THEN
        ALTER TABLE `monitor_config` ADD COLUMN `auto_stopped` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否因抢单成功自动停用' AFTER `next_run_at`;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'monitor_config' AND column_name = 'grab_run_id') THEN
        ALTER TABLE `monitor_config` ADD COLUMN `grab_run_id` VARCHAR(64) NULL DEFAULT NULL COMMENT '自动抢单启用周期标识' AFTER `auto_stopped`;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.statistics
                   WHERE table_schema = DATABASE() AND table_name = 'monitor_config' AND index_name = 'idx_status_next_run') THEN
        ALTER TABLE `monitor_config` ADD INDEX `idx_status_next_run` (`status`, `next_run_at`);
    END IF;
END$$
DELIMITER ;
CALL `xiaocan_add_auto_grab_columns`();
DROP PROCEDURE `xiaocan_add_auto_grab_columns`;

ALTER TABLE `monitor_config`
    MODIFY COLUMN `start_hour` INT NULL COMMENT 'legacy运行开始时间(小时)',
    MODIFY COLUMN `end_hour` INT NULL COMMENT 'legacy运行结束时间(小时)',
    MODIFY COLUMN `weeks` VARCHAR(50) NULL COMMENT 'legacy运行星期配置';

CREATE TABLE IF NOT EXISTS `xiaocan_account` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `user_id` INT NOT NULL COMMENT '本地应用用户ID',
    `xiaocan_token` VARCHAR(1024) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'X-Sivir token',
    `xiaocan_user_id` INT NOT NULL COMMENT 'X-Vayne用户ID',
    `silk_id` INT NOT NULL COMMENT 'x-Teemo设备标识',
    `city_code` INT NULL DEFAULT NULL COMMENT '可选默认城市编码',
    `latitude` VARCHAR(64) NULL DEFAULT NULL COMMENT '默认纬度',
    `longitude` VARCHAR(64) NULL DEFAULT NULL COMMENT '默认经度',
    `enabled` TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_xiaocan_account_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户小蚕抢单凭据';

-- Earlier revisions of this migration used Shanghai as an implicit default.
-- Account-level city is only a fallback; the monitor location is authoritative.
ALTER TABLE `xiaocan_account`
    MODIFY COLUMN `city_code` INT NULL DEFAULT NULL COMMENT '可选默认城市编码';

CREATE TABLE IF NOT EXISTS `xiaocan_grab_attempt` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `monitor_config_id` INT NOT NULL COMMENT '监控配置ID',
    `user_id` INT NOT NULL COMMENT '本地应用用户ID',
    `request_id` VARCHAR(128) NOT NULL COMMENT '稳定的bridge幂等请求ID',
    `promotion_id` INT NOT NULL COMMENT '活动ID',
    `platform` INT NOT NULL COMMENT '平台：1美团、2饿了么、3京东',
    `status` VARCHAR(20) NOT NULL COMMENT 'PENDING、FAILED、UNKNOWN、SUCCESS',
    `promotion_order_id` BIGINT NULL DEFAULT NULL COMMENT '小蚕配额订单ID',
    `lease_token` VARCHAR(64) NULL DEFAULT NULL COMMENT '执行租约',
    `lease_until` DATETIME NULL DEFAULT NULL COMMENT '租约过期时间',
    `message` VARCHAR(500) NULL DEFAULT NULL COMMENT '最近结果',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_grab_attempt_config` (`monitor_config_id`),
    UNIQUE KEY `uk_grab_attempt_request` (`request_id`),
    KEY `idx_grab_attempt_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动抢单幂等与执行租约';

-- UNKNOWN means the bridge request may have reached the upstream service.
-- It is intentionally fail-stop and must never be treated as retryable.
ALTER TABLE `xiaocan_grab_attempt`
    MODIFY COLUMN `status` VARCHAR(20) NOT NULL COMMENT 'PENDING、FAILED、UNKNOWN、SUCCESS';
