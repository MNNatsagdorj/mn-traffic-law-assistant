package mn.police.assistant.law;

import mn.police.assistant.law.LawBooks.FineBook;
import mn.police.assistant.law.LawBooks.RuleBook;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * The citizen site's two reference tabs: GET /api/rules, the traffic rules in
 * full (Дүрэм), and GET /api/fines, the fines of the traffic articles
 * (Торгууль). Public and read-only, like /api/laws: the law says nothing
 * about anyone.
 *
 * <p>The rules change only when the corpus is reloaded, so a browser may keep
 * them for a while. The fines change when an official signs a row off or
 * rejects it, and a rejected amount must not linger, so they are kept for a
 * minute only.
 */
@RestController
public class LawBookController {

    private static final CacheControl RULES = CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic();
    private static final CacheControl FINES = CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic();

    private final LawBooks books;

    public LawBookController(LawBooks books) { this.books = books; }

    @GetMapping("/api/rules")
    public ResponseEntity<RuleBook> rules() {
        return ResponseEntity.ok().cacheControl(RULES).body(books.rules());
    }

    @GetMapping("/api/fines")
    public ResponseEntity<FineBook> fines() {
        return ResponseEntity.ok().cacheControl(FINES).body(books.fines());
    }
}
