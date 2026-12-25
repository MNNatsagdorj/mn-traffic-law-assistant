package mn.police.assistant.faq;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import mn.police.assistant.auth.SecurityConfig;
import mn.police.assistant.chat.AnswerValidator;
import mn.police.assistant.faq.FaqRepository.Faq;
import mn.police.assistant.faq.FaqRepository.FaqEvent;
import mn.police.assistant.retrieval.Chunk;
import mn.police.assistant.retrieval.ChunkRepository;
import mn.police.assistant.retrieval.HybridRetriever;
import mn.police.assistant.web.ApiError;
import mn.police.assistant.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The reviewed answers of the admin site (web-admin/, «Түгээмэл асуулт»).
 *
 * <p>Who may do what follows from the signed-in account, never from the
 * request body, and the table's trigger holds the same rules (011_faq.sql):
 * <ul>
 *   <li>a qa or official account writes an answer, edits one (it is then a
 *       draft again) and sends an approved one back to draft;</li>
 *   <li>only an official approves, and not an answer they wrote or last
 *       edited; only an official retires one.</li>
 * </ul>
 * An approval or an edit names the text the account was shown
 * ({@code writtenAt}); when it has changed since, nothing happens and the
 * desk says so (409), so nobody approves words they have not read.
 *
 * <p>Every statement is in {@link FaqRepository}.
 */
