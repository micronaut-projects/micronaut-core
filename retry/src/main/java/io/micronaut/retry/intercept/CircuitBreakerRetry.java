/*
 * Copyright 2017-2020 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.retry.intercept;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.retry.CircuitBreakerSnapshot;
import io.micronaut.retry.CircuitBreakerWindow;
import io.micronaut.retry.CircuitState;
import io.micronaut.retry.RetryState;
import io.micronaut.retry.RetryStateBuilder;
import io.micronaut.retry.annotation.RetryPredicate;
import io.micronaut.retry.event.CircuitClosedEvent;
import io.micronaut.retry.event.CircuitOpenEvent;
import io.micronaut.retry.exception.CircuitOpenException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A context object for storing the state of the Circuit.
 *
 * @author graemerocher
 * @since 1.0
 */
@Internal
public class CircuitBreakerRetry implements MutableRetryState {

    private static final String CIRCUIT_OPEN = "Circuit Open";
    private static final Logger LOG = LoggerFactory.getLogger(DefaultRetryInterceptor.class);

    private final RetryStateBuilder retryStateBuilder;
    private final Circuit circuit;
    private final ExecutableMethod<?, ?> method;
    @Nullable
    private final ApplicationEventPublisher eventPublisher;
    private final OpenFailure openFailure;
    private final AtomicReference<MutableRetryState> childState;
    /**
     * The permit of the call that uses this state directly, rather than through {@link #newInvocation()}.
     */
    private volatile long directPermit = Circuit.NO_PERMIT;

    /**
     * Creates a circuit breaker retry state.
     *
     * @param openTimeout The circuit open timeout in millis
     * @param childStateBuilder The retry state builder
     * @param method A compile time produced invocation of a method call
     * @param eventPublisher To publish circuit events
     * @param throwWrappedException If {@code true}, the original exception will be wrapped in {@link CircuitOpenException},
     * otherwise it is rethrown
     */
    @SuppressWarnings("unchecked")
    public CircuitBreakerRetry(long openTimeout,
                               RetryStateBuilder childStateBuilder,
                               ExecutableMethod<?, ?> method,
                               @Nullable ApplicationEventPublisher eventPublisher,
                               boolean throwWrappedException) {
        this(new Circuit(openTimeout), childStateBuilder, method, eventPublisher, throwWrappedException);
    }

    /**
     * Creates a circuit breaker retry state over a circuit that other retry states can share,
     * e.g. the circuit of a named circuit breaker: they open, half-open and close it together,
     * and each has its own retries.
     *
     * @param circuit The circuit
     * @param childStateBuilder The retry state builder
     * @param method A compile time produced invocation of a method call
     * @param eventPublisher To publish circuit events
     * @param throwWrappedException If {@code true}, the original exception will be wrapped in {@link CircuitOpenException},
     * otherwise it is rethrown
     * @since 5.3.0
     */
    public CircuitBreakerRetry(Circuit circuit,
                               RetryStateBuilder childStateBuilder,
                               ExecutableMethod<?, ?> method,
                               @Nullable ApplicationEventPublisher<Object> eventPublisher,
                               boolean throwWrappedException) {
        this(circuit, childStateBuilder, method, eventPublisher, throwWrappedException ? OpenFailure.WRAPPED : OpenFailure.ORIGINAL);
    }

    /**
     * Creates a circuit breaker retry state over a circuit that other retry states can share.
     *
     * @param circuit The circuit
     * @param childStateBuilder The retry state builder
     * @param method A compile time produced invocation of a method call
     * @param eventPublisher To publish circuit events
     * @param openFailure What a call of the open circuit fails with
     * @since 5.4.0
     */
    public CircuitBreakerRetry(Circuit circuit,
                               RetryStateBuilder childStateBuilder,
                               ExecutableMethod<?, ?> method,
                               @Nullable ApplicationEventPublisher<Object> eventPublisher,
                               OpenFailure openFailure) {
        this.circuit = circuit;
        this.retryStateBuilder = childStateBuilder;
        this.childState = new AtomicReference<>((MutableRetryState) childStateBuilder.build());
        this.eventPublisher = eventPublisher;
        this.method = method;
        this.openFailure = openFailure;
    }

