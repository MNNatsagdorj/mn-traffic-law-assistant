package mn.police.assistant.qalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import mn.police.assistant.chat.AnswerContract;
import mn.police.assistant.chat.AnswerContract.Citation;
import mn.police.assistant.pii.PiiCipher;
import mn.police.assistant.pii.PiiKeys;
import mn.police.assistant.qalog.QaLogRepository.NewRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Objects;

/**
 * Appends one qa_log row per answered question (008_admin.sql). The question
 * and the answer are encrypted ({@link PiiCipher}); the client address is
 * kept only as a keyed hash. What stays readable holds no personal data:
 * which chunks were retrieved and cited, the model, grounded or refused and
 * why (010_refusal_reason.sql), the confidence, the time taken. A row that
 * cannot be written is logged and dropped: the citizen still gets the answer.
 */
@Component
public class QaLogWriter {

    static final String QUESTION = "qa_log.question";
    static final String ANSWER = "qa_log.answer";

    private static final Logger log = LoggerFactory.getLogger(QaLogWriter.class);

    private final QaLogRepository qaLog;
    private final PiiKeys keys;
    private final ObjectMapper json;
    private final String model;

    public QaLogWriter(QaLogRepository qaLog, PiiKeys keys, ObjectMapper json,
                       @Value("${spring.ai.openai.chat.options.model:unknown}") String model) {
        this.qaLog = qaLog;
        this.keys = keys;
        this.json = json;
        this.model = model;
    }

    /** Characters of a refusal reason kept: the validator's are far shorter. */
    static final int REASON_CHARS = 300;

    /**
     * @param retrieved     the chunk ids the tools returned during the request
     * @param refusalReason why the model's answer failed validation and was replaced
     *                      by a refusal (AnswerValidator: rule names, chunk ids and
     *                      figures, never the question), or null when it was served
     * @param client        the client address, or null
     */
    public void record(String question, AnswerContract answer, Collection<String> retrieved,
                       String refusalReason, long latencyMs, String client) {
        record(question, answer, retrieved, refusalReason, latencyMs, client, model);
    }

    /**
     * @param answeredBy what answered in place of the configured model: a
     *                   reviewed answer ("faq:12", ChatService.FAQ_MODEL)
     */
    public void record(String question, AnswerContract answer, Collection<String> retrieved,
                       String refusalReason, long latencyMs, String client, String answeredBy) {
        PiiCipher cipher = keys.current().orElse(null);
        if (cipher == null) return;
        try {
            String[] cited = answer.citations() == null ? new String[0] : answer.citations().stream()
                    .filter(Objects::nonNull).map(Citation::chunkId).filter(Objects::nonNull)
                    .distinct().toArray(String[]::new);
            qaLog.insert(new NewRow(
                    retrieved.stream().sorted().toArray(String[]::new),
                    cited,
                    answeredBy,
                    answer.isGrounded(),
                    refusalReason != null,
                    (int) Math.min(latencyMs, Integer.MAX_VALUE),
                    cipher.encrypt(question, QUESTION),
                    cipher.encrypt(json.writeValueAsString(answer), ANSWER),
                    cipher.keyId(),
                    cipher.clientHash(client),
                    answer.confidence() == null ? null : answer.confidence().name(),
                    refusalReason == null || refusalReason.length() <= REASON_CHARS
                            ? refusalReason : refusalReason.substring(0, REASON_CHARS)));
        } catch (Exception e) {
            // Never the question: the exception names the statement, not its values.
            log.warn("question not logged: {}", e.getClass().getSimpleName());
        }
    }
}
