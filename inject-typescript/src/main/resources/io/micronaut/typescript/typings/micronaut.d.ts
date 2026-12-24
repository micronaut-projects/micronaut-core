// The types the generated declarations of the Java API refer to. Hand-written: each one describes what GraalJS
// hands to JavaScript for the Java type it is named after.
declare module "micronaut" {
    /** A Java int, short or byte. A number without a fraction. */
    export type int = number;
    /** A Java long. A number, exact up to 2^53. */
    export type long = number;
    /**
     * A Java byte[]: the bytes of an upload, of a file, of a digest. What Java hands over is its own array, which
     * is read by index and has a length, each byte a number from -128 to 127; `Uint8Array.from(bytes)` copies it.
     * Where Java takes one, a `Uint8Array` or an array of numbers is copied to a Java array. Where Java takes any
     * object, as the key of a generic type, give a `Uint8Array`: an array of numbers is a list there.
     */
    export interface bytes extends ArrayLike<int>, Iterable<int> {
    }

    export type JavaClassDecorator = ClassDecorator;
    export type JavaMethodDecorator = MethodDecorator;
    export type JavaPropertyDecorator = PropertyDecorator;
    export type JavaParameterDecorator = ParameterDecorator;
    /**
     * An annotation that Java allows on a field and on no parameter. It is written on a field, and on a parameter of
     * a constructor that declares a property: `constructor(@Id @GeneratedValue public id: long | null)`. A parameter
     * of a method has a key, and is refused.
     */
    export type JavaFieldDecorator = PropertyDecorator & ((target: object, propertyKey: undefined, parameterIndex: number) => void);
    /** What a class decorator is applied to. */
    export type JavaDecoratorTarget = Function;
    export type JavaPropertyDescriptor = PropertyDescriptor;

    // Names what a class is the class of. It is never there when the application runs: it lets the compiler work
    // out the type argument where a class is given, so that find("name", String) is an optional of string.
    const classOf: unique symbol;
    // Tells a set from a collection that is no set, which have the same methods. It is never there either.
    const setOf: unique symbol;

    /** java.lang.Class */
    export interface JavaClass<T = any> {
        getName(): string;
        getSimpleName(): string;
        readonly [classOf]?: T;
    }

    /**
     * A class where a Java method takes one: a java.lang.Class, the declaration of a Java type that is imported, or
     * a class of the application that has a Java type, as a data class has.
     */
    export type JavaClassOf<T = any> = JavaClass<T> | { readonly prototype: T };

    /**
     * An error of JavaScript where a Java method takes an exception: an object of Error or of a class that extends
     * it. Java is handed the exception of the class, or the one a call that threw the error would end with.
     */
    export type ThrownError = Error;

    /**
     * An exception of Java, as a Java method throws one or returns one: what java.lang.Throwable declares of it,
     * which tells it from the fields of a line of a log.
     */
    export interface JavaThrowable {
        getMessage(): string | null;
        getLocalizedMessage(): string | null;
    }

    /** A class where an annotation takes one: a class of the application, or the declaration of a Java type. */
    export type JavaClassLiteral = JavaClass<any> | Function;

    /** java.lang.Iterable */
    export interface JavaIterable<T = any> extends Iterable<T> {
        forEach(action: (value: T) => void): void;
    }

    /** java.util.Collection. Where it takes a collection, an array of JavaScript is one. */
    export interface JavaCollection<T = any> extends JavaIterable<T> {
        size(): int;
        isEmpty(): boolean;
        contains(value: any): boolean;
        containsAll(values: JavaCollection<any> | readonly any[]): boolean;
        add(value: T): boolean;
        addAll(values: JavaCollection<T> | readonly T[]): boolean;
        remove(value: any): boolean;
        removeAll(values: JavaCollection<any> | readonly any[]): boolean;
        removeIf(filter: (value: T) => boolean): boolean;
        retainAll(values: JavaCollection<any> | readonly any[]): boolean;
        clear(): void;
        stream(): import("java:java.util.stream").Stream<T>;
    }

