package io.github.xiaocan.utils;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * Single clock contract for persisted monitor schedules and activity windows.
 * The database stores local timestamps in the application's business timezone.
 */
public final class SchedulerTime {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private SchedulerTime() {
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }

    public static LocalDateTime nowMinute() {
        return now().truncatedTo(ChronoUnit.MINUTES);
    }

    public static LocalTime localTime() {
        return LocalTime.now(ZONE);
    }

    public static LocalDateTime startOfToday() {
        return now().toLocalDate().atStartOfDay();
    }
}
