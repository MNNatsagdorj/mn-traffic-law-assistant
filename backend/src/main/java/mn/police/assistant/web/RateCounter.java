package mn.police.assistant.web;

import java.time.Duration;

/**
 * Fixed-window counters for request limits: sign-in failures, questions per
 * client. Shared by every backend instance through redis
 * ({@link RedisRateCounter}); kept in memory for tests and while redis is
 * down ({@link MemoryRateCounter}).
 */
public interface RateCounter {

    /** Adds one to {@code key}; a new key lives {@code window}. Returns the count. */
    long hit(String key, Duration window);

    /** The count now, 0 for none. */
    long count(String key);

    void reset(String key);
}
