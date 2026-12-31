package com.king.esb.governance.ratelimit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the atomic Lua-based {@link RedisRateLimiter}. The atomicity itself is guaranteed
 * by Redis executing the script as one indivisible step; these tests pin the contract: script
 * invocation with the right key and window, limit enforcement, and fail-open behaviour.
 */
@ExtendWith(MockitoExtension.class)
class RedisRateLimiterTest {

    @Mock
    private StringRedisTemplate redis;

    @Test
    void invokesAtomicScriptWithKeyAndWindow() {
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), eq("60"))).thenReturn(1L);

        new RedisRateLimiter(redis).tryAcquire("esb:rl:order-api:10.0.0.1", 5, 60);

        verify(redis).execute(any(), eq(List.of("esb:rl:order-api:10.0.0.1")), eq("60"));
    }

    @Test
    void allowsRequestsWhileCounterIsWithinLimit() {
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), eq("60"))).thenReturn(3L);

        assertThat(new RedisRateLimiter(redis).tryAcquire("key", 5, 60)).isTrue();
    }

    @Test
    void rejectsRequestOnceCounterExceedsLimit() {
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), eq("60"))).thenReturn(6L);

        assertThat(new RedisRateLimiter(redis).tryAcquire("key", 5, 60)).isFalse();
    }

    @Test
    void failsOpenWhenRedisReturnsNoCount() {
        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), eq("60"))).thenReturn(null);

        assertThat(new RedisRateLimiter(redis).tryAcquire("key", 5, 60)).isTrue();
    }

    @Test
    void skipsRedisWhenLimitIsNotPositive() {
        assertThat(new RedisRateLimiter(redis).tryAcquire("key", 0, 60)).isTrue();

        verifyNoInteractions(redis);
    }
}
