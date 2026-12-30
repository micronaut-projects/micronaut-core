package io.micronaut.http.asynctype

import io.micronaut.core.convert.MutableConversionService
import io.micronaut.core.convert.TypeConverter
import io.micronaut.core.convert.TypeConverterRegistrar
import io.micronaut.core.type.TypeInformationProvider
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit

/**
 * An asynchronous type that is no CompletionStage, as the future of another language is.
 */
abstract class Deferred<T> {
    private final CompletableFuture<T> result

    protected Deferred(CompletableFuture<T> result) {
        this.result = result
    }

    static <T> Deferred<T> of(CompletableFuture<T> result) {
        new Implementation<T>(result)
    }

    /** The class of the values, which methods do not declare. */
    private static final class Implementation<T> extends Deferred<T> {
        Implementation(CompletableFuture<T> result) {
            super(result)
        }
    }

    /** Completes after the method that returns it has returned. */
    static <T> Deferred<T> later(Closure<T> value) {
        of(CompletableFuture.supplyAsync({ value.call() }, CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS)))
    }

    T join() {
        result.join()
    }

    CompletionStage<T> stage() {
        result.minimalCompletionStage()
    }

    /**
     * One that is reactive too, and has to be used as an asynchronous type nevertheless.
     */
    static final class AndReactive<T> extends Deferred<T> implements Publisher<T> {
        AndReactive(Deferred<T> deferred) {
            super(deferred.stage().toCompletableFuture())
        }

        @Override
        void subscribe(Subscriber<? super T> subscriber) {
            throw new UnsupportedOperationException('used as a publisher')
        }
    }

    /**
     * One whose class is a stage too, which the declared type does not tell.
     */
    static final class AndStage<T> extends Deferred<T> {
        @Delegate
        private final CompletionStage<T> delegate

        AndStage(Deferred<T> deferred) {
            super(deferred.stage().toCompletableFuture())
            this.delegate = deferred.stage()
        }
    }

    /**
     * One whose stage is reactive too, and has to be used as a stage nevertheless.
     */
    static final class OfReactiveStage<T> extends Deferred<T> {
        OfReactiveStage(Deferred<T> deferred) {
            super(deferred.stage().toCompletableFuture())
        }

        @Override
        CompletionStage<T> stage() {
            ReactiveFuture.of(super.stage())
        }
    }

    /**
     * An interface that is asynchronous too.
     */
    static interface Awaitable<T> {
    }

    /**
     * A stage that is reactive too, without a provider, and has to be used as a stage.
     */
    static final class ReactiveFuture<T> extends CompletableFuture<T> implements Publisher<T> {
        static <T> ReactiveFuture<T> of(CompletionStage<T> stage) {
            def future = new ReactiveFuture<T>()
            stage.whenComplete { value, error -> error == null ? future.complete(value) : future.completeExceptionally(error) }
            future
        }

        @Override
        void subscribe(Subscriber<? super T> subscriber) {
            throw new UnsupportedOperationException('used as a publisher')
        }
    }

    /**
     * A stage that is a publisher of the JDK too, and has to be used as a stage.
     */
    static final class FlowFuture<T> extends CompletableFuture<T> implements Flow.Publisher<T> {
        @Override
        void subscribe(Flow.Subscriber<? super T> subscriber) {
            throw new UnsupportedOperationException('used as a publisher')
        }
    }

    /**
     * One whose module forgot the converter.
     */
    static final class Unconvertible<T> {
    }

    static final class Provider implements TypeInformationProvider {
        @Override
        boolean isAsync(Class<?> type) {
            Deferred.isAssignableFrom(type) || Awaitable.isAssignableFrom(type) || type == Unconvertible
        }
    }

    static final class Converters implements TypeConverterRegistrar {
        @Override
        void register(MutableConversionService conversionService) {
            conversionService.addConverter(Deferred, CompletionStage, { Deferred deferred, Class target, context ->
                target == CompletionStage ? Optional.of(deferred.stage()) : Optional.empty()
            } as TypeConverter)
            conversionService.addConverter(CompletionStage, Deferred, { CompletionStage stage, Class target, context ->
                Optional.of(Deferred.of(stage.toCompletableFuture()))
            } as TypeConverter)
            conversionService.addConverter(CompletionStage, AndReactive, { CompletionStage stage, Class target, context ->
                Optional.of(new AndReactive(Deferred.of(stage.toCompletableFuture())))
            } as TypeConverter)
        }
    }
}
