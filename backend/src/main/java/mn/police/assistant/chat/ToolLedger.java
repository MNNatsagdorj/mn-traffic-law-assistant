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
 * <p>The model writes the final JSON, including the penalty and deadline
 * blocks, by copying from tool results. Copying is where an 8B model
 * transposes digits, keeps a figure the tool never returned, or cites a chunk
 * it never saw. The ledger is the record the answer is checked against
 * afterwards, so "amounts come only from the tables" is enforced at the
 * output, not only asked for in the prompt.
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
        CHECKING("Хариултыг шалгаж байна");

        public final String mn;

        Step(String mn) { this.mn = mn; }
    }

    private final Consumer<Step> progress;
    private final Set<String> chunkIds = ConcurrentHashMap.newKeySet();
    private final Map<String, String> chunkTexts = new ConcurrentHashMap<>();
    private final List<PenaltyRange> penalties = new CopyOnWriteArrayList<>();
    private final List<Deadline> deadlines = new CopyOnWriteArrayList<>();
    private volatile Long mntPerUnit;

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

    public void penalty(PenaltyRange p, long mntPerUnit) {
        this.mntPerUnit = mntPerUnit;
        if (p != null) penalties.add(p);
    }

    public void deadlines(List<Deadline> ds) {
        deadlines.addAll(ds);
        ds.forEach(d -> chunkIds.add(d.chunkId()));
    }

    public Set<String> chunkIds() { return Set.copyOf(chunkIds); }

    /** The text a tool returned for this chunk; empty when none did (a deadline's source chunk). */
    public Optional<String> chunkText(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(chunkTexts.get(id));
    }

    public List<PenaltyRange> penalties() { return List.copyOf(penalties); }

    public List<Deadline> deadlines() { return List.copyOf(deadlines); }

    public Optional<Long> mntPerUnit() { return Optional.ofNullable(mntPerUnit); }

    /**
     * The recorded result the model's penalty block was copied from. Every
     * figure the model did write must equal the recorded one; figures it left
     * out are filled from the record.
     */
    public Optional<PenaltyRange> matchPenalty(PenaltyRange m) {
        if (m == null || (m.unitsMin() == null && m.unitsMax() == null
                && m.mntMin() == null && m.mntMax() == null)) {
            return Optional.empty();
        }
        return penalties.stream()
                .filter(r -> agrees(m.unitsMin(), r.unitsMin())
                        && agrees(m.unitsMax(), r.unitsMax())
                        && agrees(m.mntMin(), r.mntMin())
                        && agrees(m.mntMax(), r.mntMax())
                        && agrees(m.licenceMonthsMin(), r.licenceMonthsMin())
                        && agrees(m.licenceMonthsMax(), r.licenceMonthsMax())
                        && agrees(m.detentionDaysMin(), r.detentionDaysMin())
                        && agrees(m.detentionDaysMax(), r.detentionDaysMax()))
                .findFirst();
    }

    /**
     * The recorded deadline the model's entry was copied from: same window,
     * same basis, and the same source chunk when the model gave one. Without
     * a chunk id the window must identify exactly one recorded deadline.
     */
    public Optional<Deadline> matchDeadline(Deadline m) {
        if (m == null) return Optional.empty();
        List<Deadline> hits = deadlines.stream()
                .filter(r -> m.value() == r.value()
                        && Objects.equals(m.unit(), r.unit())
                        && Objects.equals(m.dayBasis(), r.dayBasis())
                        && agrees(m.kind(), r.kind())
                        && agrees(m.chunkId(), r.chunkId()))
                .distinct()
                .toList();
        if (hits.size() == 1) return Optional.of(hits.get(0));
        if (m.chunkId() != null && !hits.isEmpty()) return Optional.of(hits.get(0));
        return Optional.empty();
    }

    public boolean knowsDeadline(Long id) {
        return id != null && deadlines.stream().anyMatch(d -> id.equals(d.id()));
    }

    /** A value the model wrote must equal the recorded one; an omitted value is fine. */
    private static boolean agrees(Object model, Object recorded) {
        return model == null || model.equals(recorded);
    }
}