    private MutableRetryState childState() {
        return Objects.requireNonNull(childState.get());
    }

    /**
     * The retry state of one call, which holds the permit of the call, so that the outcome of a
     * call that started in an older state of the circuit does not decide a half-open one. Without
     * a rolling window the retries are those of this state, shared by every call, as the circuit
     * breaker of Micronaut always did. With one, each call has its own retries.
     *
     * @return The retry state of a call
     * @since 5.3.0
     */
    public MutableRetryState newInvocation() {
        CircuitBreakerWindow window = circuit.window;
        return window == null ? new Invocation(this) : new WindowedInvocation(this, window);
    }

    @Override
    public void close(@Nullable Throwable exception) {
        requireNoWindow();
        close(directPermit, exception);
    }

    @Override
    public void open() {
        requireNoWindow();
        directPermit = acquire();
    }

    @Override
    public boolean canRetry(Throwable exception) {
        requireNoWindow();
        if (exception == null) {
            throw new IllegalArgumentException("Exception cause cannot be null");
        }
        // the trial of a half-open circuit is a single attempt, whose failure opens it, see close
        return currentState() == CircuitState.CLOSED && childState().canRetry(exception);
    }

    @Override
    public void onUncaptured(Throwable exception) {
        release();
    }

    @Override
    public void onCancel() {
        cancel(directPermit);
    }

    @Override
    public void release() {
        circuit.releaseTrial(directPermit);
    }

    /**
     * End a cancelled call of a circuit without a window. A cancelled trial says nothing about
     * the operation, so another call can be the trial.
     *
     * @param permit The permit of the call
     */
    private void cancel(long permit) {
        if (permit == Circuit.NO_PERMIT) {
            close(permit, null);
        } else {
            circuit.releaseTrial(permit);
        }
    }

    /**
     * Take a permit for a call of a circuit without a window.
     *
     * @return The permit
     */
    private long acquire() {
        // the state first: an open circuit whose timeout elapsed half-opens, and forgets its error
        currentState();
        return circuit.acquireTrial(openFailure);
    }

    /**
     * End a call of a circuit without a window.
     *
     * @param permit    The permit of the call
     * @param exception The failure of the call, or {@code null}
     */
    private void close(long permit, @Nullable Throwable exception) {
        boolean failure = exception != null && getRetryPredicate().test(exception);
        currentState();
        int change = circuit.recordTrial(permit, exception, failure);
        if (change == Circuit.IGNORED) {
            return;
        }
        this.childState.set((MutableRetryState) retryStateBuilder.build());
        if (change == Circuit.OPENED) {
            publishOpened(childState(), Objects.requireNonNull(exception));
        } else if (change == Circuit.CLOSED) {
            publishClosed();
        }
    }

    @Override
    public long nextDelay() {
        return childState().nextDelay();
    }

    @Override
    public int getMaxAttempts() {
        return childState().getMaxAttempts();
    }

    @Override
    public int currentAttempt() {
        return childState().currentAttempt();
    }

    @Override
    public OptionalDouble getMultiplier() {
        return childState().getMultiplier();
    }

    @Override
    public Duration getDelay() {
        return childState().getDelay();
    }

    @Override
    public Duration getOverallDelay() {
        return childState().getOverallDelay();
    }

    @Override
    public Optional<Duration> getMaxDelay() {
        return childState().getMaxDelay();
    }

    @Override
    public RetryPredicate getRetryPredicate() {
        return childState().getRetryPredicate();
    }

    @Override
    @Nullable
    public Class<? extends Throwable> getCapturedException() {
        return childState().getCapturedException();
    }