    /** java.util.List: indexed and iterable like an array, with the methods of the Java list. */
    export interface JavaList<T = any> extends JavaCollection<T>, ArrayLike<T> {
        readonly length: int;
        [index: number]: T;
        get(index: int): T;
        set(index: int, value: T): T;
        // the overload of the collection last, which the compiler infers the type of an element from
        add(index: int, value: T): void;
        add(value: T): boolean;
        indexOf(value: any): int;
        lastIndexOf(value: any): int;
        subList(from: int, to: int): JavaList<T>;
    }

    /** java.util.Set */
    export interface JavaSet<T = any> extends JavaCollection<T> {
        readonly [setOf]: T;
    }

    /** java.util.Map. Where it takes a map, a Map of JavaScript is one. */
    export interface JavaMap<K = any, V = any> {
        size(): int;
        isEmpty(): boolean;
        get(key: K): V | null;
        getOrDefault(key: any, defaultValue: V): V;
        put(key: K, value: V): V | null;
        putIfAbsent(key: K, value: V): V | null;
        putAll(values: JavaMap<K, V> | ReadonlyMap<K, V>): void;
        containsKey(key: any): boolean;
        containsValue(value: any): boolean;
        remove(key: any): V | null;
        clear(): void;
        forEach(action: (key: K, value: V) => void): void;
        keySet(): JavaSet<K>;
        values(): JavaCollection<V>;
        entrySet(): JavaSet<JavaMapEntry<K, V>>;
    }

    /** java.util.Map.Entry */
    export interface JavaMapEntry<K = any, V = any> {
        getKey(): K;
        getValue(): V;
    }

    /** java.util.Optional */
    export interface JavaOptional<T = any> {
        isPresent(): boolean;
        isEmpty(): boolean;
        get(): T;
        /** What it holds, or the other value: of the type it holds where that is one. */
        orElse(other: T): T;
        orElse(other: T | null): T | null;
        orElseGet(supplier: () => T): T;
        orElseThrow(): T;
        /** What it holds, or throws what the function returns, an error of JavaScript or an exception of Java. */
        orElseThrow(supplier: () => ThrownError | JavaThrowable): T;
        ifPresent(action: (value: T) => void): void;
        ifPresentOrElse(action: (value: T) => void, otherwise: () => void): void;
        or(supplier: () => JavaOptional<T>): JavaOptional<T>;
        stream(): import("java:java.util.stream").Stream<T>;
        filter(predicate: (value: T) => boolean): JavaOptional<T>;
        map<U>(mapper: (value: T) => U | null): JavaOptional<U>;
        flatMap<U>(mapper: (value: T) => JavaOptional<U>): JavaOptional<U>;
    }

    /**
     * java.util.concurrent.CompletionStage. Awaited like a promise, whichever Java call returned it. A stage that
     * failed throws the Java exception at the await.
     */
    export interface JavaFuture<T = any> extends PromiseLike<T> {
        toCompletableFuture(): JavaFuture<T>;
    }

    /**
     * org.reactivestreams.Publisher, and Reactor's Flux. Iterated with `for await`, which asks for one item for each
     * turn of the loop and cancels when the loop is left. It is not awaited: an async function that returns one
     * returns the publisher.
     */
    export interface JavaPublisher<T = any> extends AsyncIterable<T> {
    }

    /**
     * A publisher of one item at most, such as Reactor's Mono, or what a Java method marked `@SingleResult` returns.
     * Awaited like a promise for its item, or for null when it completes without one.
     */
    export interface JavaSinglePublisher<T = any> extends JavaPublisher<T>, PromiseLike<T | null> {
    }

    /**
     * What applying an annotation gives: a decorator of a class, a method, a property or a parameter.
     */
    export type AnnotationDecorator = ClassDecorator & MethodDecorator & PropertyDecorator & ParameterDecorator;

