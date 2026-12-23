package mn.police.assistant.admin;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import mn.police.assistant.admin.AccountRepository.Account;
import mn.police.assistant.admin.AccountRepository.AccountEvent;
import mn.police.assistant.auth.Passwords;
import mn.police.assistant.auth.SecondFactorRepository;
import mn.police.assistant.web.ApiError;
import mn.police.assistant.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Super-admin: the review desk's accounts. Creates qa and official accounts,
 * renames them, changes their role, resets their password or their second
 * sign-in factor, disables and enables them. Super-admin accounts are not managed here (008_admin.sql:
 * the owner makes them in psql), and neither is one's own account, apart from
 * the password (/api/auth/password).
 *
 * <p>A changed role, a reset password or second factor, or a disabled account
 * ends that account's sessions at their next request (StaleSessionFilter).
 */
@RestController
@RequestMapping("/api/admin/accounts")
@ApiResponse(responseCode = "400", description = "A field is missing or malformed",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
@ApiResponse(responseCode = "401", description = "Not signed in")
@ApiResponse(responseCode = "403", description = "Not a super-admin, a super-admin's or one's own account, or no CSRF token",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
public class AccountController {

    static final Set<String> ROLES = Set.of("qa", "official");
    static final String USERNAME_FORMAT =
            "Нэвтрэх нэр 2–40 тэмдэгт байна: латин жижиг үсэг, тоо, цэг, зураас, доогуур зураас.";
    static final String DISPLAY_NAME = "Харагдах нэрийг 1–80 тэмдэгтээр оруулна уу.";
    static final String ROLE = "Эрх нь qa эсвэл official байна.";
    static final String EXISTS = "Энэ нэвтрэх нэр бүртгэлтэй байна.";
    static final String NOT_FOUND = "Ийм бүртгэл олдсонгүй.";
    static final String OWN = "Өөрийн бүртгэлийг энд өөрчлөхгүй. Нууц үгээ дээд хэсгийн цэснээс солино.";
    static final String SUPERADMIN = "Супер админы бүртгэлийг зөвхөн өгөгдлийн сангаас (psql) өөрчилнө.";

    private final AccountRepository accounts;
    private final Passwords passwords;
    private final SecondFactorRepository factors;

    public AccountController(AccountRepository accounts, Passwords passwords, SecondFactorRepository factors) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.factors = factors;
    }

    public record NewAccount(String username, String displayName, String role, String password) {}

    /** Either field may be left out. */
    public record AccountChange(String displayName, String role) {}

    public record PasswordReset(String password) {}

    @GetMapping
    public List<Account> list() {
        return accounts.list();
    }

    @PostMapping
    @ApiResponse(responseCode = "201", description = "Created")
    @ApiResponse(responseCode = "409", description = "The username is taken",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<Account> create(@RequestBody NewAccount body, @Parameter(hidden = true) Authentication auth) {
        String username = body.username() == null ? "" : body.username().strip().toLowerCase(Locale.ROOT);
        if (!username.matches("[a-z0-9._-]{2,40}")) throw bad(USERNAME_FORMAT);
        String name = displayName(body.displayName());
        if (name == null) throw bad(DISPLAY_NAME);
        String role = role(body.role());
        if (role == null) throw bad(ROLE);
        String hash = passwords.hash(body.password());
        try {
            accounts.create(auth.getName(), username, name, role, hash);
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, EXISTS);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(accounts.find(username).orElseThrow());
    }

    @PatchMapping("/{username}")
    @ApiResponse(responseCode = "404", description = "No such account",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public Account change(@PathVariable String username, @RequestBody AccountChange body,
                          @Parameter(hidden = true) Authentication auth) {
        Account target = target(username, auth);
        String name = null, role = null;
        if (body.displayName() != null && (name = displayName(body.displayName())) == null) throw bad(DISPLAY_NAME);
        if (body.role() != null && (role = role(body.role())) == null) throw bad(ROLE);
        accounts.change(auth.getName(), target.username(), name, role);
        return accounts.find(target.username()).orElseThrow();
    }

    /** The account's other sessions end; it signs in again with the new password. */
    @PostMapping("/{username}/password")
    @ApiResponse(responseCode = "204", description = "Changed")
    @ApiResponse(responseCode = "404", description = "No such active account",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<Void> resetPassword(@PathVariable String username, @RequestBody PasswordReset body,
                                              @Parameter(hidden = true) Authentication auth) {
        Account target = target(username, auth);
        String hash = passwords.hash(body.password());
        if (!accounts.setPassword(auth.getName(), target.username(), hash)) {
            throw new ApiException(HttpStatus.NOT_FOUND, NOT_FOUND);
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * A lost or replaced phone: the account's second factor is removed, its
     * sessions end, and it sets a new one up at its next sign-in.
     */
    @PostMapping("/{username}/second-factor/reset")
    @ApiResponse(responseCode = "404", description = "No such account",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public Account resetSecondFactor(@PathVariable String username, @Parameter(hidden = true) Authentication auth) {
        Account target = target(username, auth);
        factors.reset(auth.getName(), target.username());
        return accounts.find(target.username()).orElseThrow();
    }

    @PostMapping("/{username}/disable")
    @ApiResponse(responseCode = "404", description = "No such account",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public Account disable(@PathVariable String username, @Parameter(hidden = true) Authentication auth) {
        Account target = target(username, auth);
        accounts.setDisabled(auth.getName(), target.username(), true);
        return accounts.find(target.username()).orElseThrow();
    }

    @PostMapping("/{username}/enable")
    @ApiResponse(responseCode = "404", description = "No such account",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public Account enable(@PathVariable String username, @Parameter(hidden = true) Authentication auth) {
        Account target = target(username, auth);
        accounts.setDisabled(auth.getName(), target.username(), false);
        return accounts.find(target.username()).orElseThrow();
    }

    /** Every change to every account, super-admins' and changes made in psql included. */
    @GetMapping("/events")
    public List<AccountEvent> events(@RequestParam(required = false) String username,
                                     @RequestParam(required = false) Long before,
                                     @RequestParam(defaultValue = "50") int limit) {
        String u = username == null || username.isBlank() ? null : username.strip().toLowerCase(Locale.ROOT);
        return accounts.events(u, before, Math.clamp(limit, 1, 200));
    }

    /** An account this super-admin may change: exists, not its own, not a super-admin. */
    private Account target(String username, Authentication auth) {
        Account a = accounts.find(username.strip().toLowerCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, NOT_FOUND));
        if (a.username().equals(auth.getName())) throw new ApiException(HttpStatus.FORBIDDEN, OWN);
        if ("superadmin".equals(a.role())) throw new ApiException(HttpStatus.FORBIDDEN, SUPERADMIN);
        return a;
    }

    private static String displayName(String s) {
        String t = s == null ? "" : s.strip();
        return t.isEmpty() || t.length() > 80 ? null : t;
    }

    private static String role(String s) {
        String r = s == null ? "" : s.strip().toLowerCase(Locale.ROOT);
        return ROLES.contains(r) ? r : null;
    }

    private static ApiException bad(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, message);
    }
}
