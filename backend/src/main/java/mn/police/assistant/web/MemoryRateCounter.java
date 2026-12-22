package mn.police.assistant.web;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counters in this process only: in tests, and as {@link RedisRateCounter}'s
 * stand-in while redis cannot be reached (each instance then counts alone).
 */
public class MemoryRateCounter implements RateCounter {

    private static final int SWEEP_AT = 10_000;

    private record Window(long count, long endsAt) {}

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    public long hit(String key, Duration window) {
        long now = System.currentTimeMillis();
        if (windows.size() > SWEEP_AT) windows.values().removeIf(w -> w.endsAt() <= now);
        return windows.compute(key, (k, w) -> w == null || w.endsAt() <= now
                ? new Window(1, now + window.toMillis())
                : new Window(w.count() + 1, w.endsAt())).count();
    }

    @Override
    public long count(String key) {
        Window w = windows.get(key);
        return w == null || w.endsAt() <= System.currentTimeMillis() ? 0 : w.count();
    }

    @Override
    public void reset(String key) {
        windows.remove(key);
    }

    /** Tests: forget every count. */
    public void clear() {
        windows.clear();
    }
}
