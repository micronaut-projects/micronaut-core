/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.http.server;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.execution.ImperativeExecutionFlow;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.BodyPublishers;
import io.micronaut.http.body.stream.ReactorInterop;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The pieces of a response whose body is a publisher, without Reactor operators. Each item of the
 * body is written to a piece, in order and one at a time: an item is requested once the piece of
 * the previous one was taken, and the subscriber of the pieces controls the demand.
 * <p>
 * The flow of {@link #write} completes once the first piece is written, or once the body ends
 * without items, with the publisher of the pieces, so that a failure before the first piece can
 * still be answered with an error response: the flow fails with it. A failure after the first
 * piece fails the pieces once the pieces before it were taken.
 * <p>
 * A piece that cannot be taken, because the subscriber cancelled or the pieces failed, is closed.
 * An item of the body that is dropped without being written is released with the given discard
 * action, and a Reactor body sees it as its discard hook.
 * When the pieces complete, fail or are cancelled, they end: the given callback runs once.
 *
 * @param <T> The type of an item of the body
 * @author Denis Stepanov
 * @since 5.3.0
 */
@Internal
final class ResponsePieces<T> implements Subscriber<T>, Publisher<ByteBody>, Subscription {
    private final PieceEncoder<? super T> encoder;
    private final Runnable onEnd;
    private final Consumer<Object> discardItem;

    // all of the following are guarded by this
    private @Nullable DelayedExecutionFlow<Publisher<ByteBody>> result;
    private boolean resultSucceeded;
    private @Nullable Throwable resultError;
    private @Nullable Subscription upstream;
    /**
     * A subscriber subscribed to the pieces; a later one is rejected.
     */
    private boolean claimed;
    /**
     * The subscriber of the pieces, until it cancels or receives its terminal signal (rule 3.13).
     */
    private @Nullable Subscriber<? super ByteBody> downstream;
    /**
     * The subscriber of the pieces has its subscription, so signals may be delivered.
     */
    private boolean subscribed;
    private long demand;
    /**
     * An item was requested from the body and has not arrived yet.
     */
    private boolean requested;
    /**
     * An item is being written.
     */
    private boolean writing;
    /**
     * The flow of the item being written, while it is pending. Cancelled with the pieces.
     */
    private @Nullable ExecutionFlow<? extends CloseableByteBody> pendingFlow;
    /**
     * The number of items whose writing has started, and the number of those that are done.
     */
    private long started;
    private long finished;
    /**
     * A written piece that waits to be taken. At most one item is requested, written or waiting.
     */
    private @Nullable CloseableByteBody ready;
    /**
     * The body completed or failed.
     */
    private boolean bodyDone;
    /**
     * The failure of the body or of a write, delivered once the piece before it was taken.
     */
    private @Nullable Throwable failure;
    /**
     * The flow of {@link #write} completed or failed.
     */
    private boolean resultDone;
    private boolean cancelled;
    /**
     * The flow was cancelled before anyone subscribed to the pieces: a later subscriber fails.
     */
    private boolean abandoned;
    /**
     * The failure of a request for no pieces, delivered instead of anything else.
     */
    private @Nullable Throwable badRequest;
    /**
     * The subscriber of the pieces received its terminal signal, or the flow failed.
     */
    private boolean terminated;
    private boolean ended;
    /**
     * A thread delivers signals; another one that has signals to deliver leaves them to it.
     */
    private boolean draining;
    private boolean missed;

    private ResponsePieces(PieceEncoder<? super T> encoder, Runnable onEnd, Consumer<Object> discardItem) {
        this.encoder = encoder;
        this.onEnd = onEnd;
        this.discardItem = discardItem;
    }

    /**
     * Write the items of a body to pieces.
     *
     * @param body   The body
     * @param writer Writes an item to a piece; a flow without a value writes no piece
     * @param onEnd  Runs once when the pieces complete, fail or are cancelled
     * @param <T>    The type of an item of the body
     * @return A flow that completes with the publisher of the pieces once the first piece is
     * written or the body ended without items, or that fails with a failure before the first piece
     */
    static <T> ExecutionFlow<Publisher<ByteBody>> write(Publisher<T> body,
                                                        Function<? super T, ? extends ExecutionFlow<? extends CloseableByteBody>> writer,
                                                        Runnable onEnd) {
        return write(body, writer, onEnd, ResponsePieces::discard);
    }

    /**
     * Write the items of a body to pieces, like {@link #write(Publisher, Function, Runnable)}.
     *
     * @param body        The body
     * @param writer      Writes an item to a piece; a flow without a value writes no piece
     * @param onEnd       Runs once when the pieces complete, fail or are cancelled
     * @param discardItem Releases an item of the body that is dropped without being written
     * @param <T>         The type of an item of the body
     * @return A flow that completes with the publisher of the pieces once the first piece is
     * written or the body ended without items, or that fails with a failure before the first piece
     */
    static <T> ExecutionFlow<Publisher<ByteBody>> write(Publisher<T> body,
                                                        Function<? super T, ? extends ExecutionFlow<? extends CloseableByteBody>> writer,
                                                        Runnable onEnd,
                                                        Consumer<Object> discardItem) {
        return writeDirect(body, writer::apply, onEnd, discardItem);
    }

    /**
     * Write the items of a body to pieces using a {@link PieceEncoder} that may return a
     * {@link CloseableByteBody} directly for synchronous writers.
     */
    static <T> ExecutionFlow<Publisher<ByteBody>> writeDirect(Publisher<T> body,
                                                              PieceEncoder<? super T> encoder,
                                                              Runnable onEnd,
                                                              Consumer<Object> discardItem) {
        ResponsePieces<T> pieces = new ResponsePieces<>(encoder, onEnd, discardItem);
        ReactorInterop.subscribe(body, pieces, null, discardItem);
        return pieces.createResultFlow();
    }

    private ExecutionFlow<Publisher<ByteBody>> createResultFlow() {
        DelayedExecutionFlow<Publisher<ByteBody>> delayed;
        synchronized (this) {
            if (resultSucceeded) {
                return new ImmediateFlow(this);
            }
            if (resultError != null) {
                return ExecutionFlow.error(resultError);
            }
            delayed = DelayedExecutionFlow.create();
            result = delayed;
        }
        delayed.onCancel(this::abandon);
        return delayed;
    }

    /**
     * A response that is abandoned before anyone took its pieces cancels the body. The hook of a
     * flow also runs when the flow is cancelled after it completed: the pieces then belong to
     * their subscriber. A caller that was given the pieces and does not subscribe to them abandons
     * them too.
     */
    void abandon() {
        synchronized (this) {
            if (claimed) {
                return;
            }
            abandoned = true;
        }
        cancel();
    }

    private static void discard(Object item) {
        if (item instanceof CloseableByteBody body) {
            body.close();
        }
    }

    @Override
    public void onSubscribe(Subscription s) {
        boolean cancel;
        synchronized (this) {
            cancel = upstream != null || cancelled;
            if (upstream == null) {
                upstream = s;
            }
        }
        if (cancel) {
            s.cancel();
        } else {
            // requests the first item
            drain();
        }
    }

    @Override
    public void onNext(T item) {
        long number;
        boolean drop;
        synchronized (this) {
            requested = false;
            drop = cancelled || terminated;
            if (!drop) {
                writing = true;
                number = ++started;
            } else {
                number = 0;
            }
        }
        if (drop) {
            discardItem.accept(item);
            return;
        }
        Object encoded;
        try {
            encoded = Objects.requireNonNull(encoder.encode(item), "The writer returned a null flow");
        } catch (Throwable e) {
            discardItem.accept(item);
            written(null, e);
            return;
        }
        if (encoded instanceof CloseableByteBody piece) {
            written(piece, null);
            return;
        }
        @SuppressWarnings("unchecked")
        ExecutionFlow<? extends CloseableByteBody> flow = (ExecutionFlow<? extends CloseableByteBody>) encoded;
        ImperativeExecutionFlow<? extends CloseableByteBody> complete = flow.tryComplete();
        if (complete != null) {
            written(complete.getValue(), complete.getError());
            return;
        }
        // registered before the flow can be cancelled, which rejects further steps. A piece that
        // is written after a cancellation is closed in written
        flow.onComplete(this::written);
        boolean cancelNow;
        synchronized (this) {
            // the pieces may have been cancelled while the writer ran. The flow is only kept while
            // it has not completed: written may already have run
            cancelNow = cancelled;
            if (!cancelNow && finished < number) {
                pendingFlow = flow;
            }
        }
        if (cancelNow) {
            flow.cancel();
        }
    }

    private void written(@Nullable CloseableByteBody piece, @Nullable Throwable error) {
        boolean drop;
        boolean drain = false;
        synchronized (this) {
            pendingFlow = null;
            finished++;
            writing = false;
            drop = cancelled || terminated;
            if (!drop) {
                if (error != null) {
                    if (failure == null) {
                        failure = error;
                    } else if (failure != error) {
                        failure.addSuppressed(error);
                    }
                } else {
                    ready = piece;
                }
                drain = enterDrain();
            }
        }
        if (drop) {
            if (piece != null) {
                piece.close();
            }
        } else if (drain) {
            drainLoop();
        }
    }

    @Override
    public void onError(Throwable t) {
        synchronized (this) {
            if (bodyDone || terminated || cancelled) {
                return;
            }
            bodyDone = true;
            // no item answers the request any more
            requested = false;
            if (failure == null) {
                failure = t;
            } else if (failure != t) {
                failure.addSuppressed(t);
            }
        }
        drain();
    }

    @Override
    public void onComplete() {
        synchronized (this) {
            if (bodyDone || terminated || cancelled) {
                return;
            }
            bodyDone = true;
            requested = false;
        }
        drain();
    }

    @Override
    public void subscribe(Subscriber<? super ByteBody> s) {
        boolean accepted;
        synchronized (this) {
            accepted = !claimed;
            if (accepted) {
                claimed = true;
                downstream = s;
            }
        }
        if (!accepted) {
            BodyPublishers.reject(s, "The pieces of a response are published to a single subscriber");
            return;
        }
        s.onSubscribe(this);
        synchronized (this) {
            subscribed = true;
        }
        // the end of a body without items needs no demand, and the pieces of an abandoned response
        // fail
        drain();
    }

    @Override
    public void request(long n) {
        boolean drain;
        synchronized (this) {
            if (n <= 0) {
                if (badRequest == null) {
                    badRequest = BodyPublishers.nonPositiveRequest(n);
                }
            } else {
                demand = BodyPublishers.addCap(demand, n);
            }
            drain = enterDrain();
        }
        if (drain) {
            drainLoop();
        }
    }

    @Override
    public void cancel() {
        CloseableByteBody piece;
        ExecutionFlow<? extends CloseableByteBody> flow;
        Subscription s;
        synchronized (this) {
            if (cancelled || terminated) {
                return;
            }
            cancelled = true;
            downstream = null;
            piece = ready;
            ready = null;
            flow = pendingFlow;
            pendingFlow = null;
            s = upstream;
        }
        if (s != null) {
            s.cancel();
        }
        if (flow != null) {
            flow.cancel();
        }
        if (piece != null) {
            piece.close();
        }
        end();
    }

    private void drain() {
        boolean drain;
        synchronized (this) {
            drain = enterDrain();
        }
        if (drain) {
            drainLoop();
        }
    }

    /**
     * Must hold the lock.
     *
     * @return Whether the caller delivers the signals, otherwise the thread that does is told
     * to look again
     */
    private boolean enterDrain() {
        if (draining) {
            missed = true;
            return false;
        }
        draining = true;
        return true;
    }

    /**
     * Deliver what is due: complete or fail the flow of {@link #write} before the first piece,
     * then the pieces the subscriber requested, then the completion or the failure once no piece
     * is pending, and request the next item when a piece was taken.
     * <p>
     * The next item is requested after this loop let go: a body that emits it while it is
     * requested writes it and delivers it itself, inside its own loop, instead of being asked
     * again for every item. A body bounds that recursion, as the reactive streams specification
     * requires.
     */
    private void drainLoop() {
        while (true) {
            Action action;
            CloseableByteBody piece = null;
            Throwable error = null;
            Subscriber<? super ByteBody> s;
            Subscription up;
            ExecutionFlow<? extends CloseableByteBody> pending = null;
            synchronized (this) {
                s = downstream;
                up = upstream;
                action = next();
                if (action == Action.FAIL || action == Action.COMPLETE || action == Action.ABANDONED || action == Action.BAD_REQUEST) {
                    downstream = null;
                }
                if (action == Action.EMIT) {
                    piece = ready;
                    ready = null;
                    if (demand != Long.MAX_VALUE) {
                        demand--;
                    }
                } else if (action == Action.FAIL || action == Action.FAIL_RESULT) {
                    error = failure;
                } else if (action == Action.BAD_REQUEST) {
                    error = badRequest;
                    piece = ready;
                    ready = null;
                    pending = pendingFlow;
                    pendingFlow = null;
                } else if (action == Action.REQUEST) {
                    // the only action: nothing is in flight, and what arrives later drains again
                    draining = false;
                    missed = false;
                } else if (action == Action.IDLE) {
                    if (missed) {
                        missed = false;
                        continue;
                    }
                    draining = false;
                    return;
                }
            }
            switch (action) {
                case REQUEST -> {
                    Objects.requireNonNull(up).request(1);
                    return;
                }
                case COMPLETE_RESULT -> {
                    DelayedExecutionFlow<Publisher<ByteBody>> flow;
                    synchronized (this) {
                        resultSucceeded = true;
                        flow = result;
                    }
                    if (flow != null) {
                        flow.complete(this);
                    }
                }
                case FAIL_RESULT -> {
                    cancelBody(up);
                    end();
                    Throwable err = Objects.requireNonNull(error);
                    DelayedExecutionFlow<Publisher<ByteBody>> flow;
                    synchronized (this) {
                        resultError = err;
                        flow = result;
                    }
                    if (flow != null) {
                        flow.completeExceptionally(err);
                    }
                }
                case EMIT -> Objects.requireNonNull(s).onNext(Objects.requireNonNull(piece));
                case FAIL -> {
                    cancelBody(up);
                    end();
                    Objects.requireNonNull(s).onError(Objects.requireNonNull(error));
                }
                case COMPLETE -> {
                    end();
                    Objects.requireNonNull(s).onComplete();
                }
                case ABANDONED -> Objects.requireNonNull(s).onError(new CancellationException("The response was abandoned before its pieces were subscribed to"));
                case BAD_REQUEST -> {
                    if (piece != null) {
                        piece.close();
                    }
                    if (pending != null) {
                        pending.cancel();
                    }
                    cancelBody(up);
                    end();
                    Objects.requireNonNull(s).onError(Objects.requireNonNull(error));
                }
                default -> throw new IllegalStateException("Unexpected action " + action);
            }
        }
    }

    /**
     * Must hold the lock.
     *
     * @return The next action, with the state updated for it
     */
    private Action next() {
        if (abandoned && subscribed && !terminated) {
            terminated = true;
            return Action.ABANDONED;
        }
        if (cancelled || terminated) {
            return Action.IDLE;
        }
        boolean idleBody = !requested && !writing && ready == null;
        if (!resultDone) {
            if (ready != null || (idleBody && bodyDone && failure == null)) {
                resultDone = true;
                return Action.COMPLETE_RESULT;
            }
            if (idleBody && failure != null) {
                resultDone = true;
                terminated = true;
                return Action.FAIL_RESULT;
            }
            if (idleBody && !bodyDone && upstream != null) {
                // the first item, which the flow waits for
                requested = true;
                return Action.REQUEST;
            }
            return Action.IDLE;
        }
        if (!subscribed) {
            return Action.IDLE;
        }
        if (badRequest != null) {
            terminated = true;
            return Action.BAD_REQUEST;
        }
        if (ready != null) {
            return demand > 0 ? Action.EMIT : Action.IDLE;
        }
        if (requested || writing) {
            return Action.IDLE;
        }
        if (failure != null) {
            terminated = true;
            return Action.FAIL;
        }
        if (bodyDone) {
            terminated = true;
            return Action.COMPLETE;
        }
        if (demand > 0 && upstream != null) {
            requested = true;
            return Action.REQUEST;
        }
        return Action.IDLE;
    }

    /**
     * Cancel the body after a failure to write, unless the body failed or completed itself.
     */
    private void cancelBody(@Nullable Subscription up) {
        boolean cancel;
        synchronized (this) {
            cancel = !bodyDone;
        }
        if (cancel && up != null) {
            up.cancel();
        }
    }

    private void end() {
        synchronized (this) {
            if (ended) {
                return;
            }
            ended = true;
        }
        onEnd.run();
    }

    private enum Action {
        IDLE,
        REQUEST,
        COMPLETE_RESULT,
        FAIL_RESULT,
        EMIT,
        FAIL,
        COMPLETE,
        ABANDONED,
        BAD_REQUEST
    }

    /**
     * Immediate flow returned when the first piece (or empty completion) is produced synchronously
     * during {@link #write}, avoiding {@link DelayedExecutionFlow} overhead while still abandoning
     * the pieces if the flow is cancelled before anyone subscribes to them.
     */
    private static final class ImmediateFlow implements ImperativeExecutionFlow<Publisher<ByteBody>> {
        private final ResponsePieces<?> pieces;

        ImmediateFlow(ResponsePieces<?> pieces) {
            this.pieces = pieces;
        }

        @Override
        public Publisher<ByteBody> getValue() {
            return pieces;
        }

        @Override
        public @Nullable Throwable getError() {
            return null;
        }

        @Override
        public Map<String, Object> getContext() {
            return Collections.emptyMap();
        }

        @Override
        public <R> ExecutionFlow<R> flatMap(Function<? super Publisher<ByteBody>, ? extends ExecutionFlow<? extends R>> transformer) {
            return ExecutionFlow.just((Publisher<ByteBody>) pieces).flatMap(transformer);
        }

        @Override
        public <R> ExecutionFlow<R> then(Supplier<? extends ExecutionFlow<? extends R>> supplier) {
            return ExecutionFlow.just((Publisher<ByteBody>) pieces).then(supplier);
        }

        @Override
        public <R> ExecutionFlow<R> map(Function<? super Publisher<ByteBody>, ? extends R> transformer) {
            return ExecutionFlow.just((Publisher<ByteBody>) pieces).map(transformer);
        }

        @Override
        public ExecutionFlow<Publisher<ByteBody>> onErrorResume(Function<? super Throwable, ? extends ExecutionFlow<? extends Publisher<ByteBody>>> fallback) {
            return this;
        }

        @Override
        public ExecutionFlow<Publisher<ByteBody>> putInContext(String key, Object value) {
            return ExecutionFlow.just((Publisher<ByteBody>) pieces).putInContext(key, value);
        }

        @Override
        public ExecutionFlow<Publisher<ByteBody>> putInContextIfAbsent(String key, Object value) {
            return ExecutionFlow.just((Publisher<ByteBody>) pieces).putInContextIfAbsent(key, value);
        }

        @Override
        public void onComplete(BiConsumer<? super @Nullable Publisher<ByteBody>, @Nullable Throwable> fn) {
            fn.accept(pieces, null);
        }

        @Override
        public void cancel() {
            pieces.abandon();
        }

        @Override
        public CompletableFuture<Publisher<ByteBody>> toCompletableFuture() {
            return CompletableFuture.completedFuture(pieces);
        }

        @Override
        public void completeTo(CompletableFuture<Publisher<ByteBody>> future) {
            future.complete(pieces);
        }
    }

    /**
     * Encodes an item of a streamed response body into either a {@link CloseableByteBody}
     * directly (when synchronous, avoiding an {@link ExecutionFlow} wrapper allocation per item)
     * or an {@link ExecutionFlow} of {@link CloseableByteBody}.
     *
     * @param <T> The item type
     */
    @FunctionalInterface
    interface PieceEncoder<T> {
        Object encode(T item);
    }
}
