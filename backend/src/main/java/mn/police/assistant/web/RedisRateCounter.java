package mn.police.assistant.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Counters in redis, so a limit holds across backend instances. The key is
 * created with its expiry (SET NX EX) before it is incremented, so a counter
 * never outlives its window even if the process dies in between.
 *
 * <p>If redis cannot be reached, counting goes on in memory, per instance:
 * limits loosen while redis is down, but they are not lifted, and the chat
 * keeps answering.
 */
@Component
public class RedisRateCounter implements RateCounter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateCounter.class);
    private static final String PREFIX = "traffic:rate:";

    private final StringRedisTemplate redis;
    private final MemoryRateCounter fallback = new MemoryRateCounter();
    private final AtomicLong lastWarning = new AtomicLong();

    public RedisRateCounter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public long hit(String key, Duration window) {
        try {
            redis.opsForValue().setIfAbsent(PREFIX + key, "0", window);
            Long n = redis.opsForValue().increment(PREFIX + key);
            return n == null ? 0 : n;
        } catch (RuntimeException e) {
            warn(e);
            return fallback.hit(key, window);
        }
    }

    @Override
    public long count(String key) {
        try {
            String v = redis.opsForValue().get(PREFIX + key);
            return v == null ? 0 : Long.parseLong(v);
        } catch (RuntimeException e) {
            warn(e);
            return fallback.count(key);
        }
    }

    @Override
    public void reset(String key) {
        fallback.reset(key);
        try {
            redis.delete(PREFIX + key);
        } catch (RuntimeException e) {
            warn(e);
        }
    }

    /** At most once a minute: a redis outage is one problem, not one per request. */
    private void warn(RuntimeException e) {
        long now = System.currentTimeMillis();
        long last = lastWarning.get();
        if (now - last > 60_000 && lastWarning.compareAndSet(last, now)) {
            log.warn("rate limits counted in memory, redis unavailable: {}", e.toString());
        }
    }
}
