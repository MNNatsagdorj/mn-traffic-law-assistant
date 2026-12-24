package mn.police.assistant.chat;

import mn.police.assistant.chat.ChatService.ChatEvent;
import mn.police.assistant.chat.ToolLedger.Step;
import mn.police.assistant.tools.LawTools;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The event stream of an answer that takes time, read the way Spring MVC
 * reads it: one event at a time, the next one asked for from the thread that
 * wrote the last. A scripted model answers in milliseconds, so only a slow
 * one shows whether a step reaches the page while the work is still going on.
 */
class ChatStreamTest {

    static final AnswerContract ANSWER = new AnswerContract("Хариулт.", List.of(), List.of(), null, List.of(),
            List.of(), AnswerContract.Confidence.INSUFFICIENT, null, null);

    final ExecutorService writer = Executors.newSingleThreadExecutor();
    final BlockingQueue<Object> written = new LinkedBlockingQueue<>();

    @AfterEach
    void stop() { writer.shutdownNow(); }

    /** Subscribes as the servlet container's writer does. */
    void read(Flux<ChatEvent> events) {
        events.subscribe(new BaseSubscriber<>() {
            @Override protected void hookOnSubscribe(Subscription s) { s.request(1); }
            @Override protected void hookOnNext(ChatEvent e) {
                writer.execute(() -> {
                    written.add(e);
                    request(1);
                });
            }
            // Through the writer as well: the end of the stream is written
            // after the event before it, not past it.
            @Override protected void hookOnError(Throwable t) { writer.execute(() -> written.add(t)); }
            @Override protected void hookOnComplete() { writer.execute(() -> written.add("complete")); }
        });
    }

    Object next() throws InterruptedException {
        return written.poll(5, TimeUnit.SECONDS);
    }

    @Test
    void everyStepIsSentWhileTheAnswerIsStillBeingWritten() throws Exception {
        CountDownLatch modelDone = new CountDownLatch(1);
        List<LawTools.SearchHit> hits = List.of(new LawTools.SearchHit(
                "durem:2.1", "durem", "2.1", "Замын хөдөлгөөний дүрмийн 2.1", "2.1. …", null));
        read(ChatService.stream(tell -> {
            tell.accept(ChatEvent.progress(Step.SEARCH.mn));
            tell.accept(ChatEvent.found(hits));
            tell.accept(ChatEvent.progress(Step.PENALTY.mn));
            tell.accept(ChatEvent.progress(Step.DEADLINES.mn));
            await(modelDone);
            return ANSWER;
        }));

        assertThat(next()).isEqualTo(ChatEvent.progress(Step.SEARCH.mn));
        // What was found, and the steps after it, are what a blocked worker
        // would hold back until the answer.
        assertThat(next()).isEqualTo(ChatEvent.found(hits));
        assertThat(next()).isEqualTo(ChatEvent.progress(Step.PENALTY.mn));
        assertThat(next()).isEqualTo(ChatEvent.progress(Step.DEADLINES.mn));
        assertThat(written.poll(300, TimeUnit.MILLISECONDS)).as("nothing more before the answer exists").isNull();

        modelDone.countDown();
        assertThat(next()).isEqualTo(ChatEvent.answer(ANSWER));
        assertThat(next()).isEqualTo("complete");
    }

    @Test
    void aModelThatGoesAwayEndsTheStreamWithItsError() throws Exception {
        var gone = new ChatService.ModelUnavailableException(new RuntimeException("connection refused"));
        read(ChatService.stream(tell -> {
            tell.accept(ChatEvent.progress(Step.SEARCH.mn));
            throw gone;
        }));
        assertThat(next()).isEqualTo(ChatEvent.progress(Step.SEARCH.mn));
        assertThat(next()).isSameAs(gone);
    }

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("the test never released the model");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
