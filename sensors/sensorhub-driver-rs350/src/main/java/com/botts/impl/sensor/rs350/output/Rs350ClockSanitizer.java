package com.botts.impl.sensor.rs350.output;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Guards RS-350 observation and occupancy timestamps against drifted device RTC
 * clocks (for example, an indoor backpack without GPS lock reporting a factory
 * date years in the past). Device timestamps within {@link #DEFAULT_MAX_CLOCK_SKEW_MILLIS}
 * of server UTC are preserved verbatim; timestamps outside that tolerance fall
 * back to server UTC with a rate-limited operator warning.
 */
public final class Rs350ClockSanitizer {

    private static final Logger DEFAULT_LOGGER = LoggerFactory.getLogger(Rs350ClockSanitizer.class);

    public static final long DEFAULT_MAX_CLOCK_SKEW_MILLIS = TimeUnit.MINUTES.toMillis(5);
    public static final double DEFAULT_MAX_CLOCK_SKEW_SECONDS = DEFAULT_MAX_CLOCK_SKEW_MILLIS / 1000.0;
    public static final long DEFAULT_WARN_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(5);

    private final long maxClockSkewMillis;
    private final long warnIntervalMillis;
    private final Logger logger;
    private final AtomicLong lastWarnMillis = new AtomicLong(Long.MIN_VALUE);

    public Rs350ClockSanitizer() {
        this(DEFAULT_MAX_CLOCK_SKEW_MILLIS, DEFAULT_WARN_INTERVAL_MILLIS, DEFAULT_LOGGER);
    }

    public Rs350ClockSanitizer(long maxClockSkewMillis, long warnIntervalMillis, Logger logger) {
        this.maxClockSkewMillis = Math.max(0L, maxClockSkewMillis);
        this.warnIntervalMillis = Math.max(0L, warnIntervalMillis);
        this.logger = logger != null ? logger : DEFAULT_LOGGER;
    }

    /**
     * Returns {@code deviceTimeMillis} if it is positive and within the allowed
     * clock-skew tolerance of {@code serverNowMillis}; otherwise returns
     * {@code serverNowMillis} and emits a rate-limited warning.
     */
    public long sanitizeTimestampMillis(Long deviceTimeMillis, long serverNowMillis, String streamLabel) {
        if (deviceTimeMillis == null || deviceTimeMillis <= 0L) {
            return serverNowMillis;
        }
        long skewMillis = deviceTimeMillis - serverNowMillis;
        if (Math.abs(skewMillis) <= maxClockSkewMillis) {
            return deviceTimeMillis;
        }
        warnRateLimited(deviceTimeMillis, serverNowMillis, skewMillis, streamLabel);
        return serverNowMillis;
    }

    /**
     * Seconds-based counterpart of {@link #sanitizeTimestampMillis(Long, long, String)}
     * for downstream SWE epoch-second records.
     */
    public double sanitizeEpochSeconds(double deviceEpochSeconds, double serverNowSeconds, String streamLabel) {
        if (!Double.isFinite(deviceEpochSeconds) || deviceEpochSeconds <= 0.0) {
            return serverNowSeconds;
        }
        if (!Double.isFinite(serverNowSeconds) || serverNowSeconds <= 0.0) {
            return deviceEpochSeconds;
        }
        double skewSeconds = deviceEpochSeconds - serverNowSeconds;
        if (Math.abs(skewSeconds) <= (maxClockSkewMillis / 1000.0)) {
            return deviceEpochSeconds;
        }
        long deviceMillis = Math.round(deviceEpochSeconds * 1000.0);
        long serverMillis = Math.round(serverNowSeconds * 1000.0);
        warnRateLimited(deviceMillis, serverMillis, deviceMillis - serverMillis, streamLabel);
        return serverNowSeconds;
    }

    private void warnRateLimited(long deviceMillis, long serverMillis, long skewMillis, String streamLabel) {
        long prev = lastWarnMillis.get();
        if (prev != Long.MIN_VALUE && serverMillis - prev < warnIntervalMillis) {
            return;
        }
        if (lastWarnMillis.compareAndSet(prev, serverMillis)) {
            logger.warn(
                    "RS-350 device clock skew detected on {} (device={}, server={}, skew={}s > +/-{}s); "
                            + "substituting server UTC time. Sync the RS-350 RTC via outdoor GPS lock or RadAssist/RadMobile.",
                    streamLabel != null ? streamLabel : "unknown",
                    Instant.ofEpochMilli(deviceMillis),
                    Instant.ofEpochMilli(serverMillis),
                    skewMillis / 1000L,
                    maxClockSkewMillis / 1000L);
        }
    }
}
