package mn.police.assistant.chat;

import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import org.springframework.ai.chat.model.ToolContext;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * What the tools actually returned during one chat request.
 *
 * <p>The model writes the final JSON by copying from tool results. Copying is
 * where a small model transposes digits, keeps a figure the tool never
 * returned, or cites a chunk it never saw. The ledger is the record the
 * answer is checked against afterwards, so "amounts come only from the
 * tables" is enforced at the output, not only asked for in the prompt. The
 * penalty and the deadlines an answer shows are not copied at all: the
 * service takes them from here (AnswerValidator.penaltyFor, deadlinesFor).
 *
 * <p>One instance per request, passed to the tools through Spring AI's
 * {@link ToolContext}. Tools called outside a chat request (tests, scripts)
 * get a detached ledger that nobody reads.
 */
public final class ToolLedger {

    public static final String KEY = "mn.police.assistant.ledger";

    /** Progress shown while the answer is being prepared. */
    public enum Step {
        SEARCH("Хууль тогтоомжоос хайж байна"),
        ARTICLE("Хуулийн заалтыг уншиж байна"),
        PENALTY("Торгуулийн хэмжээг тооцоолж байна"),
        DEADLINES("Хугацааг шалгаж байна"),
        PROCEDURE("Журам хайж байна"),
        ESCALATE("Холбогдох байгууллагыг тодорхойлж байна"),
        WRITING("Хариултыг бичиж байна"),
        CHECKING("Хариултыг шалгаж байна");

        public final String mn;

        Step(String mn) { this.mn = mn; }
    }

    private final Consumer<Step> progress;
    private final Set<String> chunkIds = ConcurrentHashMap.newKeySet();
    private final Map<String, String> chunkTexts = new ConcurrentHashMap<>();
    private final List<PenaltyCall> penalties = new CopyOnWriteArrayList<>();
    private final List<List<Deadline>> deadlineCalls = new CopyOnWriteArrayList<>();
    private volatile Long mntPerUnit;

    /**
     * One range calculatePenalty returned and the provision it was asked
     * for: the law, the article as stored, and the part (null for the whole
     * article), as LawTools normalised them.
     */
    public record PenaltyCall(String law, String article, String part, PenaltyRange range) {}

    public ToolLedger(Consumer<Step> progress) {
        this.progress = progress == null ? s -> {} : progress;
    }

    public static ToolLedger of(ToolContext ctx) {
        if (ctx != null && ctx.getContext() != null
                && ctx.getContext().get(KEY) instanceof ToolLedger l) {
            return l;
        }
        return new ToolLedger(null);
    }

    public void step(Step s) {
        try {
            progress.accept(s);
        } catch (RuntimeException ignored) {
            // A closed client connection must not fail the tool call.
        }
    }

    public void sawChunks(Collection<String> ids) {
        ids.stream().filter(Objects::nonNull).forEach(chunkIds::add);
    }

    /**
     * A chunk together with the text the tool returned for it, which is what
     * a quotation of it is checked against. Returned twice (a search hit cut
     * short, then the whole article), the longer text is kept.
     */
    public void sawChunk(String id, String text) {
        if (id == null) return;
        chunkIds.add(id);
        if (text != null) chunkTexts.merge(id, text, (a, b) -> a.length() >= b.length() ? a : b);
    }

    public void penalty(String law, String article, String part, PenaltyRange p, long mntPerUnit) {
        this.mntPerUnit = mntPerUnit;
        if (p != null) penalties.add(new PenaltyCall(law, article, part, p));
    }

    /** What one getDeadlines call returned, in its order: shortest window first. */
    public void deadlines(List<Deadline> ds) {
        deadlineCalls.add(List.copyOf(ds));
        ds.forEach(d -> chunkIds.add(d.chunkId()));
    }

    public Set<String> chunkIds() { return Set.copyOf(chunkIds); }

    /** The text a tool returned for this chunk; empty when none did (a deadline's source chunk). */
    public Optional<String> chunkText(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(chunkTexts.get(id));
    }

    /** Every range calculatePenalty returned, in the order asked. */
    public List<PenaltyRange> penalties() { return penalties.stream().map(PenaltyCall::range).toList(); }

    public List<PenaltyCall> penaltyCalls() { return List.copyOf(penalties); }

    /** Every deadline getDeadlines returned, call after call. */
    public List<Deadline> deadlines() { return deadlineCalls.stream().flatMap(List::stream).toList(); }

    /** What each getDeadlines call returned, in the order called. */
    public List<List<Deadline>> deadlineCalls() { return List.copyOf(deadlineCalls); }

    public Optional<Long> mntPerUnit() { return Optional.ofNullable(mntPerUnit); }

    /** The deadline a tool returned with this id. */
    public Optional<Deadline> deadline(Long id) {
        return id == null ? Optional.empty() : deadlines().stream().filter(d -> id.equals(d.id())).findFirst();
    }

    public boolean knowsDeadline(Long id) {
        return deadline(id).isPresent();
    }
}