    type RequiredAnnotationMembers<M> = { [K in keyof M]-?: {} extends Pick<M, K> ? never : K }[keyof M];

    // The type of the member named value, where an annotation has one and requires no other member
    type SoleAnnotationValue<M> = M extends { value?: infer V }
        ? ([Exclude<RequiredAnnotationMembers<M>, "value">] extends [never] ? Exclude<V, undefined> : never) : never;

    /** An annotation declared in TypeScript with its members, as a decorator and as the value of a member whose type is the annotation. */
    export type AppliedAnnotation<M> = AnnotationDecorator & DeclaredAnnotation<M>;

    // What is written for a member: an annotation where the member is an annotation, and for a class also the
    // declaration of a Java type or a class of the application
    type AnnotationMember<V> = 0 extends 1 & V ? V
        : V extends (...args: any[]) => unknown ? AnnotationDecorator
        : V extends JavaClass ? JavaClassLiteral
        : V extends readonly (infer E)[] ? AnnotationMember<E>[]
        : V;
    type AnnotationMembers<M> = { [K in keyof M]: AnnotationMember<M[K]> };

    /**
     * An annotation declared in TypeScript. It is applied by its name where no member is required, and called with
     * its members otherwise, as an annotation of the Java API is. Where it requires no member but `value`, it is
     * also called with that value alone, as `@Cylinders(8)`. It is the class of the annotation too, where a Java
     * method takes or returns one: `getAnnotationType() { return Cylinders; }`.
     */
    export type DeclaredAnnotation<M> =
        ([RequiredAnnotationMembers<M>] extends [never] ? AnnotationDecorator & (() => AppliedAnnotation<M>) : unknown)
        & ((members: AnnotationMembers<M> | AnnotationMember<SoleAnnotationValue<M>>) => AppliedAnnotation<M>)
        & JavaClass;

    // The members an annotation is written with: the type argument of one that TypeScript declares, and what the last
    // signature of one of Java takes
    type WrittenMembers<A> = A extends DeclaredAnnotation<infer M> ? M
        : A extends (members: infer M) => unknown ? NonNullable<M> : {};

    // What Java returns for a member. One that is an array of Java may be written as a single value of it.
    type AnnotationMemberValue<V> = 0 extends 1 & V ? V
        : [Extract<V, readonly unknown[]>] extends [never]
            ? [JavaClass] extends [V] ? JavaClass
            : [V] extends [DeclaredAnnotation<any>] ? AnnotationOf<V>
            : [V] extends [(...args: any[]) => unknown] ? any
            : V
        : Extract<V, readonly unknown[]> extends readonly (infer E)[] ? ArrayLike<AnnotationMemberValue<E>> & Iterable<AnnotationMemberValue<E>> : never;

    /**
     * An annotation as Java hands it to TypeScript, whose members are read by calling them, as in Java. The type of
     * the constant, `typeof Adults`, is what decorates a class, and has no members to read:
     *
     * ```
     * export class AdultsFilterFactory implements FilterFactory<AnnotationOf<typeof Adults>, Person> {
     *     create(annotation: AnnotationOf<typeof Adults>): Filter<Person> {
     *         return Filters.equal("gender", annotation.value());
     *     }
     * }
     * ```
     */
    export type AnnotationOf<A> = { annotationType(): JavaClass }
        // a member that is left out has its default, so Java returns a value for each
        & { readonly [K in keyof WrittenMembers<A>]-?: () => AnnotationMemberValue<Exclude<WrittenMembers<A>[K], undefined>> };

