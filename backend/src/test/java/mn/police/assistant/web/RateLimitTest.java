package mn.police.assistant.web;

import mn.police.assistant.auth.LoginThrottle;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitTest {

    @Test
    void aWindowCountsThenStartsOver() throws Exception {
        MemoryRateCounter c = new MemoryRateCounter();
        assertThat(c.count("k")).isZero();
        assertThat(c.hit("k", Duration.ofMillis(150))).isEqualTo(1);
        assertThat(c.hit("k", Duration.ofMillis(150))).isEqualTo(2);
        assertThat(c.count("k")).isEqualTo(2);
        Thread.sleep(200);
        assertThat(c.count("k")).isZero();
        assertThat(c.hit("k", Duration.ofMillis(150))).isEqualTo(1);
        c.reset("k");
        assertThat(c.count("k")).isZero();
    }

    @Test
    void fiveFailuresBlockTheNameFromThatAddressOnly() {
        LoginThrottle t = new LoginThrottle(new MemoryRateCounter());
        for (int i = 0; i < 4; i++) t.failed("bat", "10.0.0.1");
        assertThat(t.blocked("bat", "10.0.0.1")).isFalse();
        t.failed("bat", "10.0.0.1");
        assertThat(t.blocked("bat", "10.0.0.1")).isTrue();
        assertThat(t.blocked("bat", "10.0.0.2")).as("another address").isFalse();
        assertThat(t.blocked("dorj", "10.0.0.1")).as("another name").isFalse();
    }

    @Test
    void aCorrectPasswordClearsTheNameButNotTheAddress() {
        LoginThrottle t = new LoginThrottle(new MemoryRateCounter());
        for (int i = 0; i < 4; i++) t.failed("bat", "10.0.0.1");
        t.succeeded("bat", "10.0.0.1");
        for (int i = 0; i < 4; i++) t.failed("bat", "10.0.0.1");
        assertThat(t.blocked("bat", "10.0.0.1")).isFalse();
    }

    @Test
    void twentyFailuresOverManyNamesBlockTheAddress() {
        LoginThrottle t = new LoginThrottle(new MemoryRateCounter());
        for (int i = 0; i < 20; i++) t.failed("user" + i, "10.0.0.9");
        assertThat(t.blocked("someone-new", "10.0.0.9")).isTrue();
        assertThat(t.blocked("someone-new", "10.0.0.10")).isFalse();
    }
}
