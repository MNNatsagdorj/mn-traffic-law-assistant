package mn.police.assistant.auth;

import mn.police.assistant.web.RateCounter;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Limits password guessing, counted in failures within 15 minutes: 5 for one
 * name from one address, 20 for one address over all names. A correct
 * password clears the name's count. Once a limit is reached the password is
 * not even checked, so a guess inside the block teaches nothing.
 *
 * <p>Nothing locks an account for every address: anyone could then lock any
 * reviewer out by failing on purpose.
 */
@Component
public class LoginThrottle {

    public static final Duration WINDOW = Duration.ofMinutes(15);
    static final int PER_NAME_AND_ADDRESS = 5;
    static final int PER_ADDRESS = 20;
    public static final String TOO_MANY =
            "Хэт олон удаа буруу оролдлоо. 15 минутын дараа дахин оролдоно уу.";

    private final RateCounter counter;

    public LoginThrottle(RateCounter counter) {
        this.counter = counter;
    }

    public boolean blocked(String username, String address) {
        return counter.count(nameKey(username, address)) >= PER_NAME_AND_ADDRESS
                || counter.count(addressKey(address)) >= PER_ADDRESS;
    }

    public void failed(String username, String address) {
        counter.hit(nameKey(username, address), WINDOW);
        counter.hit(addressKey(address), WINDOW);
    }

    public void succeeded(String username, String address) {
        counter.reset(nameKey(username, address));
    }

    private static String nameKey(String username, String address) {
        String u = username.length() > 64 ? username.substring(0, 64) : username;
        return "login-name:" + address + "|" + u;
    }

    private static String addressKey(String address) {
        return "login-addr:" + address;
    }
}