    /**
     * Declares an annotation from a class: its properties are the members, an initializer is the default of an
     * optional member, and the decorators of the class and of its properties are the annotations of the annotation
     * and of its members.
     *
     * ```
     * @Qualifier
     * class CylindersMembers {
     *     declare value: int;
     *     @NonBinding description?: string;
     * }
     * export const Cylinders = annotation(CylindersMembers);
     * ```
     *
     * The declaration is read by the build, so the class and the constant have to be at the top of the same module.
     * The class is never constructed.
     */
    export function annotation<M extends object>(members: abstract new () => M): DeclaredAnnotation<M>;
    /**
     * Declares an annotation. The arguments are the annotations of the annotation, which make it a stereotype: a
     * qualifier, a scope, an interceptor binding. A type argument declares its members; one that may be left out has
     * an empty default.
     *
     * ```
     * export const Fast = annotation(Qualifier);
     * export const Cylinders = annotation<{ value: int; description?: string }>(Qualifier);
     * ```
     *
     * A member that has a default of its own or an annotation needs the class form. The declaration is read by the
     * build, so it has to be the initializer of a constant at the top of a module.
     */
    export function annotation<M extends object = {}>(...stereotypes: Function[]): DeclaredAnnotation<M>;

    /**
     * Declares a Java interface without methods that extends the Java interfaces it is given, where Java names an
     * interface as a class: a validation group, a marker. The constant is the interface where a Java method or an
     * annotation takes a class.
     *
     * ```
     * export const FinalValidation = javaInterface(Default);
     *
     * @NotBlank({ groups: FinalValidation })
     * ```
     *
     * The declaration is read by the build, so it has to be the initializer of a constant at the top of a module.
     */
    export function javaInterface(...extended: Function[]): JavaClass;

    /**
     * The body of a method the framework implements, such as a method of a declarative HTTP client or of a
     * repository. TypeScript takes no decorator on an abstract method, so the method is written with this one call
     * as its body, and the build reads it as abstract:
     *
     * ```
     * @Get("/{title}")
     * find(title: string): Promise<Book | null> { return provided(); }
     * ```
     *
     * A method declared `abstract` under `// @ts-expect-error` is read the same way. If the framework implements
     * nothing for the method, calling it fails.
     */
    export function provided(): never;

    /**
     * An annotation as it is put on a property or on a type: imported from Java or declared with `annotation`, as it
     * is or called with its members.
     */
    export type Annotation = (...args: any[]) => unknown;

    /**
     * Puts annotations on an interface or an alias of an object type that is data, and on its properties. Neither
     * can carry a decorator, so the annotations are named here, in a call the build reads:
     *
     * ```
     * export interface NewBook {
     *     title: string;
     *     pages: int;
     * }
     * annotated<NewBook>({ title: [NotBlank, JsonProperty("book_title")], pages: Min(1) });
     * ```
     *
     * The call has to be a statement at the top of the module that declares the type. It does nothing when it
     * runs.
     */
    export function annotated<T extends object>(properties: { [P in keyof T]?: Annotation | Annotation[] }): void;
    /**
     * Puts annotations on the type itself as well:
     *
     * ```
     * annotated<NewBook>(JsonNaming({ value: SnakeCaseStrategy }), { title: NotBlank });
     * ```
     */
    export function annotated<T extends object>(type: Annotation | Annotation[], properties?: { [P in keyof T]?: Annotation | Annotation[] }): void;

    /**
     * A Standard Schema (standardschema.dev): what the schemas of Zod, Valibot, ArkType and others have in common.
     * It says what it takes and what it answers with, and checks a value.
     */
    export interface StandardSchema<Input = unknown, Output = Input> {
        readonly "~standard": {
            readonly version: 1;
            readonly vendor: string;
            readonly validate: (value: unknown, ...rest: any[]) => StandardSchemaResult<Output> | Promise<StandardSchemaResult<Output>>;
            readonly types?: { readonly input: Input; readonly output: Output } | undefined;
        };
    }

