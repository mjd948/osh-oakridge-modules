/*******************************************************************************
 * The contents of this file are subject to the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one
 * at http://mozilla.org/MPL/2.0/.
 *******************************************************************************/

package com.botts.impl.service.bucket.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Shared, zero-dependency, memory-bounded per-key token bucket rate limiter for
 * post-authentication HTTP ingest endpoints.
 *
 * <p>Uses monotonic {@link System#nanoTime()} ticks so NTP wall-clock jumps never stall
 * or bypass throttling, caps tracked keys at {@value #MAX_KEYS} with stale-entry eviction
 * so an attacker cannot exhaust heap via high-cardinality keys, and rate-limits warning
 * log emission per key.</p>
 */
public final class IngestRateLimiter {

    public static final int MAX_KEYS = 4_096;
    private static final long STALE_NANOS = 5L * 60L * 1_000_000_000L;
    private static final long WARN_INTERVAL_NANOS = 60L * 1_000_000_000L;

    public record Decision(boolean allowed, int retryAfterSeconds, boolean shouldLogWarning) {}

    private static final class BucketState {
        double tokens;
        long lastRefillNanos;
        volatile long lastAccessNanos;
        long lastWarnNanos = Long.MIN_VALUE;

        BucketState(double initialTokens, long nowNanos) {
            this.tokens = initialTokens;
            this.lastRefillNanos = nowNanos;
            this.lastAccessNanos = nowNanos;
        }
    }

    private final double refillPerSecond;
    private final double burstCapacity;
    private final int maxKeys;
    private final LongSupplier nanoClock;
    private final ConcurrentHashMap<String, BucketState> buckets = new ConcurrentHashMap<>();

    public IngestRateLimiter(double refillPerSecond, double burstCapacity) {
        this(refillPerSecond, burstCapacity, MAX_KEYS, System::nanoTime);
    }

    public IngestRateLimiter(double refillPerSecond, double burstCapacity, int maxKeys, LongSupplier nanoClock) {
        if (!(refillPerSecond > 0.0) || !Double.isFinite(refillPerSecond)) {
            throw new IllegalArgumentException("refillPerSecond must be finite and positive");
        }
        if (!(burstCapacity >= 1.0) || !Double.isFinite(burstCapacity)) {
            throw new IllegalArgumentException("burstCapacity must be finite and >= 1");
        }
        this.refillPerSecond = refillPerSecond;
        this.burstCapacity = burstCapacity;
        this.maxKeys = Math.max(16, maxKeys);
        this.nanoClock = nanoClock != null ? nanoClock : System::nanoTime;
    }

    public Decision tryAcquire(String rawKey) {
        String key = (rawKey == null || rawKey.isBlank()) ? "anonymous" : rawKey;
        long now = nanoClock.getAsLong();

        if (!buckets.containsKey(key) && buckets.size() >= maxKeys) {
            evictStaleOrOldest(now);
        }

        BucketState state = buckets.computeIfAbsent(key, ignored -> new BucketState(burstCapacity, now));
        synchronized (state) {
            long elapsedNanos = Math.max(0L, now - state.lastRefillNanos);
            if (elapsedNanos > 0L) {
                double added = (elapsedNanos / 1_000_000_000.0) * refillPerSecond;
                state.tokens = Math.min(burstCapacity, state.tokens + added);
                state.lastRefillNanos = now;
            }
            state.lastAccessNanos = now;

            if (state.tokens >= 1.0) {
                state.tokens -= 1.0;
                return new Decision(true, 0, false);
            }

            double deficit = Math.max(0.001, 1.0 - state.tokens);
            int retryAfter = Math.max(1, (int) Math.ceil(deficit / refillPerSecond));
            boolean warn = (state.lastWarnNanos == Long.MIN_VALUE)
                    || ((now - state.lastWarnNanos) >= WARN_INTERVAL_NANOS);
            if (warn) {
                state.lastWarnNanos = now;
            }
            return new Decision(false, retryAfter, warn);
        }
    }

    public int trackedKeyCount() {
        return buckets.size();
    }

    public void clear() {
        buckets.clear();
    }

    private void evictStaleOrOldest(long now) {
        for (Map.Entry<String, BucketState> entry : buckets.entrySet()) {
            if ((now - entry.getValue().lastAccessNanos) >= STALE_NANOS) {
                buckets.remove(entry.getKey(), entry.getValue());
            }
        }
        if (buckets.size() < maxKeys) {
            return;
        }
        List<Map.Entry<String, BucketState>> snapshot = new ArrayList<>(buckets.entrySet());
        snapshot.sort(Comparator.comparingLong(e -> e.getValue().lastAccessNanos));
        int toRemove = Math.max(1, snapshot.size() / 4);
        for (int i = 0; i < toRemove && i < snapshot.size(); i++) {
            Map.Entry<String, BucketState> victim = snapshot.get(i);
            buckets.remove(victim.getKey(), victim.getValue());
        }
    }
}
