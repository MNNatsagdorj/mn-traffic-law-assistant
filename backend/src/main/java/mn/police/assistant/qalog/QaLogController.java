package mn.police.assistant.qalog;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import mn.police.assistant.chat.AnswerContract;
import mn.police.assistant.pii.PiiCipher;
import mn.police.assistant.pii.PiiKeys;
import mn.police.assistant.qalog.QaLogRepository.Access;
import mn.police.assistant.qalog.QaLogRepository.QuestionRow;
import mn.police.assistant.qalog.QaLogRepository.Sealed;
import mn.police.assistant.web.ApiError;
import mn.police.assistant.web.ApiException;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;
import java.util.List;

/**
 * Super-admin: the question log. The list shows what is stored in the clear
 * (when, which chunks, grounded or not, how often each row was opened). A
 * question and its answer are shown one at a time, after a reason is given;
 * the database records who, when and why before it hands over the ciphertext
 * (reveal_question, 008_admin.sql), and every such record is listed here too.
 */
@RestController
@RequestMapping("/api/admin/questions")
@ApiResponse(responseCode = "401", description = "Not signed in")
@ApiResponse(responseCode = "403", description = "Not a super-admin, or no CSRF token",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
public class QaLogController {

    static final int MIN_REASON = 10;
    static final int MAX_REASON = 1000;
    static final String REASON = "Үзэх шалтгаанаа 10–1000 тэмдэгтээр бичнэ үү.";
    static final String NOT_FOUND = "Ийм асуулт олдсонгүй. Хадгалах хугацаа дууссан байж болно.";
    static final String NO_KEY = "Шифрийн түлхүүр тохируулаагүй тул асуултыг харуулах боломжгүй.";
    static final String NOT_SUPERADMIN = "Зөвхөн идэвхтэй супер админ асуулт үзнэ.";
    static final String UNREADABLE = "Хадгалсан утгыг тайлж чадсангүй: түлхүүр таарахгүй байна.";

    private final QaLogRepository qaLog;
    private final PiiKeys keys;
    private final ObjectMapper json;

    public QaLogController(QaLogRepository qaLog, PiiKeys keys, ObjectMapper json) {
        this.qaLog = qaLog;
        this.keys = keys;
        this.json = json;
    }

    public record RevealRequest(String reason) {}

    /** @param accessId the pii_access row that records this reading */
    public record Revealed(long id, String question, AnswerContract answer, long accessId) {}

    /** Newest first, older than {@code before} when given. */
    @GetMapping
    public List<QuestionRow> list(@RequestParam(required = false) Long before,
                                  @RequestParam(defaultValue = "false") boolean ungroundedOnly,
                                  @RequestParam(defaultValue = "50") int limit) {
        return qaLog.list(before, ungroundedOnly, Math.clamp(limit, 1, 200));
    }

    @PostMapping("/{id}/reveal")
    @ApiResponse(responseCode = "400", description = "No reason, or one too short or too long",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "404", description = "No such question (or past retention)",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "The key for this row is not configured",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public Revealed reveal(@PathVariable long id, @RequestBody RevealRequest body,
                           @Parameter(hidden = true) Authentication auth) {
        String reason = body.reason() == null ? "" : body.reason().strip();
        if (reason.length() < MIN_REASON || reason.length() > MAX_REASON) {
            throw new ApiException(HttpStatus.BAD_REQUEST, REASON);
        }
        // The key first: a reading that cannot succeed is not recorded as one.
        String keyId = qaLog.keyIdOf(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, NOT_FOUND));
        PiiCipher cipher = keys.forId(keyId)
                .orElseThrow(() -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, NO_KEY));

        Sealed s;
        try {
            s = qaLog.reveal(auth.getName(), id, reason);
        } catch (DataAccessException e) {
            String state = NestedExceptionUtils.getMostSpecificCause(e) instanceof SQLException x ? x.getSQLState() : null;
            if ("42501".equals(state)) throw new ApiException(HttpStatus.FORBIDDEN, NOT_SUPERADMIN);
            if ("P0002".equals(state)) throw new ApiException(HttpStatus.NOT_FOUND, NOT_FOUND);
            throw e;
        }
        try {
            String question = cipher.decrypt(s.questionEnc(), QaLogWriter.QUESTION);
            AnswerContract answer = json.readerFor(AnswerContract.class)
                    .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(cipher.decrypt(s.answerEnc(), QaLogWriter.ANSWER));
            return new Revealed(id, question, answer, s.accessId());
        } catch (Exception e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, UNREADABLE);
        }
    }

    /** Every reading, newest first: who, when, which question, why. */
    @GetMapping("/access")
    public List<Access> access(@RequestParam(required = false) Long before,
                               @RequestParam(defaultValue = "50") int limit) {
        return qaLog.access(before, Math.clamp(limit, 1, 200));
    }
}