    /** What a Standard Schema answers: the value, or what it found. */
    export type StandardSchemaResult<Output> =
        | { readonly value: Output; readonly issues?: undefined }
        | { readonly issues: ReadonlyArray<{ readonly message: string; readonly path?: ReadonlyArray<PropertyKey | { readonly key: PropertyKey }> | undefined }> };

    /**
     * What `Checked` answers with: the decorator of a parameter. The type argument is what the schema takes, which
     * the build reads to tell Java what a caller sends.
     */
    export type CheckedParameter<Input> = ParameterDecorator & { readonly input?: Input };

    /**
     * Has a schema check what a parameter of a method is given, before the method runs:
     *
     * ```
     * export const Draft = z.object({ title: z.string().min(1), pages: z.number().int().default(1) });
     * export type Draft = z.infer<typeof Draft>;
     *
     * @Post("/")
     * add(@Body @Checked(Draft) draft: Draft): Book { ... }
     * ```
     *
     * Java hands the method the value as it arrived, a body of JSON as plain objects and arrays, and nothing as
     * `undefined`. The schema is given that value, and the method is given what the schema answers, with its
     * defaults and its conversions. Where the schema finds an issue the method does not run: a
     * `SchemaValidationException` of `java:io.micronaut.context.typescript` is thrown, which an HTTP server answers
     * with the status 400 and the issues. A schema that answers with a promise needs a method that is `async`.
     *
     * The declared type of the parameter is that of what the schema answers. The compiler does not compare the two.
     */
    export function Checked<Input, Output>(schema: StandardSchema<Input, Output>): CheckedParameter<Input>;

    /** A level of a logger, the most severe first. */
    export type LogLevel = "error" | "warn" | "info" | "debug" | "trace";

    /**
     * The fields of a line of a log: each is a key and a value of the logging event, beside its message. A number,
     * a string, a boolean and a date are written as they are, an array as a list and an object as a map.
     */
    export type LogFields = Readonly<Record<string, unknown>>;

    /**
     * A logger with a name, as a class of Java has one, which logs with the logging system of the application:
     *
     * ```
     * const log = new Logger("shop.orders");
     *
     * log.info("Order placed", { order: order.id, total: order.total });
     * log.error("Payment refused", { order: order.id }, error);
     * ```
     *
     * The name is what a level is set by, as `logger.levels.shop: DEBUG` in the configuration sets it for every
     * logger whose name starts with `shop.`. The fields are no part of the message: an encoder that writes JSON
     * writes each as a property, and a pattern of Logback writes them with `%kvp`. A message that is a function is
     * called only if the level is on.
     *
     * `console` logs too, with a logger named after the module that calls it, and formats its arguments into the
     * message.
     */
    export class Logger {
        /**
         * @param name The name of the logger, with a dot between its parts
         * @param fields Fields that every line of this logger has
         */
        constructor(name: string, fields?: LogFields);
        readonly name: string;
        /** The fields every line of this logger has. */
        readonly fields: LogFields;
        /** A logger of the same name whose lines have these fields too. */
        with(fields: LogFields): Logger;
        isEnabled(level: LogLevel): boolean;
        /** Logs a line with fields, and the error it is about. */
        error(message: string | (() => string), fields?: LogFields | null, error?: unknown): void;
        /** Logs a line about an error of JavaScript or an exception of Java. */
        error(message: string | (() => string), error: Error | JavaThrowable): void;
        warn(message: string | (() => string), fields?: LogFields | null, error?: unknown): void;
        warn(message: string | (() => string), error: Error | JavaThrowable): void;
        info(message: string | (() => string), fields?: LogFields | null, error?: unknown): void;
        info(message: string | (() => string), error: Error | JavaThrowable): void;
        debug(message: string | (() => string), fields?: LogFields | null, error?: unknown): void;
        debug(message: string | (() => string), error: Error | JavaThrowable): void;
        trace(message: string | (() => string), fields?: LogFields | null, error?: unknown): void;
        trace(message: string | (() => string), error: Error | JavaThrowable): void;
    }
}
