package mn.police.assistant.faq;

import mn.police.assistant.chat.AnswerContract;
import mn.police.assistant.chat.AnswerContract.Citation;
import mn.police.assistant.chat.AnswerContract.Confidence;
import mn.police.assistant.chat.AnswerContract.Reviewed;
import mn.police.assistant.chat.AnswerValidator;
import mn.police.assistant.faq.FaqRepository.Faq;
import mn.police.assistant.faq.FaqRepository.Match;
import mn.police.assistant.retrieval.Chunk;
import mn.police.assistant.retrieval.ChunkRepository;
import mn.police.assistant.retrieval.EmbeddingClient;
import mn.police.assistant.retrieval.LatinMongolian;
import mn.police.assistant.tools.LawTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Serves an answer staff wrote and an official approved (011_faq.sql) to a
 * question close enough to one of the wordings it was written for, at once
 * and without the model; and offers the question of one that is near, for
 * the reader to take its answer if it is what they asked.
 *
 * <p>Close enough is two things. A cosine similarity of the two embeddings
 * (bge-m3, as the search uses) of at least {@code app.faq.min-similarity};
 * and the same licence categories and numbers in both ({@link #codes}). The
 * embedding does not tell "B" from "C": asked what a C licence covers, the
 * answer for a B licence was 0.86 near, nearer than half the paraphrases of
 * its own question (README). A question is read as the search reads it,
 * Latin letters in Cyrillic and from a capital ({@link LatinMongolian#asSearched}),
 * and so is every wording.
 *
 * <p>Near is {@code app.faq.offer-similarity} or more, with the same
 * categories and numbers. Nothing tells a paraphrase from another question
 * on the same subject: not this embedding, not a reranker, not the 4B asked
 * to judge (README item 44). Letting a drunk person drive was 0.911 near
 * "caught driving drunk", and most real paraphrases fell lower. The reader
 * knows which they asked: offered the question, they take its answer or not,
 * and the model writes its own meanwhile.
 *
 * <p>Nothing here may fail a question: when the embedding server or the
 * database does not answer, the question goes to the model as before.
 */
@Service
public class FaqService {

    private static final Logger log = LoggerFactory.getLogger(FaqService.class);

    /** Served answers weighed for one question: the nearest that passes both tests is served. */
    static final int WEIGHED = 3;

    private final FaqRepository faqs;
    private final ChunkRepository chunks;
    private final EmbeddingClient embeddings;
    private final LatinMongolian latin;
    private final LawTools lawTools;
    private final double minSimilarity;
    private final double offerSimilarity;

    public FaqService(FaqRepository faqs, ChunkRepository chunks, EmbeddingClient embeddings,
                      LatinMongolian latin, LawTools lawTools,
                      @Value("${app.faq.min-similarity:0.93}") double minSimilarity,
                      @Value("${app.faq.offer-similarity:0.75}") double offerSimilarity) {
        this.faqs = faqs;
        this.chunks = chunks;
        this.embeddings = embeddings;
        this.latin = latin;
        this.lawTools = lawTools;
        this.minSimilarity = minSimilarity;
        this.offerSimilarity = offerSimilarity;
    }

    /** What the reviewed answers have for a question: an answer to serve, or a question to offer. */
    public sealed interface Found permits Served, Offered {}

    /** A reviewed answer as the chat serves it, and which one it was. */
    public record Served(AnswerContract answer, long faqId, double similarity, List<String> chunkIds)
            implements Found {}

    /**
     * A reviewed answer near the question but not near enough to serve
     * unasked: its question is offered, and the reader may take it ({@link #taken}).
     */
    public record Offered(long faqId, String question, double similarity) implements Found {}

    /**
     * An answer near a question, as weighed for it: whether its categories and
     * numbers are the question's, and whether the chat would serve it, or offer it.
     */
    public record Weighed(Match match, boolean codesAgree, boolean wouldServe, boolean wouldOffer) {}

    public double minSimilarity() { return minSimilarity; }

    public double offerSimilarity() { return offerSimilarity; }

    /**
     * What to do for {@code question}: serve the nearest answer the chat may
     * serve that passes both tests, or offer it when it is only near; else
     * empty, and the model answers alone.
     */
    public Optional<Found> consult(String question) {
        try {
            for (Weighed w : weighed(question, faqs.nearest(embed(question), true, WEIGHED))) {
                Match m = w.match();
                if (w.wouldServe()) return served(m).map(Found.class::cast);
                if (w.wouldOffer()) return Optional.of(new Offered(m.faq().id(), m.faq().question(), m.similarity()));
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("reviewed answers not consulted: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** The reviewed answer to serve for {@code question} unasked; empty when there is none to serve. */
    public Optional<Served> answer(String question) {
        return consult(question).filter(Served.class::isInstance).map(Served.class::cast);
    }

    /**
     * Answer {@code faqId}, which the reader took for {@code question}: if it is
     * still the one the chat serves or offers for that question. Not when it
     * was retired since, its law changed, or the question is not near it:
     * what the log records as taken for a question was offered for it.
     *
     * @throws RuntimeException when the embedding server or the database does not answer
     */
    public Optional<Served> taken(String question, long faqId) {
        for (Weighed w : weighed(question, faqs.nearest(embed(question), true, WEIGHED))) {
            if ((w.wouldServe() || w.wouldOffer()) && w.match().faq().id() == faqId) return served(w.match());
        }
        return Optional.empty();
    }

    private Optional<Served> served(Match m) {
        return contract(m.faq()).map(a -> new Served(a, m.faq().id(), m.similarity(), m.faq().chunkIds()));
    }

    /** The answers nearest to {@code question}, served or not, as weighed for it (the desk's test). */
    public List<Weighed> test(String question, int limit) {
        return weighed(question, faqs.nearest(embed(question), false, limit));
    }

    /**
     * Each answer weighed for the question. Only the nearest the chat may
     * serve with the question's categories and numbers counts: served when
     * near enough, else offered when near, and none after it.
     */
    List<Weighed> weighed(String question, List<Match> nearest) {
        Set<String> asked = codes(searchedAs(question));
        List<Weighed> out = new ArrayList<>();
        boolean taken = false;
        for (Match m : nearest) {
            boolean agree = asked.equals(codes(searchedAs(m.wording())));
            boolean first = !taken && agree && m.faq().served();
            boolean serve = first && m.similarity() >= minSimilarity;
            boolean offer = first && !serve && m.similarity() >= offerSimilarity;
            taken |= serve || offer;
            out.add(new Weighed(m, agree, serve, offer));
        }
        return out;
    }

    /** The question's embedding, read as the search reads it. */
    public String embed(String question) {
        return embeddings.embedQuery(searchedAs(question));
    }

    /** The question as it is searched and matched: in Cyrillic, from a capital. */
    public String searchedAs(String question) {
        return latin.asSearched(question);
    }

    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+");

    /** Cyrillic letters typed for the Latin ones the law names licence categories with (“B”, “C1”). */
    private static final Map<Character, Character> AS_LATIN = Map.of(
            'А', 'A', 'Б', 'B', 'В', 'B', 'С', 'C', 'Д', 'D', 'Е', 'E', 'М', 'M', 'Т', 'T');

    /**
     * The licence categories and numbers in a text: a letter standing alone
     * ("Б ангилал", "b"), two capitals or a letter and a digit ("BE", "C1"),
     * and every number. Cyrillic letters are read as the Latin letters they
     * stand for (Б and B are both B). Not a two-letter word in small letters:
     * "бэ" and "вэ" end questions.
     */
    static Set<String> codes(String text) {
        Set<String> out = new TreeSet<>();
        if (text == null) return out;
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            String t = m.group();
            boolean number = t.chars().allMatch(Character::isDigit);
            boolean letter = t.length() == 1 && Character.isLetter(t.charAt(0));
            boolean pair = t.length() == 2 && Character.isLetter(t.charAt(0))
                    && (Character.isDigit(t.charAt(1)) || t.equals(t.toUpperCase(Locale.ROOT)));
            if (number) out.add(t);
            else if (letter || pair) out.add(latin(t.toUpperCase(Locale.ROOT)));
        }
        return out;
    }

    private static String latin(String code) {
        StringBuilder sb = new StringBuilder(code.length());
        for (char c : code.toCharArray()) sb.append(AS_LATIN.getOrDefault(c, c));
        return sb.toString();
    }

    /**
     * The answer as the chat's: its text as the summary, the provisions it
     * rests on as citations, each with the opening of its text, as a model's
     * answer shows them. Empty when one of them is no longer in force, which
     * the query has just ruled out, unless the corpus changed in between.
     */
    Optional<AnswerContract> contract(Faq f) {
        List<Chunk> cited = chunks.inForce(f.chunkIds());
        if (cited.size() != f.chunkIds().size()) return Optional.empty();
        List<Citation> citations = cited.stream()
                .map(c -> new Citation(c.chunkId(), c.lawId(), c.article(), null,
                        AnswerValidator.opening(c.text()), null))
                .toList();
        return Optional.of(new AnswerContract(f.answer(), List.of(), List.of(), null, List.of(), citations,
                Confidence.HIGH, null, lawTools.disclaimer(),
                new Reviewed(f.id(), f.question(), f.approvedAt())));
    }
}
