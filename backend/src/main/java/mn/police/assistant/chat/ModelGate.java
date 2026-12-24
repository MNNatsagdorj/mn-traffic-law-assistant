package mn.police.assistant.chat;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/**
 * How many questions may use the model server at once
 * (app.llm.max-concurrent; 0, the default, is no limit).
 *
 * <p>llama.cpp on a CPU (profile "cpu") has one slot. Two questions sent to
 * it at once do not share it well: each round of one pushes the other's
 * prompt out of the server's cache, and the other's next round then has to
 * be read again from the start, minutes of it on a CPU. Meanwhile the person
 * whose question was waiting saw nothing but "Асуултыг хүлээн авлаа". Here a
 * question waits its turn in the backend, first come first served, keeps
 * the model for all of its rounds, and is told how many questions are ahead
 * of it. vLLM on a GPU answers several at once and needs no gate.
 */
@Component
public class ModelGate {

    /** A question's use of the model; closing it lets the next one in. */
    public interface Turn extends AutoCloseable {
        @Override
        void close();
    }

    private static final Turn FREE = () -> {};

    private final int limit;
    private final Deque<Object> waiting = new ArrayDeque<>();
    private int running;

    public ModelGate(@Value("${app.llm.max-concurrent:0}") int limit) {
        if (limit < 0) throw new IllegalArgumentException("app.llm.max-concurrent >= 0");
        this.limit = limit;
    }

    /**
     * Waits for this question's turn. {@code ahead} is told how many
     * questions are before it, being answered or waiting, each time that
     * number changes, and not at all when the turn comes at once.
     *
     * @throws InterruptedException when the thread is interrupted while it
     *         waits (the reader went away); the place in the queue is given up
     */
    public Turn enter(IntConsumer ahead) throws InterruptedException {
        if (limit == 0) return FREE;
        Object me = new Object();
        boolean in = false;
        int told = -1;
        synchronized (this) { waiting.addLast(me); }
        try {
            while (true) {
                int before;
                synchronized (this) {
                    if (running < limit && waiting.peekFirst() == me) {
                        waiting.removeFirst();
                        running++;
                        in = true;
                        notifyAll();   // the next in line moves up
                        return turn();
                    }
                    before = running + position(me);
                    if (before == told) {
                        wait();
                        continue;
                    }
                }
                // Outside the lock: the reader's code runs here.
                ahead.accept(before);
                told = before;
            }
        } finally {
            if (!in) {
                synchronized (this) {
                    waiting.remove(me);
                    notifyAll();
                }
            }
        }
    }

    /** Questions being answered now. */
    synchronized int running() { return running; }

    /** Questions waiting. */
    synchronized int waiting() { return waiting.size(); }

    private int position(Object me) {
        int i = 0;
        for (Object o : waiting) {
            if (o == me) return i;
            i++;
        }
        throw new IllegalStateException("not in the queue");
    }

    private Turn turn() {
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                synchronized (this) {
                    running--;
                    notifyAll();
                }
            }
        };
    }
}
