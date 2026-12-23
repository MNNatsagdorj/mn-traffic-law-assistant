package mn.police.assistant.law;

import mn.police.assistant.law.LawRepository.Law;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

/**
 * GET /api/laws: the laws the assistant answers from, for the citizen site.
 *
 * <p>An answer cites a law by id ({@code zorchil}); the site needs its name,
 * the page on legalinfo.mn to link to, and the date the text was taken, and
 * those live in one place, the {@code law} table. Public and read-only: the
 * list says nothing about anyone, and changes only when the corpus is
 * reloaded, so a browser may keep it for a while.
 */
@RestController
@RequestMapping("/api/laws")
public class LawController {

    private static final CacheControl CACHE = CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic();

    private final LawRepository laws;

    public LawController(LawRepository laws) { this.laws = laws; }

    @GetMapping
    public ResponseEntity<List<Law>> all() {
        return ResponseEntity.ok().cacheControl(CACHE).body(laws.list());
    }
}
