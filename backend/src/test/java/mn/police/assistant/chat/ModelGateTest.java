package mn.police.assistant.chat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Questions take turns at the model, first come first served, and one that
 * waits is told how many are ahead of it.
 */
class ModelGateTest {

    final ExecutorService threads = Executors.newCachedThreadPool();

    @AfterEach
    void stop() { threads.shutdownNow(); }

    /** A question waiting in its own thread: what it was told, and its turn once it has it. */
    record Waiter(BlockingQueue<Integer> told, Future<ModelGate.Turn> turn) {
        int nextTold() throws InterruptedException {
            Integer n = told.poll(5, TimeUnit.SECONDS);
            assertThat(n).as("told its place").isNotNull();
            return n;
        }

        ModelGate.Turn get() throws Exception { return turn.get(5, TimeUnit.SECONDS); }
    }

    Waiter waiter(ModelGate gate) {
        BlockingQueue<Integer> told = new LinkedBlockingQueue<>();
        return new Waiter(told, threads.submit(() -> gate.enter(told::add)));
    }

    static void until(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 500 && !condition.getAsBoolean(); i++) Thread.sleep(10);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    @Test
    void withNoLimitNobodyWaitsOrIsTold() throws Exception {
        var gate = new ModelGate(0);
        List<Integer> told = new CopyOnWriteArrayList<>();
        var a = gate.enter(told::add);
        var b = gate.enter(told::add);
        a.close();
        b.close();
        assertThat(told).isEmpty();
    }

    @Test
    void questionsTakeTurnsInOrderAndAreToldHowManyAreAhead() throws Exception {
        var gate = new ModelGate(1);
        List<Integer> toldFirst = new CopyOnWriteArrayList<>();
        ModelGate.Turn first = gate.enter(toldFirst::add);
        assertThat(toldFirst).as("in at once: nothing to tell").isEmpty();

        Waiter second = waiter(gate);
        assertThat(second.nextTold()).isEqualTo(1);           // the first, being answered
        until(() -> gate.waiting() == 1);
        Waiter third = waiter(gate);
        assertThat(third.nextTold()).isEqualTo(2);            // the first, and the second waiting

        first.close();
        ModelGate.Turn secondTurn = second.get();             // the second goes in, not the third
        assertThat(third.nextTold()).isEqualTo(1);
        assertThat(third.turn().isDone()).isFalse();
        assertThat(gate.running()).isEqualTo(1);

        secondTurn.close();
        third.get().close();
        assertThat(gate.running()).isZero();
        assertThat(gate.waiting()).isZero();
    }

    @Test
    void aQuestionGivenUpWhileWaitingLeavesTheQueue() throws Exception {
        var gate = new ModelGate(1);
        ModelGate.Turn first = gate.enter(n -> {});
        Waiter second = waiter(gate);
        assertThat(second.nextTold()).isEqualTo(1);
        until(() -> gate.waiting() == 1);
        Waiter third = waiter(gate);
        assertThat(third.nextTold()).isEqualTo(2);

        // The reader of the second went away: its thread is interrupted.
        second.turn().cancel(true);
        assertThat(third.nextTold()).as("moved up").isEqualTo(1);
        until(() -> gate.waiting() == 1);

        first.close();
        third.get().close();
        assertThat(gate.running()).isZero();
        assertThat(gate.waiting()).isZero();
    }

    @Test
    void anInterruptedWaitThrowsAndKeepsNoPlace() throws Exception {
        var gate = new ModelGate(1);
        ModelGate.Turn first = gate.enter(n -> {});
        Future<?> waiting = threads.submit(() -> {
            Thread.currentThread().interrupt();
            return gate.enter(n -> {});
        });
        assertThatThrownBy(() -> waiting.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(InterruptedException.class);
        assertThat(gate.waiting()).isZero();
        first.close();
    }

    @Test
    void aTurnClosedTwiceLetsOneQuestionInNotTwo() throws Exception {
        var gate = new ModelGate(1);
        ModelGate.Turn first = gate.enter(n -> {});
        first.close();
        first.close();
        assertThat(gate.running()).isZero();
        ModelGate.Turn second = gate.enter(n -> {});
        Waiter third = waiter(gate);
        assertThat(third.nextTold()).isEqualTo(1);
        second.close();
        third.get().close();
    }

    @Test
    void aNegativeLimitIsRefused() {
        assertThatThrownBy(() -> new ModelGate(-1)).isInstanceOf(IllegalArgumentException.class);
    }
}
