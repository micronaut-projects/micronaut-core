// The types the generated declarations of the Java API refer to. Hand-written: each one describes what GraalJS
// hands to JavaScript for the Java type it is named after.
declare module "micronaut" {
    /** A Java int, short or byte. A number without a fraction. */
    export type int = number;
    /** A Java long. A number, exact up to 2^53. */
    export type long = number;

    export type JavaClassDecorator = ClassDecorator;
    export type JavaMethodDecorator = MethodDecorator;
    export type JavaPropertyDecorator = PropertyDecorator;
    export type JavaParameterDecorator = ParameterDecorator;
    /** What a class decorator is applied to. */
    export type JavaDecoratorTarget = Function;
    export type JavaPropertyDescriptor = PropertyDescriptor;

    /** java.lang.Class */
    export interface JavaClass<T = any> {
        getName(): string;
        getSimpleName(): string;
    }

    /** java.lang.Iterable */
    export interface JavaIterable<T = any> extends Iterable<T> {
    }

    /** java.util.Collection */
    export interface JavaCollection<T = any> extends JavaIterable<T> {
        size(): int;
        isEmpty(): boolean;
        contains(value: any): boolean;
        add(value: T): boolean;
    }

    /** java.util.List: indexed and iterable like an array, with the methods of the Java list. */
    export interface JavaList<T = any> extends JavaCollection<T> {
        readonly length: int;
        [index: number]: T;
        get(index: int): T;
    }

    /** java.util.Set */
    export interface JavaSet<T = any> extends JavaCollection<T> {
    }

    /** java.util.Map */
    export interface JavaMap<K = any, V = any> {
        size(): int;
        isEmpty(): boolean;
        get(key: K): V | null;
        put(key: K, value: V): V | null;
        containsKey(key: any): boolean;
        keySet(): JavaSet<K>;
    }

    /** java.util.Optional */
    export interface JavaOptional<T = any> {
        isPresent(): boolean;
        isEmpty(): boolean;
        get(): T;
        orElse(other: T | null): T | null;
    }

    /** java.util.concurrent.CompletionStage. Not awaitable as it is: a generated facade turns it into a promise. */
    export interface JavaFuture<T = any> {
        toCompletableFuture(): JavaFuture<T>;
    }

    /** org.reactivestreams.Publisher */
    export interface JavaPublisher<T = any> {
    }
}