@RestController
@RequestMapping("/api/review/faq")
@ApiResponse(responseCode = "400", description = "The question, the answer or the provisions are not acceptable",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
@ApiResponse(responseCode = "401", description = "Not signed in")
@ApiResponse(responseCode = "403", description = "The account's role may not do this, or no CSRF token",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
public class FaqController {

    static final int MIN_CHARS = 5, MAX_QUESTION = 300, MAX_ANSWER = 1500, MAX_PROVISIONS = 8, MAX_WORDINGS = 10;

    private final FaqRepository faqs;
    private final FaqService service;
    private final ChunkRepository chunks;
    private final HybridRetriever retriever;

    public FaqController(FaqRepository faqs, FaqService service, ChunkRepository chunks, HybridRetriever retriever) {
        this.faqs = faqs;
        this.service = service;
        this.chunks = chunks;
        this.retriever = retriever;
    }

    /** What an answer is written as: the question, the answer, the provisions it rests on. */
    public record Draft(String question, List<String> wordings, String answer, List<String> chunkIds) {}

    /** An edit, of the text the account was shown. */
    public record Edit(String question, List<String> wordings, String answer, List<String> chunkIds,
                       OffsetDateTime writtenAt) {}

    /** An approval, of the text the account was shown. */
    public record Approval(OffsetDateTime writtenAt) {}

    /** A provision as the desk shows it: its citation and the opening of its text. */
    public record Provision(String chunkId, String lawId, String citation, String text, boolean inForce) {}

    /** An answer with the provisions it cites. */
    public record FaqView(Faq faq, List<Provision> provisions) {}

    /**
     * One answer near a question: its wording nearest to it, how near, whether
     * their licence categories and numbers agree, and whether the chat would
     * serve it for that question (approved with the law unchanged since, near
     * enough, the same categories and numbers, and the first such), or offer
     * its question for the reader to take (as served, but only near).
     */
    public record Near(FaqView faq, String wording, double similarity, boolean codesAgree, boolean wouldServe,
                       boolean wouldOffer) {}

    /**
     * The answers nearest to a question, the similarity an answer needs to be
     * served, and the one it needs for its question to be offered.
     */
    public record MatchTest(String searchedAs, double minSimilarity, double offerSimilarity, List<Near> nearest) {}

    // ------------------------------------------------------------ endpoints

    @Operation(operationId = "faqList")
    @GetMapping
    public List<FaqView> list() {
        return views(faqs.list());
    }

    @Operation(operationId = "faqWrite")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @ApiResponse(responseCode = "503", description = "The embedding server does not answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public FaqView write(@RequestBody Draft d, Authentication auth) {
        role(auth);
        Draft ok = checked(d.question(), d.wordings(), d.answer(), d.chunkIds());
        long id = faqs.insert(ok.question(), ok.wordings(), ok.answer(), ok.chunkIds(), embedded(ok),
                auth.getName());
        return view(id);
    }

    @Operation(operationId = "faqEdit")
    @PutMapping("/{id}")
    @ApiResponse(responseCode = "404", description = "No such answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Changed by someone else since it was shown",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "The embedding server does not answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public FaqView edit(@PathVariable long id, @RequestBody Edit e, Authentication auth) {
        role(auth);
        Faq now = existing(id);
        Draft ok = checked(e.question(), e.wordings(), e.answer(), e.chunkIds());
        if (ok.question().equals(now.question()) && ok.wordings().equals(now.wordings())
                && ok.answer().equals(now.answer()) && ok.chunkIds().equals(now.chunkIds())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, UNCHANGED);
        }
        if (e.writtenAt() == null || !faqs.edit(id, e.writtenAt(), ok.question(), ok.wordings(), ok.answer(),
                ok.chunkIds(), embedded(ok), auth.getName())) {
            throw new ApiException(HttpStatus.CONFLICT, STALE);
        }
        return view(id);
    }

    @Operation(operationId = "faqApprove")
    @PostMapping("/{id}/approve")
    @ApiResponse(responseCode = "404", description = "No such answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Not a draft, changed since it was shown, "
            + "written by this account, or a provision is no longer in force",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public FaqView approve(@PathVariable long id, @RequestBody Approval a, Authentication auth) {
        if (role(auth) != Role.OFFICIAL) throw new ApiException(HttpStatus.FORBIDDEN, ONLY_OFFICIAL);
        Faq now = existing(id);
        if (auth.getName().equals(now.writtenBy())) throw new ApiException(HttpStatus.CONFLICT, OWN_ANSWER);
        if (!now.inForce()) throw new ApiException(HttpStatus.CONFLICT, NOT_IN_FORCE);
        if (a.writtenAt() == null || !faqs.approve(id, a.writtenAt(), auth.getName())) {
            throw new ApiException(HttpStatus.CONFLICT, STALE);
        }
        return view(id);
    }

    @Operation(operationId = "faqReopen")
    @PostMapping("/{id}/reopen")
    @ApiResponse(responseCode = "404", description = "No such answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Not approved",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public FaqView reopen(@PathVariable long id, Authentication auth) {
        role(auth);
        existing(id);
        if (!faqs.reopen(id, auth.getName())) throw new ApiException(HttpStatus.CONFLICT, STALE);
        return view(id);
    }

    @Operation(operationId = "faqRetire")
    @PostMapping("/{id}/retire")
    @ApiResponse(responseCode = "404", description = "No such answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Already retired",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public FaqView retire(@PathVariable long id, Authentication auth) {
        if (role(auth) != Role.OFFICIAL) throw new ApiException(HttpStatus.FORBIDDEN, ONLY_OFFICIAL);
        existing(id);
        if (!faqs.retire(id, auth.getName())) throw new ApiException(HttpStatus.CONFLICT, STALE);
        return view(id);
    }

    /** Everything that happened to one answer, newest first. */
    @Operation(operationId = "faqHistory")
    @GetMapping("/{id}/history")
    @ApiResponse(responseCode = "404", description = "No such answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public List<FaqEvent> history(@PathVariable long id) {
        existing(id);
        return faqs.events(id);
    }

    /**
     * Provisions to rest an answer on: those a search for {@code q} finds, as
     * the chat's search finds them, or the one whose chunk id {@code q} is.
     */
    @Operation(operationId = "faqProvisions")
    @GetMapping("/provisions")
    public List<Provision> provisions(@RequestParam String q) {
        String query = q == null ? "" : q.strip();
        if (query.isEmpty()) return List.of();
        if (query.matches("[a-z_]+:[^\\s]+")) {
            return chunks.inForce(List.of(query)).stream().map(c -> provision(c)).toList();
        }
        try {
            return retriever.search(service.searchedAs(query), null, 10).stream()
                    .map(c -> provision(c)).toList();
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, SEARCH_DOWN);
        }
    }

    /** Which answers a question would meet, and whether one would be served or offered: to test a wording. */
    @Operation(operationId = "faqMatch")
    @GetMapping("/match")
    @ApiResponse(responseCode = "503", description = "The embedding server does not answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public MatchTest match(@RequestParam String q) {
        String query = q == null ? "" : q.strip();
        if (query.length() < MIN_CHARS) throw new ApiException(HttpStatus.BAD_REQUEST, QUESTION_LENGTH);
        List<FaqService.Weighed> nearest;
        try {
            nearest = service.test(query, 5);
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, SEARCH_DOWN);
        }
        List<FaqView> views = views(nearest.stream().map(w -> w.match().faq()).toList());
        List<Near> out = new ArrayList<>();
        for (int i = 0; i < nearest.size(); i++) {
            FaqService.Weighed w = nearest.get(i);
            out.add(new Near(views.get(i), w.match().wording(), w.match().similarity(), w.codesAgree(), w.wouldServe(),
                    w.wouldOffer()));
        }
        return new MatchTest(service.searchedAs(query), service.minSimilarity(), service.offerSimilarity(), out);
    }

    // ---------------------------------------------------------------- helpers

    enum Role { QA, OFFICIAL }

    static Role role(Authentication auth) {
        List<String> roles = auth == null ? List.of() : auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).toList();
        if (roles.contains("ROLE_" + SecurityConfig.ROLE_OFFICIAL)) return Role.OFFICIAL;
        if (roles.contains("ROLE_" + SecurityConfig.ROLE_QA)) return Role.QA;
        throw new ApiException(HttpStatus.FORBIDDEN, FORBIDDEN);
    }

    private Faq existing(long id) {
        return faqs.find(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, NOT_FOUND));
    }

    /**
     * The text stripped; the wordings and provisions without blanks or
     * repeats (nor the question among the wordings); or a 400 saying what is
     * wrong.
     */
    private Draft checked(String question, List<String> wordings, String answer, List<String> chunkIds) {
        String q = question == null ? "" : question.strip();
        String a = answer == null ? "" : answer.strip();
        if (q.length() < MIN_CHARS || q.length() > MAX_QUESTION) throw new ApiException(HttpStatus.BAD_REQUEST, QUESTION_LENGTH);
        if (a.length() < MIN_CHARS || a.length() > MAX_ANSWER) throw new ApiException(HttpStatus.BAD_REQUEST, ANSWER_LENGTH);
        List<String> w = distinct(wordings).stream().filter(s -> !s.equals(q)).toList();
        if (w.size() > MAX_WORDINGS) throw new ApiException(HttpStatus.BAD_REQUEST, WORDING_COUNT);
        if (w.stream().anyMatch(s -> s.length() < MIN_CHARS || s.length() > MAX_QUESTION)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, WORDING_LENGTH);
        }
        List<String> ids = distinct(chunkIds);
        if (ids.isEmpty() || ids.size() > MAX_PROVISIONS) throw new ApiException(HttpStatus.BAD_REQUEST, PROVISION_COUNT);
        List<String> found = chunks.inForce(ids).stream().map(Chunk::chunkId).toList();
        List<String> missing = ids.stream().filter(id -> !found.contains(id)).toList();
        if (!missing.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, NO_PROVISION + String.join(", ", missing));
        }
        return new Draft(q, w, a, ids);
    }

    private static List<String> distinct(List<String> items) {
        return items == null ? List.of() : List.copyOf(items.stream()
                .filter(Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    /** An embedding of the question, then of each wording. */
    private List<String> embedded(Draft d) {
        try {
            return java.util.stream.Stream.concat(java.util.stream.Stream.of(d.question()), d.wordings().stream())
                    .map(service::embed).toList();
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, SEARCH_DOWN);
        }
    }

    private FaqView view(long id) {
        return views(List.of(existing(id))).get(0);
    }

    /** The answers with the provisions they cite, read in one query. */
    private List<FaqView> views(List<Faq> list) {
        List<String> ids = list.stream().flatMap(f -> f.chunkIds().stream()).distinct().toList();
        Map<String, Chunk> inForce = chunks.inForce(ids).stream()
                .collect(Collectors.toMap(Chunk::chunkId, Function.identity()));
        return list.stream().map(f -> new FaqView(f, f.chunkIds().stream()
                        .map(id -> inForce.containsKey(id) ? provision(inForce.get(id))
                                : new Provision(id, id.split(":", 2)[0], id, null, false))
                        .toList()))
                .toList();
    }

    private static Provision provision(Chunk c) {
        return new Provision(c.chunkId(), c.lawId(), c.citation(), AnswerValidator.opening(c.text()), true);
    }

    // ------------------------------------------------------------ errors
    // The page shows "message" to the account, so it is in Mongolian.

    static final String NOT_FOUND = "Хариулт олдсонгүй.";
    static final String STALE = "Энэ хариултыг өөр хэн нэгэн өөрчилсөн эсвэл төлөв нь өөрчлөгдсөн байна. "
            + "Жагсаалтыг дахин ачаалж, одоогийн хувилбарыг уншина уу.";
    static final String OWN_ANSWER = "Өөрийн бичсэн эсвэл сүүлд засварласан хариултыг өөрөө батлах боломжгүй.";
    static final String ONLY_OFFICIAL = "Хариултыг зөвхөн албан тушаалтан баталж, цуцална.";
    static final String NOT_IN_FORCE = "Энэ хариултын иш татсан заалт хүчингүй болсон байна. "
            + "Заалтыг солиод дахин батлуулна уу.";
    static final String UNCHANGED = "Өөрчлөлт алга.";
    static final String QUESTION_LENGTH = "Асуулт " + MIN_CHARS + "–" + MAX_QUESTION + " тэмдэгт байна.";
    static final String ANSWER_LENGTH = "Хариулт " + MIN_CHARS + "–" + MAX_ANSWER + " тэмдэгт байна.";
    static final String WORDING_COUNT = "Өөр хэлбэрээр асуух нь " + MAX_WORDINGS + "-аас ихгүй байна.";
    static final String WORDING_LENGTH = "Өөр хэлбэрээр асуусан асуулт бүр " + MIN_CHARS + "–" + MAX_QUESTION
            + " тэмдэгт байна.";
    static final String PROVISION_COUNT = "Хариултыг 1–" + MAX_PROVISIONS + " хуулийн заалтад үндэслэнэ.";
    static final String NO_PROVISION = "Хүчин төгөлдөр заалт олдсонгүй: ";
    static final String SEARCH_DOWN = "Хайлтын сервер одоогоор хариу өгөхгүй байна. Дараа дахин оролдоно уу.";
    static final String FORBIDDEN = "Таны эрх энэ үйлдлийг хийхэд хүрэлцэхгүй.";
}