    @Override
    public OptionalDouble getJitter() {
        return childState().getJitter();
    }

    /**
     * Returns the current circuit state.
     *
     * @return The current state
     */
    @Nullable
    public CircuitState currentState() {
        if (circuit.window != null) {
            return circuit.windowState();
        }
        if (circuit.halfOpenIfElapsed()) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Half Opening Circuit Breaker [{}]", method);
            }
            this.childState.set((MutableRetryState) retryStateBuilder.build());
        }
        return circuit.getState();
    }

    /**
     * @return The circuit of this state
     * @since 5.3.0
     */
    public final Circuit circuit() {
        return circuit;
    }

    /**
     * @return Whether an open circuit fails with a {@link CircuitOpenException}, rather than the
     * failure that opened it
     * @since 5.3.0
     */
    public final boolean isThrowWrappedException() {
        return openFailure != OpenFailure.ORIGINAL;
    }

    private void requireNoWindow() {
        if (circuit.window != null) {
            throw new IllegalStateException("A circuit with a rolling window is used through the retry state of each call, see newInvocation()");
        }
    }

    /**
     * Publish the event of a circuit that opened.
     *
     * @param retryState The retry state of the call that opened it
     * @param cause      The failure that opened it
     */
    final void publishOpened(RetryState retryState, Throwable cause) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Opening Circuit Breaker [{}] due to error: {}", method, cause.getMessage());
        }
        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new CircuitOpenEvent(method, retryState, cause));
            } catch (Exception e) {
                if (LOG.isErrorEnabled()) {
                    LOG.error("Error publishing CircuitOpen event: {}", e.getMessage(), e);
                }
            }
        }
    }

    /**
     * Publish the event of a circuit that closed.
     */
    final void publishClosed() {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Closing Circuit Breaker [{}]", method);
        }
        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new CircuitClosedEvent(method));
            } catch (Exception e) {
                if (LOG.isErrorEnabled()) {
                    LOG.error("Error publishing CircuitClosedEvent: {}", e.getMessage(), e);
                }
            }
        }
    }

    /**
     * What a call of an open circuit fails with.
     *
     * @since 5.4.0
     */
    @Internal
    public enum OpenFailure {
        /**
         * A {@link CircuitOpenException} that carries nothing of the failure that opened the
         * circuit but its type: that failure belongs to another call, and can hold its data, e.g.
         * the body of an HTTP response.
         */
        OPAQUE,
        /**
         * A {@link CircuitOpenException} with the failure that opened the circuit as the cause.
         */
        WRAPPED,
        /**
         * The failure that opened the circuit, wrapped only if it is a checked exception.
         */
        ORIGINAL;

        private RuntimeException toException(@Nullable Throwable cause) {
            if (cause == null) {
                return new CircuitOpenException(CIRCUIT_OPEN);
            }
            if (this == OPAQUE) {
                return new CircuitOpenException(CIRCUIT_OPEN + ": an earlier call failed with " + cause.getClass().getName());
            }
            if (this == ORIGINAL && cause instanceof RuntimeException runtime) {
                return runtime;
            }
            return new CircuitOpenException(CIRCUIT_OPEN + ": " + cause.getMessage(), cause);
        }
    }

    /**
     * The retry state of one call of a circuit without a rolling window: it holds the permit of
     * the call, and shares the retries of its owner.
     */
    private static final class Invocation implements MutableRetryState {

        private final CircuitBreakerRetry owner;
        private volatile long permit = Circuit.NO_PERMIT;

        Invocation(CircuitBreakerRetry owner) {
            this.owner = owner;
        }

        @Override
        public void open() {
            permit = owner.acquire();
        }

        @Override
        public boolean canRetry(Throwable exception) {
            // a trial is a single attempt, also once its replacement closed the circuit
            return permit == Circuit.NO_PERMIT && owner.canRetry(exception);
        }

        @Override
        public void close(@Nullable Throwable exception) {
            owner.close(permit, exception);
        }

        @Override
        public void onUncaptured(Throwable exception) {
            release();
        }

        @Override
        public void onCancel() {
            owner.cancel(permit);
        }

        @Override
        public void release() {
            owner.circuit.releaseTrial(permit);
        }

        @Override
        public long nextDelay() {
            return owner.nextDelay();
        }

        @Override
        public int getMaxAttempts() {
            return owner.getMaxAttempts();
        }

        @Override
        public int currentAttempt() {
            return owner.currentAttempt();
        }

        @Override
        public OptionalDouble getMultiplier() {
            return owner.getMultiplier();
        }

        @Override
        public Duration getDelay() {
            return owner.getDelay();
        }

        @Override
        public Duration getOverallDelay() {
            return owner.getOverallDelay();
        }

        @Override
        public Optional<Duration> getMaxDelay() {
            return owner.getMaxDelay();
        }

        @Override
        public RetryPredicate getRetryPredicate() {
            return owner.getRetryPredicate();
        }

        @Override
        public @Nullable Class<? extends Throwable> getCapturedException() {
            return owner.getCapturedException();
        }

        @Override
        public OptionalDouble getJitter() {
            return owner.getJitter();
        }
    }

    /**
     * The retry state of one call of a circuit with a rolling window: it takes a permit of the
     * circuit when the call starts, see {@link #open()}, and reports the outcome of the call
     * once, with the generation of its permit, so that the outcome of a call that started in an
     * older state of the circuit counts for nothing.
     */
    private static final class WindowedInvocation implements MutableRetryState {

        private final CircuitBreakerRetry owner;
        private final CircuitBreakerWindow window;
        private final MutableRetryState childState;
        private final AtomicBoolean ended = new AtomicBoolean();
        private volatile long permit = Circuit.NO_PERMIT;

        WindowedInvocation(CircuitBreakerRetry owner, CircuitBreakerWindow window) {
            this.owner = owner;
            this.window = window;
            this.childState = (MutableRetryState) owner.retryStateBuilder.build();
        }

        @Override
        public void open() {
            permit = owner.circuit.acquire(owner.openFailure);
        }

        @Override
        public boolean canRetry(Throwable exception) {
            // the outcome of the call counts once it ends, see close
            return owner.circuit.windowState() != CircuitState.OPEN && childState.canRetry(exception);
        }

        @Override
        public void close(@Nullable Throwable exception) {
            // an exception the predicate of the retries rejects, e.g. one of the excludes, is a success
            boolean failure = exception != null && childState.getRetryPredicate().test(exception) && window.isFailure(exception);
            end(exception, failure);
        }

        @Override
        public void onUncaptured(Throwable exception) {
            end(exception, window.isFailure(exception));
        }

        @Override
        public void onCancel() {
            release();
        }

        @Override
        public void release() {
            if (ended.compareAndSet(false, true)) {
                owner.circuit.release(permit);
            }
        }

        private void end(@Nullable Throwable exception, boolean failure) {
            if (ended.compareAndSet(false, true)) {
                owner.circuit.recordOutcome(permit, exception, failure, owner, childState);
            }
        }

        @Override
        public long nextDelay() {
            return childState.nextDelay();
        }

        @Override
        public int getMaxAttempts() {
            return childState.getMaxAttempts();
        }

        @Override
        public int currentAttempt() {
            return childState.currentAttempt();
        }

        @Override
        public OptionalDouble getMultiplier() {
            return childState.getMultiplier();
        }

        @Override
        public Duration getDelay() {
            return childState.getDelay();
        }

        @Override
        public Duration getOverallDelay() {
            return childState.getOverallDelay();
        }

        @Override
        public Optional<Duration> getMaxDelay() {
            return childState.getMaxDelay();
        }

        @Override
        public RetryPredicate getRetryPredicate() {
            return childState.getRetryPredicate();
        }

        @Override
        public @Nullable Class<? extends Throwable> getCapturedException() {
            return childState.getCapturedException();
        }

        @Override
        public OptionalDouble getJitter() {
            return childState.getJitter();
        }
    }

    /**
     * The state of a circuit: closed, open or half-open, with the error that opened it. Several
     * {@link CircuitBreakerRetry} states can share one, e.g. the users of a named circuit
     * breaker, see {@link io.micronaut.retry.CircuitBreakerRegistry}.
     *
     * <p>Every change of the state happens under the lock of the circuit and starts a new
     * generation: the outcome of a trial call of an older one never counts.</p>
     *
     * <p>Without a {@link CircuitBreakerWindow window}, the first failure opens the circuit, and
     * a half-open circuit permits one trial call, whose outcome closes or opens it. If the trial
     * reports no outcome within the reset timeout, another call is permitted, and the first
     * outcome of the two counts. With a window, the outcomes of the last calls decide, see
     * {@link CircuitBreakerWindow}, and the outcome of a call that took a permit of an older
     * state never counts. A half-open circuit whose trial permits have all been taken for longer
     * than the reset timeout, e.g. by calls that never report an outcome, gives new trial
     * permits.</p>
     *
     * @since 5.3.0
     */
    @Internal
    public static final class Circuit {

        /**
         * The permit of a call that is no trial.
         */
        private static final long NO_PERMIT = Long.MIN_VALUE;
        private static final int IGNORED = 0;
        private static final int RECORDED = 1;
        private static final int OPENED = 2;
        private static final int CLOSED = 3;

        private final long openTimeout;
        private final AtomicReference<CircuitState> state = new AtomicReference<>(CircuitState.CLOSED);
        private final @Nullable CircuitBreakerWindow window;
        @Nullable
        private volatile Throwable lastError;
        private volatile long time = System.currentTimeMillis();
        private final boolean[] outcomes;
        private int next;
        private int calls;
        private int failures;
        private int trials;
        private int successes;
        @Nullable
        private Throwable lastFailure;
        private long generation;
        /**
         * The permit of the last trial call of a circuit without a window.
         */
        private long trialPermit;
        /**
         * The last trial permit taken before the circuit last changed state.
         */
        private long endedTrialPermit;
        private final AtomicLong openedCount = new AtomicLong();
        private volatile long since = System.currentTimeMillis();

        /**
         * @param openTimeout The time the circuit stays open before it half-opens, in millis
         */
        public Circuit(long openTimeout) {
            this(openTimeout, null);
        }

        /**
         * @param openTimeout The time the circuit stays open before it half-opens, in millis
         * @param window      The rolling window, or {@code null} for the circuit breaker of Micronaut
         */
        public Circuit(long openTimeout, @Nullable CircuitBreakerWindow window) {
            this.openTimeout = openTimeout;
            this.window = window;
            this.outcomes = new boolean[window == null ? 0 : window.requestVolumeThreshold()];
        }

        /**
         * @return The time the circuit stays open before it half-opens, in millis
         */
        public long getOpenTimeout() {
            return openTimeout;
        }

        /**
         * @return The rolling window of the circuit, or {@code null}
         */
        public @Nullable CircuitBreakerWindow getWindow() {
            return window;
        }

        /**
         * @return The state of the circuit, as it was last changed: an open circuit whose timeout
         * elapsed half-opens on the next use
         */
        public CircuitState getState() {
            CircuitState current = state.get();
            return current == null ? CircuitState.CLOSED : current;
        }

        /**
         * @return Whether the circuit has been open for longer than its timeout
         */
        public boolean hasOpenTimeoutElapsed() {
            return System.currentTimeMillis() > time + openTimeout;
        }

        /**
         * @param name The name of the circuit
         * @return The state and the counters of the circuit: an open circuit whose timeout
         * elapsed is half-open
         */
        public synchronized CircuitBreakerSnapshot snapshot(String name) {
            CircuitState current = getState();
            if (current == CircuitState.OPEN && hasOpenTimeoutElapsed()) {
                current = CircuitState.HALF_OPEN;
            }
            return new CircuitBreakerSnapshot(name, current, window == null ? 0 : window.requestVolumeThreshold(),
                calls, failures, trials, successes, openedCount.get(), Instant.ofEpochMilli(since));
        }

        /**
         * Half-open a circuit without a window once its timeout elapsed.
         *
         * @return Whether it half-opened
         */
        private boolean halfOpenIfElapsed() {
            if (state.get() != CircuitState.OPEN) {
                return false;
            }
            synchronized (this) {
                if (state.get() == CircuitState.OPEN && hasOpenTimeoutElapsed()) {
                    halfOpen();
                    return true;
                }
                return false;
            }
        }

        /**
         * Take a permit for a call of a circuit without a window: none is needed in a closed
         * circuit, and a half-open one permits a single trial call.
         *
         * @param openFailure What a call of the open circuit fails with
         * @return The permit
         * @throws RuntimeException if the circuit is open, or its trial call is in progress
         */
        private long acquireTrial(OpenFailure openFailure) {
            if (state.get() == CircuitState.CLOSED) {
                return NO_PERMIT;
            }
            synchronized (this) {
                CircuitState current = getState();
                if (current == CircuitState.OPEN) {
                    throw openFailure.toException(lastError);
                }
                if (current == CircuitState.CLOSED) {
                    return NO_PERMIT;
                }
                if (trials > 0 && !hasOpenTimeoutElapsed()) {
                    throw new CircuitOpenException("Circuit Half-Open: the trial call is in progress");
                }
                trials = 1;
                trialPermit++;
                // the next call is permitted if this one reports no outcome within the timeout
                time = System.currentTimeMillis();
                return trialPermit;
            }
        }

        /**
         * Return the permit of a trial call that ended without an outcome, unless another call
         * replaced it.
         *
         * @param permit The permit of the call
         */
        private synchronized void releaseTrial(long permit) {
            if (permit == trialPermit && getState() == CircuitState.HALF_OPEN) {
                trials = 0;
            }
        }

        /**
         * Record the outcome of a call of a circuit without a window.
         *
         * @param permit  The permit of the call
         * @param cause   The exception of the call, or {@code null}
         * @param failure Whether the exception is a failure
         * @return What the outcome changed
         */
        private synchronized int recordTrial(long permit, @Nullable Throwable cause, boolean failure) {
            CircuitState current = getState();
            boolean halfOpen = current == CircuitState.HALF_OPEN;
            // the trials of an earlier half-open state, and in a half-open one the calls that are no trial
            boolean stale = permit == NO_PERMIT ? halfOpen : permit <= endedTrialPermit;
            if (current == CircuitState.OPEN || stale) {
                return IGNORED;
            }
            if (failure) {
                open(cause);
                return OPENED;
            }
            if (halfOpen && cause == null) {
                close();
                return CLOSED;
            }
            // an exception that is no failure decides nothing: another call can be the trial
            releaseTrial(permit);
            return RECORDED;
        }

        /**
         * @return The state of a circuit with a window: half-open once the timeout of an open
         * circuit elapsed, and with new trial permits once the trials of a half-open circuit
         * took longer than the timeout
         */
        synchronized CircuitState windowState() {
            CircuitState current = getState();
            boolean openOrTrialsTaken = current == CircuitState.OPEN
                || current == CircuitState.HALF_OPEN && trials >= Objects.requireNonNull(window).successThreshold();
            if (openOrTrialsTaken && hasOpenTimeoutElapsed()) {
                halfOpen();
            }
            return getState();
        }

        /**
         * Take a permit for a call of a circuit with a window: always in a closed circuit, one
         * of the trial permits in a half-open one. The call reports its outcome with
         * {@link #recordOutcome}, or returns the permit with {@link #release(long)}.
         *
         * @param openFailure What a call of the open circuit fails with
         * @return The generation of the permit
         * @throws RuntimeException if the circuit is open, or its trial permits are taken
         */
        public synchronized long acquire(OpenFailure openFailure) {
            CircuitState current = windowState();
            if (current == CircuitState.OPEN) {
                throw openFailure.toException(lastError);
            }
            if (current == CircuitState.HALF_OPEN) {
                if (trials >= Objects.requireNonNull(window).successThreshold()) {
                    throw new CircuitOpenException("Circuit Half-Open: the trial calls are taken");
                }
                trials++;
            }
            return generation;
        }

        /**
         * Return the permit of a call that ended without an outcome, e.g. cancelled: a trial
         * permit of a half-open circuit can be taken again.
         *
         * @param permit The generation of the permit
         */
        public synchronized void release(long permit) {
            if (permit == generation && getState() == CircuitState.HALF_OPEN && trials > 0) {
                trials--;
            }
        }

        /**
         * Record the outcome of a call of a circuit with a window.
         *
         * @param permit     The generation of the permit of the call
         * @param cause      The exception of the call, or {@code null}
         * @param failure    Whether the outcome is a failure
         * @param owner      The user of the circuit, for the events
         * @param retryState The retry state of the call, for the events
         */
        public void recordOutcome(long permit, @Nullable Throwable cause, boolean failure, CircuitBreakerRetry owner, RetryState retryState) {
            int change;
            Throwable opened;
            synchronized (this) {
                change = recordLocked(permit, failure, cause);
                opened = lastError;
            }
            if (change == 1) {
                owner.publishOpened(retryState, opened == null ? new CircuitOpenException(CIRCUIT_OPEN) : opened);
            } else if (change == -1) {
                owner.publishClosed();
            }
        }

        /**
         * @return 1 if the circuit opened, -1 if it closed, 0 otherwise
         */
        private int recordLocked(long permit, boolean failure, @Nullable Throwable cause) {
            CircuitBreakerWindow w = Objects.requireNonNull(window);
            if (permit != generation) {
                // a call of an older state
                return 0;
            }
            CircuitState current = getState();
            if (current == CircuitState.CLOSED) {
                if (calls == outcomes.length) {
                    if (outcomes[next]) {
                        failures--;
                    }
                } else {
                    calls++;
                }
                outcomes[next] = failure;
                if (failure) {
                    failures++;
                    lastFailure = cause;
                }
                next = (next + 1) % outcomes.length;
                if (calls == outcomes.length && failures >= w.failureThreshold()) {
                    // the success that fills the window opens it with the last failure
                    open(failure ? cause : lastFailure);
                    return 1;
                }
            } else if (current == CircuitState.HALF_OPEN) {
                if (failure) {
                    open(cause);
                    return 1;
                }
                successes++;
                if (successes >= w.successThreshold()) {
                    close();
                    return -1;
                }
            }
            return 0;
        }

        private void open(@Nullable Throwable cause) {
            lastError = cause == null ? new CircuitOpenException(CIRCUIT_OPEN) : cause;
            time = System.currentTimeMillis();
            newGeneration();
            openedCount.incrementAndGet();
            state.set(CircuitState.OPEN);
        }

        private void halfOpen() {
            lastError = null;
            time = System.currentTimeMillis();
            newGeneration();
            state.set(CircuitState.HALF_OPEN);
        }

        private void close() {
            lastError = null;
            time = System.currentTimeMillis();
            newGeneration();
            state.set(CircuitState.CLOSED);
        }

        private void newGeneration() {
            generation++;
            endedTrialPermit = trialPermit;
            since = System.currentTimeMillis();
            calls = 0;
            failures = 0;
            next = 0;
            trials = 0;
            successes = 0;
            lastFailure = null;
            Arrays.fill(outcomes, false);
        }
    }
}
