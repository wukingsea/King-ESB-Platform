package com.king.esb.governance.ratelimit;

import com.king.esb.core.spi.RateLimiter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

/**
 * Redis-backed fixed-window rate limiter sharing counters across nodes. The counter increment and
 * the window expiry run as a single atomic Lua script, so a crash between the two steps can never
 * leave a counter without a TTL (which would rate-limit the key forever). Counters that already
 * lack a TTL (e.g. created by earlier non-atomic versions) are healed on the next acquisition.
 * Infrastructure errors propagate so the {@link ResilientRateLimiter} can fail over.
 */
public class RedisRateLimiter implements RateLimiter {

    /**
     * Increments the counter and (re)applies the window expiry in one atomic step. The
     * {@code TTL < 0} guard also repairs legacy counters left without an expiry: without it, a key
     * whose original EXPIRE was lost would stay over-limit forever.
     */
    private static final DefaultRedisScript<Long> ACQUIRE_SCRIPT = new DefaultRedisScript<>(
            "local count = redis.call('INCR', KEYS[1]) "
                    + "if count == 1 or redis.call('TTL', KEYS[1]) < 0 then "
                    + "redis.call('EXPIRE', KEYS[1], ARGV[1]) end "
                    + "return count",
            Long.class);

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean tryAcquire(String key, int limit, int windowSeconds) {
        if (limit <= 0) {
            return true;
        }
        Long count = redis.execute(ACQUIRE_SCRIPT, List.of(key), String.valueOf(windowSeconds));
        if (count == null) {
            return true;
        }
        return count <= limit;
    }
}
