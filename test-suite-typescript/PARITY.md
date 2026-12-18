# TypeScript parity inventory: examples and the guide

The examples of the guide in each language's test suite, and the guide's snippets, with what TypeScript has of them.
Generated from the checkout; the study of the TypeScript support holds the plan this file belongs to.
Keep it current: an entry changes in the commit that ports or settles it.

## Packages of examples below io.micronaut.docs

| Package | Java | Groovy | Kotlin | Python | TypeScript | In the guide | Answer | Note |
| --- | ---: | ---: | ---: | ---: | ---: | --- | --- | --- |
| `io/micronaut/docs/annotation` | 5 | 5 | 5 | 5 | 5 | yes | covered | Declarative client and its controller. PetOperations is an abstract class where Java has an interface: an interface of TypeScript takes no decorator. |
| `io/micronaut/docs/annotation/headers` | 3 | 3 | 3 | 3 | 3 | yes | covered | Headers of a declarative client, by annotation. |
| `io/micronaut/docs/annotation/nested` | 0 | 0 | 0 | 3 | 0 | no | not-applicable | Python nested-types page example (nested Java annotation types); Python-specific. |
| `io/micronaut/docs/annotation/requestattributes` | 5 | 5 | 5 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; client @RequestAttribute example, feature itself probably works. |
| `io/micronaut/docs/annotation/retry` | 2 | 2 | 2 | 3 | 3 | yes | covered | Declarative client with @Retryable and its fallback. @Retryable is called, as @Retryable(): bare on a class it does not compile (BL125). |
| `io/micronaut/docs/aop/advice` | 2 | 2 | 2 | 3 | 3 | no | covered | A test of the two factories, as Python has it. |
| `io/micronaut/docs/aop/advice/method` | 1 | 1 | 1 | 1 | 1 | yes | covered | Advice on a method of a factory, which runs around the methods of what it makes. |
| `io/micronaut/docs/aop/advice/type` | 1 | 1 | 1 | 1 | 1 | yes | covered | Advice on a factory, which applies to what it makes. |
| `io/micronaut/docs/aop/around` | 4 | 4 | 6 | 4 | 4 | yes | covered | Around advice with an interceptor written in TypeScript, which runs whoever calls the method. |
| `io/micronaut/docs/aop/around_reactive` | 5 | 0 | 5 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java/Kotlin reactive interceptor test. |
| `io/micronaut/docs/aop/binding` | 5 | 5 | 4 | 5 | 5 | yes | covered | A repeatable annotation with its container, declared in TypeScript, and an interceptor that records what it saw, with @OneObject. The test starts its context, as in Java. |
| `io/micronaut/docs/aop/introduction` | 4 | 4 | 4 | 4 | 4 | yes | covered | Introduction advice: an abstract class whose methods the framework implements. |
| `io/micronaut/docs/aop/introduction/generics` | 6 | 0 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java-only regression test. |
| `io/micronaut/docs/aop/lifecycle` | 5 | 5 | 5 | 5 | 0 | yes | unsupported | Advice around a constructor and the lifecycle methods: the bean has no event loops while Micronaut runs that advice, so a TypeScript interceptor cannot call the bean there. A line of the limitations in the guide (accepted, BL128). |
| `io/micronaut/docs/aop/lifecycle/pertarget` | 4 | 4 | 4 | 0 | 4 | yes | covered | A @Prototype interceptor per target that counts its calls, with @OneObject: each target counts for itself, and a refresh starts again. |
| `io/micronaut/docs/aop/lifecycle/pertarget/labelled` | 5 | 5 | 5 | 5 | 5 | yes | covered | An interceptor for each target that is given its label when it is created. |
| `io/micronaut/docs/aop/retry` | 11 | 11 | 11 | 11 | 11 | yes | covered | Retries and circuit breakers, by annotation and by the programmatic API, its reactive form included since 18 Nov 2026. Counters of attempts are local to a call where Java keeps them in fields, and two services are async so that a retry does not sleep on the event loop. |
| `io/micronaut/docs/aop/scheduled` | 3 | 2 | 2 | 2 | 2 | yes | covered | Scheduled methods and the injected task scheduler. No test of their own, as in Java; TriedSpec runs a schedule. |
| `io/micronaut/docs/aop/validation` | 3 | 0 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java-only validation test. |
| `io/micronaut/docs/asyncio` | 0 | 0 | 0 | 16 | 0 | yes | not-applicable | Python asyncio page; TS counterpart is tsAsync, shown with example/ticker.ts. |
| `io/micronaut/docs/asyncio/streaming` | 0 | 0 | 0 | 5 | 0 | yes | not-applicable | Python-native streaming adapters; TS uses async generators (tsAsync). |
| `io/micronaut/docs/basics` | 6 | 6 | 6 | 6 | 6 | yes | covered | The low-level client: retrieve and exchange, bodies as a string, a map and data, POST. A call is awaited where Java blocks. A Java Map is made with Collections.singletonMap: a parameter of that type takes neither an object literal nor a Map (BL126). |
| `io/micronaut/docs/callables` | 0 | 0 | 0 | 1 | 0 | no | not-applicable | Python callables as Java functional interfaces; Python-specific test. |
| `io/micronaut/docs/client` | 2 | 2 | 1 | 1 | 1 | yes | covered | The client filter for a third-party API. The service is async and returns the response where Java returns a Flux, and the test injects the service. MultiClientSpec, which the guide does not show, tests the configuration of several clients alone, as its Java test does. |
| `io/micronaut/docs/client/filter` | 6 | 5 | 5 | 5 | 4 | yes | partial | The filter matched by an annotation, declared with annotation(FilterMatcher). GoogleAuthFilter is not written: a client filter that awaits has its failure dropped, and the request goes on (BL126). |
| `io/micronaut/docs/client/resolver` | 2 | 2 | 2 | 2 | 2 | yes | covered | The factory of the resolver group and the configuration that names it. Nothing calls either, as in Java. |
| `io/micronaut/docs/client/ssl` | 1 | 1 | 1 | 1 | 1 | yes | covered | A hostname verifier, given as a function. The test awaits retrieve of a client that is created, and not injected: the build marks the await of a publisher of one result (BL116). |
| `io/micronaut/docs/client/upload` | 1 | 1 | 1 | 1 | 1 | yes | covered | Multipart uploads. The controller of the test takes a CompletedFileUpload, since a signature has no type for byte[]. |
| `io/micronaut/docs/client/versioning` | 1 | 1 | 1 | 1 | 2 | yes | covered | Client-side API versioning with @Version. |
| `io/micronaut/docs/config/builder` | 8 | 8 | 8 | 8 | 8 | yes | covered | @ConfigurationBuilder: the builders are data classes, whose with-methods Micronaut calls on the Java copy and whose assignments are read back. The fields start as new EngineImplBuilder() where Java calls EngineImpl.builder(), and the spark plug is a field where Java has a setter. The test starts its context, as in Java. |
| `io/micronaut/docs/config/converters` | 3 | 3 | 3 | 3 | 3 | yes | covered | A type converter from a map to a date. The test asks the context for the property, since it cannot start a context with a map as a value. |
| `io/micronaut/docs/config/env` | 11 | 11 | 11 | 10 | 11 | yes | covered | @EachProperty and @EachBean, the rate limits in order. One test of environment-variable keys starts a context. |
| `io/micronaut/docs/config/immutable` | 6 | 4 | 6 | 5 | 6 | yes | covered | Configuration through the constructor, as a record has it, with validation. |
| `io/micronaut/docs/config/importer` | 2 | 2 | 2 | 2 | 2 | yes | covered | A property source importer written as a plain class; its test calls it directly, as Java does. It implements the two overloads of newImportDeclaration with TypeScript overload signatures. |
| `io/micronaut/docs/config/itfce` | 4 | 4 | 4 | 1 | 4 | yes | covered | Configuration as an interface: an abstract class with @ConfigurationProperties and provided getters, which the build writes as a Java interface. CrankShaft is top level with the whole prefix where Java nests it. The tests start their contexts, as in Java. |
| `io/micronaut/docs/config/mapFormat` | 5 | 5 | 5 | 5 | 5 | yes | covered | @MapFormat on a map with numeric keys. |
| `io/micronaut/docs/config/properties` | 5 | 5 | 8 | 5 | 5 | yes | covered | A class the configuration is bound to, with a nested configuration taken through the constructor. |
| `io/micronaut/docs/config/property` | 2 | 2 | 2 | 1 | 2 | yes | covered | @Property on a field and on the parameter of an injected method. |
| `io/micronaut/docs/config/validation` | 0 | 0 | 0 | 1 | 1 | no | covered | Configuration properties validated as the context starts. |
| `io/micronaut/docs/config/value` | 4 | 4 | 4 | 1 | 4 | yes | covered | @Value on fields; one test class for each set of properties. |
| `io/micronaut/docs/context` | 1 | 1 | 1 | 1 | 0 | yes | unsupported | A main method that configures the application before it starts: the entry point of an application is the main class of the run time (TypeScriptApplication), or Java. WITHOUT-TYPESCRIPT.txt has the reason. |
| `io/micronaut/docs/context/annotation/primary` | 5 | 5 | 5 | 5 | 5 | yes | covered | @Primary selection among beans; proven in BeanDefinitionSpec. |
| `io/micronaut/docs/context/env` | 3 | 3 | 3 | 3 | 2 | yes | partial | Environments and properties, and disabling the deduction of environments in a context the test starts. The loading strategies are configured where an application is started, which is the main class of the run time or Java: they stay out. |
| `io/micronaut/docs/context/events` | 2 | 2 | 2 | 2 | 2 | yes | covered | The event and the bean that publishes it. The listeners count what they are given and are left out (BL111). |
| `io/micronaut/docs/context/events/application` | 2 | 2 | 2 | 2 | 2 | yes | covered | A listener that counts the events, with @OneObject. The event is an object of a plain class, created on the loop that publishes it and read on the loop of the listener. |
| `io/micronaut/docs/context/events/async` | 2 | 2 | 2 | 2 | 2 | yes | covered | An asynchronous listener that counts, with @OneObject. |
| `io/micronaut/docs/context/events/listener` | 2 | 2 | 2 | 1 | 2 | yes | covered | An ApplicationEventListener that counts, with @OneObject. |
| `io/micronaut/docs/core/beans` | 0 | 0 | 4 | 0 | 0 | yes | not-applicable | Kotlin data classes and inline value classes; Kotlin-only. |
| `io/micronaut/docs/data` | 0 | 0 | 0 | 8 | 0 | no | unsupported | Repositories of Micronaut Data: core adds no dependency on a module that is built on core, so the tests belong in Micronaut Data. |
| `io/micronaut/docs/datavalidation/groups` | 4 | 4 | 4 | 4 | 4 | yes | covered | Validation groups: FinalValidation is declared with javaInterface(Default) (D35), which the build writes as a Java interface. |
| `io/micronaut/docs/datavalidation/params` | 2 | 2 | 2 | 2 | 2 | yes | covered | Validation of the parameters of a controller method. |
| `io/micronaut/docs/datavalidation/pogo` | 3 | 3 | 3 | 3 | 3 | yes | covered | Validation of a body that is a class. |
| `io/micronaut/docs/devmode/tck` | 3 | 3 | 3 | 0 | 0 | yes | unsupported | Python skipped: dev-tck harness compiles Java sources with javac; holds for TypeScript too. |
| `io/micronaut/docs/devmode/watch` | 14 | 14 | 14 | 14 | 14 | yes | covered | The watch API in TypeScript: the route table, the registries, the lookup and the cache are @OneObject, and Codec and Serializer are abstract classes, since an interface is no value for definitions(Codec). A field and a method cannot share a name, so the accessors are getCodecs() and the like, and collections are those of JavaScript. The test shares one context and changes the configuration through ConfigurationRefresher, since notifyConfigurationChange is internal; a function for RuntimeBeanDefinition.builder finds two overloads (BL100), so it is given a class. |
| `io/micronaut/docs/events/factory` | 6 | 6 | 6 | 3 | 6 | yes | covered | A listener configures the factory before it is created: what it calls is made on the object of every loop. |
| `io/micronaut/docs/expressions` | 8 | 4 | 4 | 5 | 6 | yes | covered | The evaluation context registered by a Java registrar in the main source set of the suite, an annotation with contexts on the annotation and its member, and the job that counts its runs, with @OneObject. The condition of the job calls isPaused() where Java reads the property paused (BL128). |
| `io/micronaut/docs/factories` | 7 | 7 | 7 | 7 | 7 | yes | covered | The factory, its vehicle and the mock. What a factory makes has an object on every loop (D32). The mock is a bean field of the test, an object of a class where Java writes a lambda, and @Replaces(Engine) names the interface, which a decorator of a Java annotation may do. |
| `io/micronaut/docs/factories/nullable` | 4 | 4 | 4 | 4 | 4 | yes | covered | A factory for each configuration, with a class where Java returns a lambda (BL120). |
| `io/micronaut/docs/factories/primitive` | 3 | 3 | 3 | 3 | 3 | yes | covered | Beans from the fields of a factory, read from the object each loop has. |
| `io/micronaut/docs/function/client/aws` | 10 | 0 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java-only function client test. |
| `io/micronaut/docs/hibernate` | 0 | 0 | 0 | 7 | 0 | no | unsupported | JPA entities: Hibernate reads annotations of the class, and the Java type of a TypeScript class carries none. The tests belong in Micronaut SQL. |
| `io/micronaut/docs/http/client/bind` | 1 | 1 | 1 | 1 | 1 | no | covered | Controller shared by the client binder examples. |
| `io/micronaut/docs/http/client/bind/annotation` | 4 | 4 | 4 | 4 | 4 | yes | covered | A binder for an annotation that TypeScript declares, which is the class the binder returns and, by typeof, the type argument of the interface. |
| `io/micronaut/docs/http/client/bind/method` | 4 | 4 | 4 | 4 | 4 | yes | covered | A binder for an annotation of a client method. The annotation is declared by a class of its members, which carries @Bindable and @AliasFor. |
| `io/micronaut/docs/http/client/bind/type` | 4 | 4 | 4 | 4 | 4 | yes | covered | TypedClientArgumentRequestBinder for a plain class. |
| `io/micronaut/docs/http/client/loadbalance` | 2 | 2 | 2 | 2 | 2 | yes | covered | A load-balancer strategy written in TypeScript, a named prototype that implements LoadBalancerStrategy.Required. The test reads the one instance select gives with for await, where Java blocks on the publisher. |
| `io/micronaut/docs/http/client/proxy` | 3 | 1 | 1 | 1 | 2 | yes | covered | ProxyFilter as an async generator, since Publishers is internal and not declared. Its test ports part of the Groovy ProxyRequestSpec: Java has none. |
| `io/micronaut/docs/http/client/raw` | 2 | 1 | 1 | 1 | 2 | yes | covered | RawRetry with async and await where Java composes stages. The test injects the ByteBufferFactory, since ByteArrayBufferFactory is internal. |
| `io/micronaut/docs/http/server/bind` | 1 | 1 | 1 | 1 | 1 | no | covered | Test shared by the server argument binder examples; it asks the typed binder and the annotated one. |
| `io/micronaut/docs/http/server/bind/annotation` | 3 | 3 | 3 | 3 | 3 | yes | covered | AnnotatedRequestArgumentBinder for an annotation TypeScript declares with @Bindable. The binder returns BindingResult.converted where Java returns a function (BL100), and reads the cookie with JSON.parse where Java injects the Jackson serializer. |
| `io/micronaut/docs/http/server/bind/type` | 3 | 3 | 3 | 3 | 3 | yes | covered | TypedRequestArgumentBinder. |
| `io/micronaut/docs/http/server/cors` | 2 | 2 | 2 | 2 | 2 | yes | covered | @CrossOrigin on a controller. |
| `io/micronaut/docs/http/server/executeon` | 1 | 1 | 1 | 1 | 2 | yes | covered | A route marked @ExecuteOn runs in a worker context of the executor; a test of its own says that it answers. |
| `io/micronaut/docs/http/server/netty/websocket` | 7 | 7 | 5 | 7 | 7 | yes | covered | The two WebSocket servers and the client, which keeps its session and messages with @OneObject, a client for each connection. The test closes its clients one at a time: the chat server broadcasts synchronously as a client leaves. |
| `io/micronaut/docs/http/server/reactive` | 2 | 2 | 2 | 2 | 3 | yes | covered | Reactive controller with blocking work; TS has Promise and async generators. |
| `io/micronaut/docs/http/server/response/textplain` | 3 | 3 | 3 | 3 | 3 | yes | covered | Plain-text responses for non-String return types. |
| `io/micronaut/docs/http/server/secondary` | 2 | 2 | 2 | 2 | 2 | yes | covered | A second Netty server made by a factory, and its test with a client of that server. |
| `io/micronaut/docs/http/server/stream` | 2 | 2 | 2 | 2 | 2 | yes | covered | A body written from an InputStream and one read as an InputStream in a worker context. Java has no test: the TypeScript one asks both routes. |
| `io/micronaut/docs/httpclientexceptionbody` | 5 | 5 | 5 | 5 | 5 | yes | partial | The body of an error response bound to a data class. The controller replaces the book controller of the suite, outside the tag, since both serve /books. The test of a body that cannot be bound is not written: a class that is only serializable is decoded all the same (BL126). |
| `io/micronaut/docs/i18n` | 2 | 2 | 2 | 2 | 2 | yes | covered | A factory of a ResourceBundleMessageSource, with the bundles of the Java suite. The test asks the injected MessageSource as Java does. |
| `io/micronaut/docs/inject/aliasfor` | 5 | 5 | 5 | 0 | 5 | yes | covered | Python skipped, reason unrecorded. @AliasFor needs an annotation declared by a class; unverified. |
| `io/micronaut/docs/inject/anninheritance` | 4 | 4 | 4 | 0 | 4 | yes | covered | Python skipped, reason unrecorded. @Inherited annotation declared with annotation(); unverified. |
| `io/micronaut/docs/inject/generated` | 4 | 0 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java-only test of generated definitions. |
| `io/micronaut/docs/inject/generics` | 8 | 8 | 8 | 8 | 8 | yes | covered | Injection by generic type arguments; proven in BeanDefinitionSpec. |
| `io/micronaut/docs/inject/intro` | 4 | 4 | 4 | 4 | 4 | yes | covered | Engine/Vehicle introduction to injection; analogue example/greeter.ts. |
| `io/micronaut/docs/inject/qualifiers/any` | 0 | 0 | 0 | 2 | 0 | no | covered | A second copy of the example in qualifiers/any, which is ported. |
| `io/micronaut/docs/inject/qualifiers/named` | 5 | 5 | 5 | 5 | 5 | yes | covered | @Named qualifier; proven in BeanDefinitionSpec. |
| `io/micronaut/docs/inject/retainable` | 5 | 5 | 5 | 5 | 5 | yes | covered | Annotation metadata examples (Limit, MaxLength, MinLength) declared with annotation(). |
| `io/micronaut/docs/inject/scope` | 1 | 1 | 1 | 2 | 1 | yes | covered | A refreshable bean, which a class holds as an object that follows the bean. |
| `io/micronaut/docs/inject/tracer` | 4 | 4 | 4 | 0 | 0 | yes | not-applicable | The tracer and its provider stay Java (D38, decided 20 November 2026): Micronaut calls a tracer on every thread that creates a bean and waits for it, a parallel stream among them, while a TypeScript object answers only on its event loop, which a test that starts the context holds in Java; the service loader creates the provider before there is any event loop. The guide has a note for TypeScript. |
| `io/micronaut/docs/inject/typed` | 3 | 3 | 3 | 3 | 3 | yes | covered | @Bean(typed=...) limiting exposed types; proven in BeanDefinitionSpec. |
| `io/micronaut/docs/injectionpoint` | 8 | 8 | 8 | 7 | 8 | yes | covered | Factory reading InjectionPoint annotation metadata. |
| `io/micronaut/docs/ioc/beans` | 12 | 11 | 11 | 8 | 12 | yes | partial | Person, User, Shipment, Vehicle, Delivery, Business, Catalog, Greeter and the introspection spec. Several constructors are overload signatures of the constructor, the one with every parameter being @Creator (D37); Delivery describes every constructor where Java puts @Executable on one. Read through the property, since a static method hands out the Java bean (BL115). |
| `io/micronaut/docs/ioc/builders` | 2 | 2 | 2 | 0 | 2 | yes | covered | The builder is a class of its own, named by the decorator before its declaration; the introspection creates it on the loop of the test, which holds it. The test compares the properties where Java compares with equals. |
| `io/micronaut/docs/ioc/hierarchy` | 3 | 3 | 3 | 3 | 3 | yes | covered | @TypeHierarchyImport and TypeHierarchies lookup. |
| `io/micronaut/docs/ioc/injection/ctor` | 1 | 1 | 1 | 2 | 2 | yes | covered | One constructor, which Micronaut injects, and a static method for the other way to create the vehicle, as the Python port has it (D37); @Creator on a static method of the engine. |
| `io/micronaut/docs/ioc/injection/field` | 1 | 1 | 1 | 2 | 2 | yes | covered | Field injection; a test of its own. |
| `io/micronaut/docs/ioc/injection/method` | 1 | 1 | 1 | 2 | 2 | yes | covered | Method injection; a test of its own. |
| `io/micronaut/docs/ioc/injection/nullable` | 2 | 1 | 1 | 2 | 2 | yes | covered | Nullable injection; TS writes T \| null. |
| `io/micronaut/docs/ioc/injection/optional` | 2 | 1 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java/Groovy Optional and @Autowired(required=false) test. |
| `io/micronaut/docs/ioc/injection/qualifiers` | 0 | 0 | 0 | 1 | 0 | no | not-applicable | A helper bean of the Python examples, with no example of its own. |
| `io/micronaut/docs/ioc/introspection` | 9 | 9 | 9 | 2 | 5 | yes | partial | Book and User with Introspected.Property, and Person with @AccessorsStyle: the properties of a data class are the public fields, so the style changes nothing, as in Python. The Transient tests need javax.persistence. |
| `io/micronaut/docs/ioc/introspection/pck` | 1 | 1 | 0 | 0 | 0 | no | not-applicable | Classes introspected through package-info; TypeScript has no package-info. |
| `io/micronaut/docs/ioc/introspection/pck/foobar` | 3 | 3 | 0 | 0 | 0 | yes | not-applicable | package-info @Introspected; TypeScript has no package-info. Python skipped it too. |
| `io/micronaut/docs/ioc/mappers` | 14 | 11 | 11 | 11 | 12 | yes | partial | All mappers, with Mapper.Mapping, a merge strategy and a conflict strategy. The mappers are injected into the test (BL115). |
| `io/micronaut/docs/ioc/scopes` | 2 | 2 | 2 | 4 | 2 | yes | covered | Custom meta-scope annotation (@Driver) declared with annotation(). |
| `io/micronaut/docs/ioc/validation` | 3 | 3 | 3 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; feature covered by datavalidation packages. |
| `io/micronaut/docs/ioc/validation/ast` | 1 | 0 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Groovy compile-time validation test. |
| `io/micronaut/docs/ioc/validation/custom` | 6 | 6 | 6 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; custom ConstraintValidator, documented in micronaut-validation. |
| `io/micronaut/docs/ioc/validation/pojo` | 2 | 2 | 2 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; documented in micronaut-validation. |
| `io/micronaut/docs/ioc/visitor` | 2 | 0 | 0 | 0 | 0 | no | not-applicable | User-written TypeElementVisitor (annotation processor); JVM compiler extension, Java-only. |
| `io/micronaut/docs/javabases` | 0 | 0 | 0 | 5 | 0 | yes | not-applicable | Python page on extending Java classes; TS counterpart exists as docs/extending.ts. |
| `io/micronaut/docs/javainterfaces` | 0 | 0 | 0 | 2 | 0 | yes | not-applicable | Python page on Java interfaces; TS counterpart exists as docs/interfaces.ts. |
| `io/micronaut/docs/jsonpatch` | 2 | 0 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java-only JSON Patch tests. |
| `io/micronaut/docs/lifecycle` | 13 | 13 | 13 | 14 | 12 | yes | partial | PostConstruct and what runs before destruction, for which the test has the context destroy the beans (BL123). The shutdown order with @OneObject beans, which construct their object as Micronaut creates them, recorded in a Java list every loop shares. |
| `io/micronaut/docs/netty` | 5 | 2 | 2 | 2 | 3 | yes | covered | The customizers of the server and the client pipeline, which the guide shows, and a test that both log an exchange. The customizer is a class of the module, since TypeScript has no inner class, and implements Required, which leaves out the default methods. |
| `io/micronaut/docs/placeholders` | 0 | 0 | 0 | 3 | 0 | yes | not-applicable | Python placeholder method bodies; TS counterpart is provided(), shown in docs/clients.ts. |
| `io/micronaut/docs/pool` | 0 | 0 | 0 | 1 | 0 | no | not-applicable | Python context pool endpoint; TS has one context per event loop, no pool. |
| `io/micronaut/docs/propagation` | 7 | 3 | 2 | 2 | 2 | yes | partial | MdcService and its test, the class the guide shows. It calls propagateCall where Java calls propagate, since a function given to propagate goes to the overload that takes a Runnable (BL100), and names its type argument, which the compiler does not infer from Callable<V> or a function. The MDC filters and their tests are not in the guide and are not ported. |
| `io/micronaut/docs/propagation/reactor` | 2 | 2 | 2 | 2 | 0 | yes | unsupported | Reactor's operators are not declared to TypeScript: a Mono that Java returns is a JavaSinglePublisher there, with no contextWrite. A controller written in TypeScript returns a promise or an async generator and carries a context with PropagatedContext. |
| `io/micronaut/docs/qualifiers/annotation` | 6 | 6 | 6 | 6 | 6 | yes | covered | Qualifier annotation; annotation(Qualifier) proven, analogue Featured in example/shop.ts. |
| `io/micronaut/docs/qualifiers/annotationmember` | 6 | 6 | 6 | 6 | 6 | yes | covered | Qualifier with members and @NonBinding; proven in BeanDefinitionSpec. |
| `io/micronaut/docs/qualifiers/any` | 2 | 2 | 2 | 2 | 2 | yes | covered | @Any injection with BeanProvider. |
| `io/micronaut/docs/qualifiers/replaces/defaultimpl` | 4 | 4 | 4 | 3 | 4 | yes | covered | DefaultImplementation names the class that extends the annotated one; the build leaves the decorators of Java annotations out of the JavaScript, so the modules do not import each other. An abstract class where Java has an interface. |
| `io/micronaut/docs/reactor` | 0 | 0 | 2 | 0 | 0 | yes | not-applicable | Kotlin coroutine Reactor context propagation; Kotlin-only. |
| `io/micronaut/docs/reflection` | 0 | 0 | 0 | 2 | 0 | yes | not-applicable | Python generated-classes page (reflection data of a generated class); Python-specific. |
| `io/micronaut/docs/replaces` | 8 | 8 | 8 | 7 | 8 | yes | covered | @Replaces for beans and factories; untested in TS specs. |
| `io/micronaut/docs/replaces/qualifiers/annotations` | 2 | 0 | 0 | 0 | 2 | no | covered | Python skipped: no guide snippet; Java-only qualifier annotations for a regression test. |
| `io/micronaut/docs/replaces/qualifiers/annotations/beans` | 6 | 0 | 0 | 0 | 6 | no | covered | Python skipped: no guide snippet; Java-only @Replaces qualifier regression test. |
| `io/micronaut/docs/replaces/qualifiers/named/beans` | 6 | 0 | 0 | 0 | 6 | no | covered | Python skipped: no guide snippet; Java-only @Replaces named regression test. |
| `io/micronaut/docs/requires` | 4 | 4 | 4 | 3 | 4 | yes | covered | JdbcBookService and the annotation RequiresJdbc. |
| `io/micronaut/docs/resources` | 2 | 2 | 2 | 2 | 2 | yes | covered | A bean that reads a classpath resource through the injected ResourceResolver, its result a JavaOptional. The test injects it in a context it does not start, with the test environment. |
| `io/micronaut/docs/respondingnotfound` | 2 | 2 | 1 | 2 | 2 | yes | covered | Returning null or empty for a 404. |
| `io/micronaut/docs/server/asyncbody` | 5 | 5 | 5 | 5 | 6 | yes | covered | A body read asynchronously, a body decoded into a class and a filter that reads a copy of the body; Person is a file of its own. |
| `io/micronaut/docs/server/binding` | 11 | 11 | 11 | 11 | 11 | yes | covered | Request binding: headers, cookies, query values, the request bean and the bookmark command. MovieTicketBean puts the annotations on constructor parameter properties. |
| `io/micronaut/docs/server/body` | 5 | 4 | 4 | 5 | 5 | yes | covered | @Body binding and ByteBody logging filter. |
| `io/micronaut/docs/server/callbacks` | 3 | 3 | 3 | 3 | 3 | yes | covered | What a request is told when it is abandoned and when its response is done, with a functional route. |
| `io/micronaut/docs/server/consumes` | 2 | 2 | 2 | 2 | 2 | yes | covered | @Consumes on controller methods. |
| `io/micronaut/docs/server/defaults` | 0 | 0 | 2 | 0 | 0 | no | not-applicable | Kotlin default parameter values in routes; Kotlin-only package, not in guide. TS defaults untested. |
| `io/micronaut/docs/server/defaults_intercepted` | 0 | 0 | 2 | 0 | 0 | no | not-applicable | Kotlin default parameters on an intercepted controller; Kotlin-only package. |
| `io/micronaut/docs/server/endpoint` | 6 | 6 | 6 | 6 | 6 | yes | covered | Management endpoints with @Read, @Write, @Delete and @Sensitive, each @OneObject since it keeps state. The tests share a context per class where Java starts a server per test: MessageEndpointSpec resets the endpoint before each, and the disabled and not-sensitive cases are classes of their own. A field and a method cannot share a name, so the date is a private field and MessageEndpoint reads with read() where Java has message(). |
| `io/micronaut/docs/server/exception` | 4 | 4 | 4 | 4 | 4 | yes | covered | Custom ExceptionHandler for an exception written in TypeScript. |
| `io/micronaut/docs/server/filters` | 5 | 5 | 5 | 5 | 5 | yes | covered | HttpServerFilter, the trace filter and the response header populator. The populator returns a JavaList: an array is not accepted where Java returns a Collection (BL101). |
| `io/micronaut/docs/server/filters/bodybuffer` | 3 | 3 | 3 | 3 | 3 | yes | covered | Filter that buffers the request body and answers with a promise. |
| `io/micronaut/docs/server/filters/filtermethods` | 3 | 3 | 3 | 3 | 3 | yes | covered | @ServerFilter with @RequestFilter/@ResponseFilter methods. |
| `io/micronaut/docs/server/filters/filtermethods/continuations` | 2 | 2 | 2 | 2 | 2 | yes | covered | The filter waits for the response with a blocking continuation, in a worker context, as the Java filter does. |
| `io/micronaut/docs/server/form` | 5 | 4 | 4 | 3 | 5 | yes | covered | FormController with every form of upload, and PersonController with @OneObject: a test sends requests on every loop that all reach one datastore. |
| `io/micronaut/docs/server/formdata` | 4 | 4 | 4 | 4 | 4 | yes | covered | Form data and multipart, read as a whole, by part and part by part. |
| `io/micronaut/docs/server/functional` | 35 | 34 | 36 | 33 | 33 | yes | partial | Functional routes: 15 of the 17 classes of the guide (Audited, Condition, Validated, Locator, Group and WebSocket since 17 Nov 2026). MainApplication shows a main method, which an application written in TypeScript has none of (BL117). A function stays on the event loop that registered it, whichever executor a filter names. |
| `io/micronaut/docs/server/intro` | 5 | 5 | 5 | 5 | 4 | yes | partial | HelloController, HelloControllerSpec, HelloClient and HelloClientSpec. Application stays out: the entry point is the main class of the run time, or Java. |
| `io/micronaut/docs/server/json` | 3 | 3 | 3 | 3 | 3 | yes | covered | PersonController with @OneObject, and its tests, one of which reads on another loop what a request saved. Error messages are read from the exception where Java reads the body. |
| `io/micronaut/docs/server/pathvariables` | 3 | 3 | 3 | 3 | 3 | no | covered | Path variables, a list variable, and a filter that reads them. |
| `io/micronaut/docs/server/reactive` | 2 | 0 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Java-only Reactor/RxJava controller test. |
| `io/micronaut/docs/server/request` | 2 | 2 | 2 | 2 | 2 | yes | covered | HttpRequest/HttpResponse access in a controller. |
| `io/micronaut/docs/server/request_scope` | 0 | 0 | 4 | 0 | 0 | no | not-applicable | Kotlin-only @RequestScope regression test; not in guide, no Java or Python counterpart. |
| `io/micronaut/docs/server/response` | 6 | 6 | 6 | 6 | 6 | yes | covered | Statuses, content types and the content disposition, inline as well since 17 Nov 2026. |
| `io/micronaut/docs/server/routes` | 4 | 4 | 4 | 2 | 4 | yes | covered | Programmatic routes: IssuesController, and MyRoutes, which extends DefaultRouteBuilder and has one object since D34. The route names Integer.TYPE where Java names Integer, since the controller method takes an int. |
| `io/micronaut/docs/server/routing` | 4 | 4 | 4 | 4 | 4 | yes | covered | Route conditions and backward-compatible routing. |
| `io/micronaut/docs/server/sse` | 3 | 3 | 3 | 5 | 3 | yes | partial | Server-sent events controller; analogue example/ticker.ts with async generators. |
| `io/micronaut/docs/server/suspend` | 0 | 0 | 16 | 0 | 0 | yes | not-applicable | Kotlin coroutine suspend controllers; Kotlin-only. |
| `io/micronaut/docs/server/suspend/multiple` | 0 | 0 | 11 | 0 | 0 | no | not-applicable | Kotlin coroutine suspend controllers; Kotlin-only. |
| `io/micronaut/docs/server/transfer` | 1 | 1 | 1 | 1 | 2 | yes | covered | A download whose body is an async generator where Java has a Flux. Java has no test: the TypeScript one asks the route. |
| `io/micronaut/docs/server/upload` | 5 | 5 | 5 | 5 | 5 | yes | covered | Streaming, whole body, completed upload, which blocks in a worker context, and the upload of bytes. |
| `io/micronaut/docs/server/uris` | 1 | 1 | 1 | 1 | 1 | yes | covered | UriTemplate and UriMatchTemplate. expand is given a Java Map: an object or a Map of TypeScript goes to expand(Object) (BL103). |
| `io/micronaut/docs/server/urisyntax` | 0 | 1 | 0 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; Groovy-only malformed URI test. |
| `io/micronaut/docs/session` | 3 | 3 | 3 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; micronaut-session example documented in that module. |
| `io/micronaut/docs/sourceroots` | 0 | 0 | 0 | 3 | 0 | yes | not-applicable | Python source roots page; TS counterpart is tsModules with OtherSourceSetTest. |
| `io/micronaut/docs/sse` | 5 | 5 | 5 | 5 | 5 | yes | covered | Server-sent events read by a declarative client as events, whose data reads as the object of the class. |
| `io/micronaut/docs/streaming` | 6 | 6 | 9 | 6 | 6 | yes | covered | A stream of JSON read by a declarative client, as an async iterable and awaited. |
| `io/micronaut/docs/taskexecutors` | 2 | 2 | 2 | 2 | 2 | yes | covered | @ExecuteOn(BLOCKING): the route runs in a worker context on a thread of the blocking executor. |
| `io/micronaut/docs/tostring` | 0 | 0 | 0 | 2 | 0 | yes | not-applicable | Python __str__ of a generated class; Python-specific. |
| `io/micronaut/docs/web/router/routematch` | 1 | 1 | 1 | 1 | 1 | yes | covered | RouteMatch lookup test against the router. |
| `io/micronaut/docs/web/router/version` | 4 | 4 | 1 | 2 | 2 | yes | covered | @Version controller routing. |
| `io/micronaut/docs/whatsNew` | 1 | 1 | 1 | 0 | 0 | no | unsupported | Python skipped: no guide snippet; unreferenced JCache factory left over from an old page. |
| `io/micronaut/docs/writable` | 2 | 2 | 1 | 2 | 2 | yes | covered | Writable response from a template controller. |

## Snippets of the guide, by page

References the `snippet::` macro resolves to a source, for each language.

| Page | Snippets | Java | Groovy | Kotlin | Python | TypeScript |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `aop/aroundAdvice.adoc` | 10 | 10 | 10 | 10 | 9 | 10 |
| `aop/interceptorLifecycle.adoc` | 6 | 6 | 6 | 6 | 3 | 6 |
| `aop/introductionAdvice.adoc` | 4 | 4 | 4 | 4 | 4 | 4 |
| `aop/lifecycleAdvice.adoc` | 4 | 4 | 4 | 4 | 4 | 0 |
| `aop/retry.adoc` | 16 | 16 | 16 | 16 | 16 | 16 |
| `aop/scheduling.adoc` | 6 | 6 | 6 | 6 | 6 | 6 |
| `appendix/architecture/aopArch.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `appendix/architecture/httpServerArch.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `appendix/architecture/introspectionArch.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `appendix/architecture/iocArch.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `appendix/breaks.adoc` | 1 | 1 | 1 | 1 | 1 | 0 |
| `cloud/clientSideLoadBalancing.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `config/configurationProperties.adoc` | 9 | 9 | 9 | 9 | 9 | 9 |
| `config/customTypeConverter.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `config/eachBean.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `config/eachProperty.adoc` | 4 | 4 | 4 | 4 | 4 | 4 |
| `config/environments.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `config/environments/disablingEnvironmentDetection.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `config/evaluatedExpressions.adoc` | 3 | 3 | 2 | 2 | 3 | 3 |
| `config/immutableConfig.adoc` | 5 | 5 | 4 | 5 | 5 | 5 |
| `config/propertySource.adoc` | 7 | 7 | 7 | 7 | 7 | 3 |
| `config/valueAnnotation.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `contextPropagation.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `contextPropagation/reactorContextPropagation.adoc` | 1 | 1 | 1 | 1 | 1 | 0 |
| `devMode/devModeWatch.adoc` | 8 | 8 | 8 | 8 | 6 | 6 |
| `httpClient/clientAnnotation.adoc` | 4 | 4 | 4 | 4 | 4 | 4 |
| `httpClient/clientAnnotation/clientAnnotationStreaming.adoc` | 8 | 8 | 8 | 8 | 8 | 8 |
| `httpClient/clientAnnotation/clientFallback.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpClient/clientAnnotation/clientHeaders.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpClient/clientAnnotation/clientParameters.adoc` | 8 | 8 | 8 | 8 | 8 | 8 |
| `httpClient/clientAnnotation/clientRetry.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpClient/clientFilter.adoc` | 6 | 6 | 6 | 6 | 6 | 5 |
| `httpClient/httpClientImplementations/nettyHttpClient.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpClient/lowLevelHttpClient/bindErrors.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpClient/lowLevelHttpClient/clientBasics.adoc` | 9 | 9 | 9 | 9 | 9 | 9 |
| `httpClient/lowLevelHttpClient/clientConfiguration.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpClient/lowLevelHttpClient/clientPostRequests.adoc` | 4 | 4 | 4 | 4 | 4 | 4 |
| `httpClient/lowLevelHttpClient/clientStreaming.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpClient/lowLevelHttpClient/clientUploads.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpClient/proxyClient.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpClient/rawClient.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/apiVersioning.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/asyncRequestBody.adoc` | 5 | 5 | 5 | 5 | 5 | 5 |
| `httpServer/binding.adoc` | 10 | 10 | 10 | 10 | 10 | 10 |
| `httpServer/byteBody/byteBodyExample.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/consumesAnnotation.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/contentDispositionAnnotation.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/customArgumentBinding.adoc` | 6 | 6 | 6 | 6 | 6 | 6 |
| `httpServer/datavalidation.adoc` | 5 | 5 | 5 | 5 | 5 | 5 |
| `httpServer/datavalidation/validationGroups.adoc` | 5 | 5 | 5 | 5 | 5 | 5 |
| `httpServer/errorHandling/exceptionHandler/customExceptionHandler.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `httpServer/errorHandling/globalErrorHandling.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/errorHandling/localErrorHandling.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/filters/filterBodyBuffer.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/filters/filtermethods/continuations.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/filters/filtermethods/filtermethodsexample.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/filters/httpServerFilter/httpServerFilterExample.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/filters/responseHeaderPopulator.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/form/formBinding.adoc` | 7 | 7 | 7 | 7 | 0 | 7 |
| `httpServer/formData.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/formUploads.adoc` | 6 | 6 | 6 | 6 | 6 | 6 |
| `httpServer/functionalRoutes.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/functionalRoutes/functionalRoutesAnnotations.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/functionalRoutes/functionalRoutesBody.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/functionalRoutes/functionalRoutesConditions.adoc` | 6 | 6 | 6 | 6 | 6 | 6 |
| `httpServer/functionalRoutes/functionalRoutesDeclaring.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/functionalRoutes/functionalRoutesErrors.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/functionalRoutes/functionalRoutesFilters.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/functionalRoutes/functionalRoutesForms.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/functionalRoutes/functionalRoutesGroups.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/functionalRoutes/functionalRoutesLimitations.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/functionalRoutes/functionalRoutesLocators.adoc` | 2 | 2 | 2 | 2 | 1 | 2 |
| `httpServer/functionalRoutes/functionalRoutesMain.adoc` | 3 | 3 | 3 | 3 | 3 | 0 |
| `httpServer/functionalRoutes/functionalRoutesRespond.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/functionalRoutes/functionalRoutesStaticResources.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `httpServer/functionalRoutes/functionalRoutesStreaming.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/functionalRoutes/functionalRoutesWebSocket.adoc` | 4 | 4 | 4 | 4 | 4 | 4 |
| `httpServer/jsonBinding/bindingUsingCompletableFuture.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/jsonBinding/bindingUsingPOJOs.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/jsonBinding/bindingUsingReactiveFrameworks.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/plainTextResponses.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/producesAnnotation.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/reactiveServer.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/reactiveServer/bodyAnnotation.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/requestResponse.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `httpServer/routing.adoc` | 9 | 9 | 9 | 9 | 8 | 9 |
| `httpServer/runningServer.adoc` | 2 | 2 | 2 | 2 | 2 | 1 |
| `httpServer/serverConfiguration/cors/annotationBasedCors.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/serverConfiguration/nettyClientPipeline.adoc` | 1 | 1 | 1 | 1 | 1 | 0 |
| `httpServer/serverConfiguration/nettyServerPipeline.adoc` | 1 | 1 | 1 | 1 | 1 | 0 |
| `httpServer/serverConfiguration/secondaryServers.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/serverConfiguration/threadPools/virtualThreads.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/serverEvents.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/serverIO.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `httpServer/sse.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `httpServer/statusAnnotation.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `httpServer/transfers.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/uploads.adoc` | 5 | 5 | 5 | 5 | 5 | 5 |
| `httpServer/websocket/websocketClient.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `httpServer/websocket/websocketServer.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `i18n/bundle.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `ioc/annotationMetadata.adoc` | 8 | 8 | 8 | 8 | 4 | 8 |
| `ioc/beanMappers.adoc` | 8 | 8 | 8 | 8 | 8 | 8 |
| `ioc/beanMappers/beanMappersMerging.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `ioc/beanMappers/beanMappersMerging/beanMappersMergingStrategy.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/beans.adoc` | 4 | 4 | 4 | 4 | 4 | 4 |
| `ioc/conditionalBeans.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `ioc/contextEvents.adoc` | 7 | 7 | 7 | 7 | 7 | 7 |
| `ioc/events.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `ioc/factories.adoc` | 12 | 12 | 12 | 12 | 12 | 12 |
| `ioc/injection/constructorInjection.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/injection/fieldInjection.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/injection/methodInjection.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/injection/nullableInjection.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/introspection/accessKind.adoc` | 1 | 1 | 1 | 0 | 0 | 1 |
| `ioc/introspection/atCreator.adoc` | 2 | 1 | 1 | 1 | 0 | 2 |
| `ioc/introspection/atIntrospected.adoc` | 3 | 3 | 3 | 2 | 2 | 2 |
| `ioc/introspection/beanWrapperApi.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/introspection/introspectedAccessorsStyle.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `ioc/introspection/introspectedAnnotationOnAConfigurationClass.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/introspection/introspectedProperty.adoc` | 3 | 3 | 3 | 3 | 0 | 3 |
| `ioc/introspection/introspectionBuilders.adoc` | 2 | 2 | 2 | 2 | 0 | 2 |
| `ioc/introspection/introspectionConstructors.adoc` | 3 | 3 | 3 | 3 | 1 | 3 |
| `ioc/introspection/introspectionIncludeInjected.adoc` | 1 | 1 | 1 | 1 | 0 | 1 |
| `ioc/introspection/introspectionTypeArguments.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `ioc/introspection/staticAtCreator.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/introspection/typeHierarchyRecords.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `ioc/iocDebugging/beanResolutionTracers.adoc` | 3 | 3 | 3 | 3 | 0 | 0 |
| `ioc/lifecycle.adoc` | 7 | 7 | 7 | 7 | 7 | 7 |
| `ioc/qualifiers.adoc` | 24 | 24 | 24 | 24 | 24 | 24 |
| `ioc/replaces.adoc` | 8 | 8 | 8 | 8 | 8 | 8 |
| `ioc/scopes/metaScopes.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `ioc/scopes/refreshable.adoc` | 2 | 2 | 2 | 2 | 2 | 2 |
| `ioc/typed.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `ioc/types.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `languageSupport/kotlin/kotlinContextPropagation.adoc` | 3 | 0 | 0 | 3 | 0 | 0 |
| `languageSupport/python/asyncAwait.adoc` | 11 | 0 | 0 | 0 | 11 | 0 |
| `languageSupport/python/asyncAwait/asyncioStreaming.adoc` | 5 | 0 | 0 | 0 | 5 | 0 |
| `languageSupport/python/decorators.adoc` | 1 | 0 | 0 | 0 | 1 | 0 |
| `languageSupport/python/extendingJavaClasses.adoc` | 2 | 0 | 0 | 0 | 2 | 0 |
| `languageSupport/python/generatedClasses.adoc` | 2 | 0 | 0 | 0 | 2 | 0 |
| `languageSupport/python/javaInterfaces.adoc` | 2 | 0 | 0 | 0 | 2 | 0 |
| `languageSupport/python/moduleScripts.adoc` | 1 | 0 | 0 | 0 | 1 | 0 |
| `languageSupport/python/moduleScripts/testing.adoc` | 1 | 0 | 0 | 0 | 1 | 0 |
| `languageSupport/python/sourceRoots.adoc` | 1 | 0 | 0 | 0 | 1 | 0 |
| `languageSupport/typescript.adoc` | 1 | 0 | 0 | 0 | 0 | 1 |
| `languageSupport/typescript/tsAsync.adoc` | 5 | 0 | 0 | 0 | 0 | 5 |
| `languageSupport/typescript/tsData.adoc` | 4 | 0 | 0 | 0 | 0 | 4 |
| `languageSupport/typescript/tsDecorators.adoc` | 10 | 0 | 0 | 0 | 0 | 10 |
| `languageSupport/typescript/tsEventLoops.adoc` | 5 | 0 | 0 | 0 | 0 | 5 |
| `languageSupport/typescript/tsExceptions.adoc` | 2 | 0 | 0 | 0 | 0 | 2 |
| `languageSupport/typescript/tsJavaImports.adoc` | 5 | 0 | 0 | 0 | 0 | 5 |
| `languageSupport/typescript/tsJavaInterfaces.adoc` | 6 | 1 | 0 | 0 | 0 | 5 |
| `languageSupport/typescript/tsModules.adoc` | 2 | 0 | 0 | 0 | 0 | 2 |
| `languageSupport/typescript/tsProvided.adoc` | 2 | 0 | 0 | 0 | 0 | 2 |
| `languageSupport/typescript/tsShapes.adoc` | 3 | 0 | 0 | 0 | 0 | 3 |
| `languageSupport/typescript/tsTesting.adoc` | 2 | 0 | 0 | 0 | 0 | 2 |
| `languageSupport/typescript/tsTypes.adoc` | 5 | 0 | 0 | 0 | 0 | 5 |
| `management/buildingEndpoints/endpointAnnotation.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `management/buildingEndpoints/endpointMethod.adoc` | 5 | 5 | 5 | 5 | 5 | 5 |
| `management/buildingEndpoints/endpointSensitivity.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `quickStart/creatingClient.adoc` | 3 | 3 | 3 | 3 | 3 | 3 |
| `quickStart/creatingServer.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |
| `quickStart/ideSetup.adoc` | 1 | 1 | 1 | 1 | 1 | 0 |
| `resources.adoc` | 1 | 1 | 1 | 1 | 1 | 1 |

## Snippet classes and their TypeScript source

Every class the guide names, with the pages that name it.

- `docs.ModulesTest` (Python: -, TypeScript: yes): languageSupport/typescript/tsModules.adoc
- `docs.annotated` (Python: -, TypeScript: yes): languageSupport/typescript/tsShapes.adoc
- `docs.async.filter` (Python: -, TypeScript: yes): languageSupport/typescript/tsAsync.adoc
- `docs.async.later` (Python: -, TypeScript: yes): languageSupport/typescript/tsAsync.adoc
- `docs.async.ticks` (Python: -, TypeScript: yes): languageSupport/typescript/tsAsync.adoc
- `docs.async.upload` (Python: -, TypeScript: yes): languageSupport/typescript/tsAsync.adoc
- `docs.books` (Python: -, TypeScript: yes): languageSupport/typescript/tsData.adoc, languageSupport/typescript/tsEventLoops.adoc, languageSupport/typescript/tsExceptions.adoc, languageSupport/typescript/tsExceptions.adoc, languageSupport/typescript/tsShapes.adoc, languageSupport/typescript/tsTesting.adoc
- `docs.clients` (Python: -, TypeScript: yes): languageSupport/typescript/tsProvided.adoc, languageSupport/typescript/tsProvided.adoc
- `docs.data.engine` (Python: -, TypeScript: yes): languageSupport/typescript/tsData.adoc
- `docs.data.getters.engine` (Python: -, TypeScript: yes): languageSupport/typescript/tsData.adoc
- `docs.data.shop` (Python: -, TypeScript: yes): languageSupport/typescript/tsData.adoc
- `docs.decorators.audits` (Python: -, TypeScript: yes): languageSupport/typescript/tsDecorators.adoc
- `docs.decorators.cylinders` (Python: -, TypeScript: yes): languageSupport/typescript/tsDecorators.adoc
- `docs.decorators.shop` (Python: -, TypeScript: yes): languageSupport/typescript/tsDecorators.adoc
- `docs.eventloops.carts` (Python: -, TypeScript: yes): languageSupport/typescript/tsEventLoops.adoc
- `docs.eventloops.prices` (Python: -, TypeScript: yes): languageSupport/typescript/tsEventLoops.adoc
- `docs.eventloops.routes` (Python: -, TypeScript: yes): languageSupport/typescript/tsEventLoops.adoc
- `docs.eventloops.visits` (Python: -, TypeScript: yes): languageSupport/typescript/tsEventLoops.adoc
- `docs.extending` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaInterfaces.adoc
- `docs.fields` (Python: -, TypeScript: yes): languageSupport/typescript/tsDecorators.adoc
- `docs.implementing.interfaces` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaInterfaces.adoc, languageSupport/typescript/tsJavaInterfaces.adoc, languageSupport/typescript/tsJavaInterfaces.adoc
- `docs.interfaces` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaInterfaces.adoc
- `docs.javaimports.bytes` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaImports.adoc
- `docs.javaimports.classes` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaImports.adoc
- `docs.javaimports.exceptions` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaImports.adoc
- `docs.javaimports.imports` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaImports.adoc
- `docs.javaimports.page` (Python: -, TypeScript: yes): languageSupport/typescript/tsJavaImports.adoc
- `docs.modules` (Python: -, TypeScript: yes): languageSupport/typescript/tsModules.adoc
- `docs.shapes.library` (Python: -, TypeScript: yes): languageSupport/typescript/tsShapes.adoc
- `docs.types.types` (Python: -, TypeScript: yes): languageSupport/typescript/tsTypes.adoc, languageSupport/typescript/tsTypes.adoc, languageSupport/typescript/tsTypes.adoc, languageSupport/typescript/tsTypes.adoc, languageSupport/typescript/tsTypes.adoc
- `example.GreeterTest` (Python: -, TypeScript: yes): languageSupport/typescript/tsTesting.adoc
- `example.ModuleSpec` (Python: yes, TypeScript: no): languageSupport/python/moduleScripts/testing.adoc
- `example.module_routes` (Python: yes, TypeScript: no): languageSupport/python/moduleScripts.adoc
- `example.notices.Notice` (Python: -, TypeScript: -): languageSupport/typescript/tsJavaInterfaces.adoc
- `example.ticker` (Python: -, TypeScript: yes): languageSupport/typescript/tsAsync.adoc
- `io.micronaut.docs.annotation.PetClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation.adoc
- `io.micronaut.docs.annotation.PetController` (Python: yes, TypeScript: yes): httpClient/clientAnnotation.adoc
- `io.micronaut.docs.annotation.PetOperations` (Python: yes, TypeScript: yes): httpClient/clientAnnotation.adoc
- `io.micronaut.docs.annotation.Pet` (Python: yes, TypeScript: yes): httpClient/clientAnnotation.adoc
- `io.micronaut.docs.annotation.headers.PetClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientHeaders.adoc
- `io.micronaut.docs.annotation.retry.PetClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientRetry.adoc
- `io.micronaut.docs.annotation.retry.PetFallback` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientFallback.adoc
- `io.micronaut.docs.aop.advice.method.MyFactory` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.advice.type.MyFactory` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.around.AroundSpec` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.around.NotNullExample` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc, appendix/architecture/aopArch.adoc
- `io.micronaut.docs.aop.around.NotNullInterceptor` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.around.NotNull` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc, appendix/architecture/aopArch.adoc
- `io.micronaut.docs.aop.binding.AuditBindingSpec` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.binding.Audit` (Python: no, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.binding.PaymentAuditInterceptor` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.binding.PaymentService` (Python: yes, TypeScript: yes): aop/aroundAdvice.adoc
- `io.micronaut.docs.aop.introduction.IntroductionSpec` (Python: yes, TypeScript: yes): aop/introductionAdvice.adoc
- `io.micronaut.docs.aop.introduction.StubExample` (Python: yes, TypeScript: yes): aop/introductionAdvice.adoc
- `io.micronaut.docs.aop.introduction.StubIntroduction` (Python: yes, TypeScript: yes): aop/introductionAdvice.adoc
- `io.micronaut.docs.aop.introduction.Stub` (Python: yes, TypeScript: yes): aop/introductionAdvice.adoc
- `io.micronaut.docs.aop.lifecycle.ProductBean` (Python: yes, TypeScript: no): aop/lifecycleAdvice.adoc
- `io.micronaut.docs.aop.lifecycle.ProductInterceptors` (Python: yes, TypeScript: no): aop/lifecycleAdvice.adoc, aop/lifecycleAdvice.adoc
- `io.micronaut.docs.aop.lifecycle.Product` (Python: yes, TypeScript: no): aop/lifecycleAdvice.adoc
- `io.micronaut.docs.aop.lifecycle.pertarget.AuditInterceptorSpec` (Python: no, TypeScript: yes): aop/interceptorLifecycle.adoc
- `io.micronaut.docs.aop.lifecycle.pertarget.AuditInterceptor` (Python: no, TypeScript: yes): aop/interceptorLifecycle.adoc
- `io.micronaut.docs.aop.lifecycle.pertarget.Audited` (Python: no, TypeScript: yes): aop/interceptorLifecycle.adoc
- `io.micronaut.docs.aop.lifecycle.pertarget.labelled.Channel` (Python: yes, TypeScript: yes): aop/interceptorLifecycle.adoc
- `io.micronaut.docs.aop.lifecycle.pertarget.labelled.LabelInterceptorTest` (Python: yes, TypeScript: yes): aop/interceptorLifecycle.adoc
- `io.micronaut.docs.aop.lifecycle.pertarget.labelled.LabelInterceptor` (Python: yes, TypeScript: yes): aop/interceptorLifecycle.adoc
- `io.micronaut.docs.aop.retry.BookService` (Python: yes, TypeScript: yes): aop/retry.adoc, aop/retry.adoc, aop/retry.adoc, aop/retry.adoc, aop/retry.adoc
- `io.micronaut.docs.aop.retry.InventoryClient` (Python: yes, TypeScript: yes): aop/retry.adoc, aop/retry.adoc
- `io.micronaut.docs.aop.retry.InventoryService` (Python: yes, TypeScript: yes): aop/retry.adoc
- `io.micronaut.docs.aop.retry.NamedRetryBookService` (Python: yes, TypeScript: yes): aop/retry.adoc, aop/retry.adoc
- `io.micronaut.docs.aop.retry.PricingService` (Python: yes, TypeScript: yes): aop/retry.adoc
- `io.micronaut.docs.aop.retry.ProgrammaticBookService` (Python: yes, TypeScript: yes): aop/retry.adoc, aop/retry.adoc, aop/retry.adoc, aop/retry.adoc, aop/retry.adoc
- `io.micronaut.docs.aop.scheduled.ScheduledExample` (Python: yes, TypeScript: yes): aop/scheduling.adoc, aop/scheduling.adoc, aop/scheduling.adoc, aop/scheduling.adoc, aop/scheduling.adoc
- `io.micronaut.docs.aop.scheduled.TaskSchedulerInjectExample` (Python: yes, TypeScript: yes): aop/scheduling.adoc
- `io.micronaut.docs.basics.BookControllerSpec` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientPostRequests.adoc, httpClient/lowLevelHttpClient/clientPostRequests.adoc
- `io.micronaut.docs.basics.HelloControllerSpec` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientBasics.adoc, httpClient/lowLevelHttpClient/clientBasics.adoc, httpClient/lowLevelHttpClient/clientBasics.adoc, httpClient/lowLevelHttpClient/clientBasics.adoc, httpClient/lowLevelHttpClient/clientBasics.adoc, httpClient/lowLevelHttpClient/clientBasics.adoc, httpClient/lowLevelHttpClient/clientPostRequests.adoc, httpClient/lowLevelHttpClient/clientPostRequests.adoc
- `io.micronaut.docs.basics.HelloController` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientBasics.adoc, httpClient/lowLevelHttpClient/clientBasics.adoc
- `io.micronaut.docs.basics.Message` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientBasics.adoc
- `io.micronaut.docs.client.ThirdPartyClientFilterSpec` (Python: yes, TypeScript: yes): httpClient/clientFilter.adoc, httpClient/clientFilter.adoc
- `io.micronaut.docs.client.filter.BasicAuthClientFilter` (Python: yes, TypeScript: yes): httpClient/clientFilter.adoc
- `io.micronaut.docs.client.filter.BasicAuthClient` (Python: yes, TypeScript: yes): httpClient/clientFilter.adoc
- `io.micronaut.docs.client.filter.BasicAuth` (Python: yes, TypeScript: yes): httpClient/clientFilter.adoc
- `io.micronaut.docs.client.filter.GoogleAuthFilter` (Python: yes, TypeScript: no): httpClient/clientFilter.adoc
- `io.micronaut.docs.client.resolver.AddressResolverClientConfiguration` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientConfiguration.adoc
- `io.micronaut.docs.client.resolver.CustomAddressResolverGroupFactory` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientConfiguration.adoc
- `io.micronaut.docs.client.ssl.HostnameVerifierSpec` (Python: yes, TypeScript: yes): httpClient/httpClientImplementations/nettyHttpClient.adoc
- `io.micronaut.docs.client.upload.MultipartFileUploadSpec` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientUploads.adoc, httpClient/lowLevelHttpClient/clientUploads.adoc
- `io.micronaut.docs.client.versioning.HelloClient` (Python: yes, TypeScript: yes): httpServer/apiVersioning.adoc
- `io.micronaut.docs.config.builder.EngineConfig` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.builder.EngineFactory` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.builder.VehicleSpec` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.converters.MapToLocalDateConverter` (Python: yes, TypeScript: yes): config/customTypeConverter.adoc
- `io.micronaut.docs.config.converters.MyConfigurationPropertiesSpec` (Python: yes, TypeScript: yes): config/customTypeConverter.adoc
- `io.micronaut.docs.config.converters.MyConfigurationProperties` (Python: yes, TypeScript: yes): config/customTypeConverter.adoc
- `io.micronaut.docs.config.env.DataSourceConfiguration` (Python: yes, TypeScript: yes): config/eachProperty.adoc
- `io.micronaut.docs.config.env.DataSourceFactory` (Python: yes, TypeScript: yes): config/eachBean.adoc
- `io.micronaut.docs.config.env.EachBeanTest` (Python: yes, TypeScript: yes): config/eachBean.adoc
- `io.micronaut.docs.config.env.EachPropertyTest` (Python: yes, TypeScript: yes): config/eachProperty.adoc, config/eachProperty.adoc
- `io.micronaut.docs.config.env.RateLimitsConfiguration` (Python: yes, TypeScript: yes): config/eachProperty.adoc
- `io.micronaut.docs.config.env.RateLimitsFactory` (Python: yes, TypeScript: yes): ioc/types.adoc
- `io.micronaut.docs.config.immutable.EngineConfig` (Python: yes, TypeScript: yes): config/immutableConfig.adoc
- `io.micronaut.docs.config.immutable.Engine` (Python: yes, TypeScript: yes): config/immutableConfig.adoc
- `io.micronaut.docs.config.immutable.ValueAddedTaxConfiguration` (Python: yes, TypeScript: yes): config/immutableConfig.adoc
- `io.micronaut.docs.config.immutable.VehicleSpec` (Python: yes, TypeScript: yes): config/immutableConfig.adoc
- `io.micronaut.docs.config.importer.DemoPropertySourceImporterTest` (Python: yes, TypeScript: yes): config/propertySource.adoc
- `io.micronaut.docs.config.importer.DemoPropertySourceImporter` (Python: yes, TypeScript: yes): config/propertySource.adoc
- `io.micronaut.docs.config.itfce.EngineConfig` (Python: yes, TypeScript: yes): config/immutableConfig.adoc
- `io.micronaut.docs.config.mapFormat.EngineConfig` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.mapFormat.EngineImpl` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.mapFormat.VehicleSpec` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.properties.EngineConfig` (Python: yes, TypeScript: yes): appendix/architecture/iocArch.adoc, config/configurationProperties.adoc
- `io.micronaut.docs.config.properties.EngineImpl` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.properties.VehicleSpec` (Python: yes, TypeScript: yes): config/configurationProperties.adoc
- `io.micronaut.docs.config.property.Engine` (Python: yes, TypeScript: yes): config/valueAnnotation.adoc
- `io.micronaut.docs.config.value.EngineImpl` (Python: yes, TypeScript: yes): config/valueAnnotation.adoc
- `io.micronaut.docs.context.Application` (Python: yes, TypeScript: no): config/propertySource.adoc
- `io.micronaut.docs.context.annotation.primary.Blue` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.context.annotation.primary.ColorPicker` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.context.annotation.primary.Green` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.context.annotation.primary.TestController` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.context.env.ConfigurationLoadStrategySnippet` (Python: yes, TypeScript: no): appendix/breaks.adoc, config/propertySource.adoc, config/propertySource.adoc, config/propertySource.adoc
- `io.micronaut.docs.context.env.DefaultEnvironmentSpec` (Python: yes, TypeScript: yes): config/environments/disablingEnvironmentDetection.adoc
- `io.micronaut.docs.context.env.EnvironmentSpec` (Python: yes, TypeScript: yes): config/environments.adoc, config/propertySource.adoc
- `io.micronaut.docs.context.events.SampleEventEmitterBean` (Python: yes, TypeScript: yes): ioc/contextEvents.adoc
- `io.micronaut.docs.context.events.SampleEvent` (Python: yes, TypeScript: yes): ioc/contextEvents.adoc
- `io.micronaut.docs.context.events.application.SampleEventListenerSpec` (Python: yes, TypeScript: yes): ioc/contextEvents.adoc
- `io.micronaut.docs.context.events.application.SampleEventListener` (Python: yes, TypeScript: yes): ioc/contextEvents.adoc
- `io.micronaut.docs.context.events.async.SampleEventListenerSpec` (Python: yes, TypeScript: yes): ioc/contextEvents.adoc
- `io.micronaut.docs.context.events.async.SampleEventListener` (Python: yes, TypeScript: yes): ioc/contextEvents.adoc
- `io.micronaut.docs.context.events.listener.SampleEventListener` (Python: yes, TypeScript: yes): ioc/contextEvents.adoc
- `io.micronaut.docs.datavalidation.groups.EmailControllerSpec` (Python: yes, TypeScript: yes): httpServer/datavalidation/validationGroups.adoc, httpServer/datavalidation/validationGroups.adoc
- `io.micronaut.docs.datavalidation.groups.EmailController` (Python: yes, TypeScript: yes): httpServer/datavalidation/validationGroups.adoc
- `io.micronaut.docs.datavalidation.groups.Email` (Python: yes, TypeScript: yes): httpServer/datavalidation/validationGroups.adoc
- `io.micronaut.docs.datavalidation.groups.FinalValidation` (Python: -, TypeScript: yes): httpServer/datavalidation/validationGroups.adoc, languageSupport/typescript/tsDecorators.adoc
- `io.micronaut.docs.datavalidation.params.EmailControllerSpec` (Python: yes, TypeScript: yes): httpServer/datavalidation.adoc
- `io.micronaut.docs.datavalidation.params.EmailController` (Python: yes, TypeScript: yes): httpServer/datavalidation.adoc
- `io.micronaut.docs.datavalidation.pogo.EmailControllerSpec` (Python: yes, TypeScript: yes): httpServer/datavalidation.adoc
- `io.micronaut.docs.datavalidation.pogo.EmailController` (Python: yes, TypeScript: yes): httpServer/datavalidation.adoc
- `io.micronaut.docs.datavalidation.pogo.Email` (Python: yes, TypeScript: yes): httpServer/datavalidation.adoc
- `io.micronaut.docs.devmode.tck.GreetingRegistryReloadTest` (Python: no, TypeScript: no): devMode/devModeWatch.adoc, devMode/devModeWatch.adoc
- `io.micronaut.docs.devmode.watch.CodecRegistry` (Python: yes, TypeScript: yes): devMode/devModeWatch.adoc
- `io.micronaut.docs.devmode.watch.ConnectionPoolFactory` (Python: yes, TypeScript: yes): devMode/devModeWatch.adoc
- `io.micronaut.docs.devmode.watch.RouteTable` (Python: yes, TypeScript: yes): devMode/devModeWatch.adoc
- `io.micronaut.docs.devmode.watch.SerializerLookup` (Python: yes, TypeScript: yes): devMode/devModeWatch.adoc
- `io.micronaut.docs.devmode.watch.SerializerRegistry` (Python: yes, TypeScript: yes): devMode/devModeWatch.adoc
- `io.micronaut.docs.devmode.watch.TypeDescriptionCache` (Python: yes, TypeScript: yes): devMode/devModeWatch.adoc
- `io.micronaut.docs.events.factory.EngineFactory` (Python: yes, TypeScript: yes): ioc/events.adoc
- `io.micronaut.docs.events.factory.EngineInitializer` (Python: yes, TypeScript: yes): ioc/events.adoc
- `io.micronaut.docs.events.factory.V8Engine` (Python: yes, TypeScript: yes): ioc/events.adoc
- `io.micronaut.docs.expressions.AnnotationContextExample` (Python: yes, TypeScript: yes): config/evaluatedExpressions.adoc
- `io.micronaut.docs.expressions.ContextConsumer` (Python: yes, TypeScript: yes): config/evaluatedExpressions.adoc
- `io.micronaut.docs.expressions.ExampleJob` (Python: yes, TypeScript: yes): config/evaluatedExpressions.adoc
- `io.micronaut.docs.factories.CrankShaft` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.factories.EngineFactory` (Python: -, TypeScript: yes): ioc/factories.adoc, languageSupport/typescript/tsDecorators.adoc
- `io.micronaut.docs.factories.V8Engine` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.factories.VehicleMockSpec` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.factories.nullable.EngineConfiguration` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.factories.nullable.EngineFactory` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.factories.nullable.Engine` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.factories.primitive.CylinderFactory` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.factories.primitive.V8Engine` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.http.client.bind.annotation.MetadataClientArgumentBinder` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.bind.annotation.MetadataClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.bind.annotation.Metadata` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.bind.method.NameAuthorizationBinder` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.bind.method.NameAuthorization` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.bind.method.NameAuthorizedClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.bind.type.MetadataClientArgumentBinder` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.bind.type.MetadataClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientParameters.adoc
- `io.micronaut.docs.http.client.loadbalance.PrimaryStrategy` (Python: yes, TypeScript: yes): cloud/clientSideLoadBalancing.adoc
- `io.micronaut.docs.http.client.proxy.ProxyFilter` (Python: yes, TypeScript: yes): httpClient/proxyClient.adoc
- `io.micronaut.docs.http.client.raw.RawRetry` (Python: yes, TypeScript: yes): httpClient/rawClient.adoc
- `io.micronaut.docs.http.server.bind.annotation.ShoppingCartController` (Python: yes, TypeScript: yes): httpServer/customArgumentBinding.adoc
- `io.micronaut.docs.http.server.bind.annotation.ShoppingCartRequestArgumentBinder` (Python: yes, TypeScript: yes): httpServer/customArgumentBinding.adoc
- `io.micronaut.docs.http.server.bind.annotation.ShoppingCart` (Python: yes, TypeScript: yes): httpServer/customArgumentBinding.adoc
- `io.micronaut.docs.http.server.bind.type.ShoppingCartController` (Python: yes, TypeScript: yes): httpServer/customArgumentBinding.adoc
- `io.micronaut.docs.http.server.bind.type.ShoppingCartRequestArgumentBinder` (Python: yes, TypeScript: yes): httpServer/customArgumentBinding.adoc
- `io.micronaut.docs.http.server.bind.type.ShoppingCart` (Python: yes, TypeScript: yes): httpServer/customArgumentBinding.adoc
- `io.micronaut.docs.http.server.cors.CorsController` (Python: yes, TypeScript: yes): httpServer/serverConfiguration/cors/annotationBasedCors.adoc
- `io.micronaut.docs.http.server.executeon.PersonController` (Python: yes, TypeScript: yes): httpServer/reactiveServer.adoc
- `io.micronaut.docs.http.server.netty.websocket.ChatClientWebSocket` (Python: yes, TypeScript: yes): httpServer/websocket/websocketClient.adoc
- `io.micronaut.docs.http.server.netty.websocket.ChatServerWebSocket` (Python: yes, TypeScript: yes): httpServer/websocket/websocketServer.adoc
- `io.micronaut.docs.http.server.netty.websocket.ReactivePojoChatServerWebSocket` (Python: yes, TypeScript: yes): httpServer/websocket/websocketServer.adoc
- `io.micronaut.docs.http.server.reactive.PersonController` (Python: yes, TypeScript: yes): httpServer/reactiveServer.adoc
- `io.micronaut.docs.http.server.response.textplain.TextPlainController` (Python: yes, TypeScript: yes): httpServer/plainTextResponses.adoc
- `io.micronaut.docs.http.server.secondary.SecondaryNettyServer` (Python: yes, TypeScript: yes): httpServer/serverConfiguration/secondaryServers.adoc
- `io.micronaut.docs.http.server.secondary.SecondaryServerTest` (Python: yes, TypeScript: yes): httpServer/serverConfiguration/secondaryServers.adoc
- `io.micronaut.docs.http.server.stream.StreamController` (Python: yes, TypeScript: yes): httpServer/binding.adoc, httpServer/serverIO.adoc
- `io.micronaut.docs.httpclientexceptionbody.BindHttpClientExceptionBodySpec` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/bindErrors.adoc
- `io.micronaut.docs.httpclientexceptionbody.BooksController` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/bindErrors.adoc
- `io.micronaut.docs.i18n.I18nSpec` (Python: yes, TypeScript: yes): i18n/bundle.adoc
- `io.micronaut.docs.i18n.MessageSourceFactory` (Python: yes, TypeScript: yes): i18n/bundle.adoc
- `io.micronaut.docs.inject.aliasfor.ComposedZip` (Python: no, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.anninheritance.BaseSqlRepository` (Python: no, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.anninheritance.BookRepository` (Python: no, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.anninheritance.SqlRepository` (Python: no, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.generics.CylinderProvider` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.generics.Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.generics.V6Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.generics.V6` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.generics.V8Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.generics.V8` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.generics.Vehicle` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.intro.Engine` (Python: yes, TypeScript: yes): ioc/beans.adoc
- `io.micronaut.docs.inject.intro.V8Engine` (Python: yes, TypeScript: yes): ioc/beans.adoc
- `io.micronaut.docs.inject.intro.VehicleSpec` (Python: yes, TypeScript: yes): ioc/beans.adoc
- `io.micronaut.docs.inject.intro.Vehicle` (Python: yes, TypeScript: yes): appendix/architecture/iocArch.adoc, ioc/beans.adoc
- `io.micronaut.docs.inject.qualifiers.named.Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.qualifiers.named.V6Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.qualifiers.named.V8Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc, ioc/typed.adoc
- `io.micronaut.docs.inject.qualifiers.named.Vehicle` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.inject.retainable.CodeValidator` (Python: yes, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.retainable.Limit` (Python: yes, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.retainable.MinLength` (Python: yes, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.retainable.RetainableSpec` (Python: yes, TypeScript: yes): ioc/annotationMetadata.adoc
- `io.micronaut.docs.inject.scope.RefreshEventSpec` (Python: yes, TypeScript: yes): ioc/scopes/refreshable.adoc, ioc/scopes/refreshable.adoc
- `io.micronaut.docs.inject.tracer.TimingTracerProvider` (Python: no, TypeScript: no): ioc/iocDebugging/beanResolutionTracers.adoc
- `io.micronaut.docs.inject.tracer.TimingTracerSpec` (Python: no, TypeScript: no): ioc/iocDebugging/beanResolutionTracers.adoc
- `io.micronaut.docs.inject.tracer.TimingTracer` (Python: no, TypeScript: no): ioc/iocDebugging/beanResolutionTracers.adoc
- `io.micronaut.docs.inject.typed.EngineSpec` (Python: yes, TypeScript: yes): ioc/typed.adoc
- `io.micronaut.docs.inject.typed.V8Engine` (Python: yes, TypeScript: yes): ioc/typed.adoc
- `io.micronaut.docs.injectionpoint.Cylinders` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.injectionpoint.EngineFactory` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.injectionpoint.Vehicle` (Python: yes, TypeScript: yes): ioc/factories.adoc
- `io.micronaut.docs.ioc.beans.ArgumentStructureSpec` (Python: yes, TypeScript: yes): ioc/introspection/introspectionTypeArguments.adoc
- `io.micronaut.docs.ioc.beans.Business` (Python: yes, TypeScript: yes): ioc/introspection/staticAtCreator.adoc
- `io.micronaut.docs.ioc.beans.Catalog` (Python: yes, TypeScript: yes): ioc/introspection/introspectionTypeArguments.adoc
- `io.micronaut.docs.ioc.beans.Delivery` (Python: no, TypeScript: yes): ioc/introspection/introspectionConstructors.adoc
- `io.micronaut.docs.ioc.beans.Greeter` (Python: no, TypeScript: yes): ioc/introspection/introspectionIncludeInjected.adoc
- `io.micronaut.docs.ioc.beans.IntrospectionSpec` (Python: yes, TypeScript: yes): appendix/architecture/introspectionArch.adoc, ioc/introspection/atIntrospected.adoc, ioc/introspection/beanWrapperApi.adoc, ioc/introspection/introspectionConstructors.adoc
- `io.micronaut.docs.ioc.beans.PersonConfiguration` (Python: yes, TypeScript: yes): ioc/introspection/introspectedAnnotationOnAConfigurationClass.adoc
- `io.micronaut.docs.ioc.beans.Person` (Python: yes, TypeScript: yes): ioc/introspection/atIntrospected.adoc
- `io.micronaut.docs.ioc.beans.Shipment` (Python: no, TypeScript: yes): ioc/introspection/introspectionConstructors.adoc
- `io.micronaut.docs.ioc.beans.User` (Python: no, TypeScript: yes): ioc/introspection/accessKind.adoc
- `io.micronaut.docs.ioc.beans.Vehicle` (Python: -, TypeScript: yes): ioc/introspection/atCreator.adoc, ioc/introspection/atCreator.adoc, languageSupport/typescript/tsDecorators.adoc
- `io.micronaut.docs.ioc.builders.IntrospectionBuilderSpec` (Python: no, TypeScript: yes): ioc/introspection/introspectionBuilders.adoc
- `io.micronaut.docs.ioc.builders.Person` (Python: no, TypeScript: yes): ioc/introspection/introspectionBuilders.adoc
- `io.micronaut.docs.ioc.hierarchy.Hierarchies` (Python: yes, TypeScript: yes): ioc/introspection/typeHierarchyRecords.adoc
- `io.micronaut.docs.ioc.hierarchy.Payload` (Python: yes, TypeScript: yes): ioc/introspection/typeHierarchyRecords.adoc
- `io.micronaut.docs.ioc.hierarchy.TypeHierarchyTest` (Python: yes, TypeScript: yes): ioc/introspection/typeHierarchyRecords.adoc
- `io.micronaut.docs.ioc.injection.ctor.Vehicle` (Python: -, TypeScript: yes): ioc/injection/constructorInjection.adoc, languageSupport/typescript/tsDecorators.adoc
- `io.micronaut.docs.ioc.injection.field.Vehicle` (Python: yes, TypeScript: yes): ioc/injection/fieldInjection.adoc
- `io.micronaut.docs.ioc.injection.method.Vehicle` (Python: yes, TypeScript: yes): ioc/injection/methodInjection.adoc
- `io.micronaut.docs.ioc.injection.nullable.Vehicle` (Python: yes, TypeScript: yes): ioc/injection/nullableInjection.adoc
- `io.micronaut.docs.ioc.introspection.Book` (Python: no, TypeScript: yes): ioc/introspection/introspectedProperty.adoc
- `io.micronaut.docs.ioc.introspection.IntrospectedPropertyTest` (Python: no, TypeScript: yes): ioc/introspection/introspectedProperty.adoc
- `io.micronaut.docs.ioc.introspection.PersonSpec` (Python: yes, TypeScript: yes): ioc/introspection/introspectedAccessorsStyle.adoc
- `io.micronaut.docs.ioc.introspection.Person` (Python: yes, TypeScript: yes): ioc/introspection/introspectedAccessorsStyle.adoc
- `io.micronaut.docs.ioc.introspection.User` (Python: no, TypeScript: yes): ioc/introspection/introspectedProperty.adoc
- `io.micronaut.docs.ioc.introspection.pck.foobar.package-info` (Python: no, TypeScript: no): ioc/introspection/atIntrospected.adoc
- `io.micronaut.docs.ioc.mappers.AdditionalMappers` (Python: yes, TypeScript: yes): ioc/beanMappers/beanMappersMerging/beanMappersMergingStrategy.adoc
- `io.micronaut.docs.ioc.mappers.ChristmasMappers` (Python: yes, TypeScript: yes): ioc/beanMappers/beanMappersMerging.adoc
- `io.micronaut.docs.ioc.mappers.ChristmasTypes` (Python: yes, TypeScript: yes): ioc/beanMappers/beanMappersMerging.adoc
- `io.micronaut.docs.ioc.mappers.ContactEntity` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc
- `io.micronaut.docs.ioc.mappers.ContactForm` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc
- `io.micronaut.docs.ioc.mappers.ContactMappers` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc
- `io.micronaut.docs.ioc.mappers.MappersSpec` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc, ioc/beanMappers/beanMappersMerging.adoc
- `io.micronaut.docs.ioc.mappers.ProductDTO` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc
- `io.micronaut.docs.ioc.mappers.ProductMappers` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc
- `io.micronaut.docs.ioc.mappers.Product` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc
- `io.micronaut.docs.ioc.mappers.SimpleMapperSpec` (Python: yes, TypeScript: yes): ioc/beanMappers.adoc
- `io.micronaut.docs.ioc.scopes.Driver` (Python: yes, TypeScript: yes): ioc/scopes/metaScopes.adoc
- `io.micronaut.docs.lifecycle.Cache` (Python: yes, TypeScript: yes): ioc/lifecycle.adoc
- `io.micronaut.docs.lifecycle.ConnectionFactory` (Python: yes, TypeScript: yes): ioc/lifecycle.adoc
- `io.micronaut.docs.lifecycle.Connection` (Python: yes, TypeScript: yes): ioc/lifecycle.adoc
- `io.micronaut.docs.lifecycle.MessageConsumer` (Python: yes, TypeScript: yes): ioc/lifecycle.adoc
- `io.micronaut.docs.lifecycle.MessagePublisher` (Python: yes, TypeScript: yes): ioc/lifecycle.adoc
- `io.micronaut.docs.lifecycle.PreDestroyBean` (Python: yes, TypeScript: yes): ioc/lifecycle.adoc
- `io.micronaut.docs.lifecycle.V8Engine` (Python: yes, TypeScript: yes): ioc/lifecycle.adoc
- `io.micronaut.docs.netty.LogbookNettyClientCustomizer` (Python: yes, TypeScript: yes): httpServer/serverConfiguration/nettyClientPipeline.adoc
- `io.micronaut.docs.netty.LogbookNettyServerCustomizer` (Python: yes, TypeScript: yes): httpServer/serverConfiguration/nettyServerPipeline.adoc
- `io.micronaut.docs.propagation.MdcService` (Python: yes, TypeScript: yes): contextPropagation.adoc
- `io.micronaut.docs.propagation.reactor.HelloController` (Python: yes, TypeScript: no): contextPropagation/reactorContextPropagation.adoc
- `io.micronaut.docs.qualifiers.annotation.V8` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.annotation.Vehicle` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.annotationmember.Cylinders` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.annotationmember.V6Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.annotationmember.V8Engine` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.annotationmember.Vehicle` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.any.VehicleSpec` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.any.Vehicle` (Python: yes, TypeScript: yes): ioc/qualifiers.adoc, ioc/qualifiers.adoc
- `io.micronaut.docs.qualifiers.replaces.defaultimpl.CustomResponseStrategy` (Python: yes, TypeScript: yes): ioc/replaces.adoc
- `io.micronaut.docs.qualifiers.replaces.defaultimpl.DefaultResponseStrategy` (Python: -, TypeScript: yes): ioc/replaces.adoc, languageSupport/typescript/tsDecorators.adoc
- `io.micronaut.docs.qualifiers.replaces.defaultimpl.ResponseStrategy` (Python: -, TypeScript: yes): ioc/replaces.adoc, languageSupport/typescript/tsDecorators.adoc
- `io.micronaut.docs.reactor.ReactorContextPropagationSpec` (Python: no, TypeScript: no): languageSupport/kotlin/kotlinContextPropagation.adoc, languageSupport/kotlin/kotlinContextPropagation.adoc, languageSupport/kotlin/kotlinContextPropagation.adoc
- `io.micronaut.docs.replaces.BookFactory` (Python: yes, TypeScript: yes): ioc/replaces.adoc
- `io.micronaut.docs.replaces.CustomBookFactory` (Python: yes, TypeScript: yes): ioc/replaces.adoc
- `io.micronaut.docs.replaces.MockBookService` (Python: yes, TypeScript: yes): ioc/replaces.adoc
- `io.micronaut.docs.replaces.TextBookFactory` (Python: yes, TypeScript: yes): ioc/replaces.adoc
- `io.micronaut.docs.requires.JdbcBookService` (Python: yes, TypeScript: yes): ioc/conditionalBeans.adoc, ioc/replaces.adoc
- `io.micronaut.docs.requires.RequiresJdbc` (Python: yes, TypeScript: yes): ioc/conditionalBeans.adoc
- `io.micronaut.docs.resources.MyResourceLoader` (Python: yes, TypeScript: yes): resources.adoc
- `io.micronaut.docs.respondingnotfound.BooksController` (Python: yes, TypeScript: yes): httpServer/serverIO.adoc
- `io.micronaut.docs.server.asyncbody.MessageController` (Python: yes, TypeScript: yes): httpServer/asyncRequestBody.adoc
- `io.micronaut.docs.server.asyncbody.PeopleController` (Python: yes, TypeScript: yes): httpServer/asyncRequestBody.adoc, httpServer/asyncRequestBody.adoc, httpServer/asyncRequestBody.adoc
- `io.micronaut.docs.server.asyncbody.SpamFilter` (Python: yes, TypeScript: yes): httpServer/asyncRequestBody.adoc
- `io.micronaut.docs.server.binding.BindingController` (Python: yes, TypeScript: yes): httpServer/binding.adoc, httpServer/binding.adoc, httpServer/binding.adoc, httpServer/binding.adoc, httpServer/binding.adoc
- `io.micronaut.docs.server.binding.BookmarkController` (Python: yes, TypeScript: yes): httpServer/binding.adoc
- `io.micronaut.docs.server.binding.MovieTicketBean` (Python: yes, TypeScript: yes): httpServer/binding.adoc
- `io.micronaut.docs.server.binding.MovieTicketController` (Python: yes, TypeScript: yes): httpServer/binding.adoc
- `io.micronaut.docs.server.binding.PointController` (Python: yes, TypeScript: yes): httpServer/binding.adoc
- `io.micronaut.docs.server.body.BodyLogController` (Python: yes, TypeScript: yes): httpServer/byteBody/byteBodyExample.adoc
- `io.micronaut.docs.server.body.BodyLogFilter` (Python: yes, TypeScript: yes): httpServer/byteBody/byteBodyExample.adoc
- `io.micronaut.docs.server.body.MessageController` (Python: yes, TypeScript: yes): httpServer/reactiveServer/bodyAnnotation.adoc, httpServer/reactiveServer/bodyAnnotation.adoc
- `io.micronaut.docs.server.callbacks.ReportRoutes` (Python: yes, TypeScript: yes): httpServer/serverEvents.adoc
- `io.micronaut.docs.server.consumes.ConsumesController` (Python: yes, TypeScript: yes): httpServer/consumesAnnotation.adoc
- `io.micronaut.docs.server.endpoint.AlertsEndpoint` (Python: yes, TypeScript: yes): management/buildingEndpoints/endpointSensitivity.adoc
- `io.micronaut.docs.server.endpoint.CurrentDateEndpoint` (Python: yes, TypeScript: yes): management/buildingEndpoints/endpointAnnotation.adoc, management/buildingEndpoints/endpointMethod.adoc, management/buildingEndpoints/endpointMethod.adoc, management/buildingEndpoints/endpointMethod.adoc
- `io.micronaut.docs.server.endpoint.MessageEndpoint` (Python: yes, TypeScript: yes): management/buildingEndpoints/endpointMethod.adoc, management/buildingEndpoints/endpointMethod.adoc
- `io.micronaut.docs.server.exception.BookController` (Python: yes, TypeScript: yes): httpServer/errorHandling/exceptionHandler/customExceptionHandler.adoc
- `io.micronaut.docs.server.exception.OutOfStockExceptionHandler` (Python: yes, TypeScript: yes): httpServer/errorHandling/exceptionHandler/customExceptionHandler.adoc
- `io.micronaut.docs.server.exception.OutOfStockException` (Python: yes, TypeScript: yes): httpServer/errorHandling/exceptionHandler/customExceptionHandler.adoc
- `io.micronaut.docs.server.filters.SecurityHeaderPopulator` (Python: yes, TypeScript: yes): httpServer/filters/responseHeaderPopulator.adoc
- `io.micronaut.docs.server.filters.TraceFilter` (Python: yes, TypeScript: yes): httpServer/filters/httpServerFilter/httpServerFilterExample.adoc
- `io.micronaut.docs.server.filters.TraceService` (Python: yes, TypeScript: yes): httpServer/filters/httpServerFilter/httpServerFilterExample.adoc
- `io.micronaut.docs.server.filters.bodybuffer.ChecksumController` (Python: yes, TypeScript: yes): httpServer/filters/filterBodyBuffer.adoc
- `io.micronaut.docs.server.filters.bodybuffer.ChecksumFilter` (Python: yes, TypeScript: yes): httpServer/filters/filterBodyBuffer.adoc
- `io.micronaut.docs.server.filters.filtermethods.TraceFilter` (Python: yes, TypeScript: yes): httpServer/filters/filtermethods/filtermethodsexample.adoc
- `io.micronaut.docs.server.filters.filtermethods.TraceService` (Python: yes, TypeScript: yes): httpServer/filters/filtermethods/filtermethodsexample.adoc
- `io.micronaut.docs.server.filters.filtermethods.continuations.TraceFilter` (Python: yes, TypeScript: yes): httpServer/filters/filtermethods/continuations.adoc
- `io.micronaut.docs.server.form.FormController` (Python: no, TypeScript: yes): httpServer/form/formBinding.adoc, httpServer/form/formBinding.adoc, httpServer/form/formBinding.adoc, httpServer/form/formBinding.adoc, httpServer/form/formBinding.adoc, httpServer/form/formBinding.adoc, httpServer/form/formBinding.adoc
- `io.micronaut.docs.server.form.PersonController` (Python: yes, TypeScript: yes): httpServer/formData.adoc, httpServer/formData.adoc
- `io.micronaut.docs.server.formdata.ProfileController` (Python: yes, TypeScript: yes): httpServer/formUploads.adoc, httpServer/formUploads.adoc, httpServer/formUploads.adoc, httpServer/formUploads.adoc
- `io.micronaut.docs.server.formdata.SignupController` (Python: yes, TypeScript: yes): httpServer/formUploads.adoc
- `io.micronaut.docs.server.formdata.TermsFilter` (Python: yes, TypeScript: yes): httpServer/formUploads.adoc
- `io.micronaut.docs.server.functional.AuditedRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesAnnotations.adoc, httpServer/functionalRoutes/functionalRoutesAnnotations.adoc
- `io.micronaut.docs.server.functional.BodyRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesBody.adoc
- `io.micronaut.docs.server.functional.ConditionRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesConditions.adoc, httpServer/functionalRoutes/functionalRoutesConditions.adoc, httpServer/functionalRoutes/functionalRoutesConditions.adoc, httpServer/functionalRoutes/functionalRoutesConditions.adoc, httpServer/functionalRoutes/functionalRoutesConditions.adoc, httpServer/functionalRoutes/functionalRoutesConditions.adoc
- `io.micronaut.docs.server.functional.ErrorRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesErrors.adoc
- `io.micronaut.docs.server.functional.FormLocatorRoutes` (Python: no, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesLocators.adoc
- `io.micronaut.docs.server.functional.FormRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesForms.adoc
- `io.micronaut.docs.server.functional.GroupRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesFilters.adoc, httpServer/functionalRoutes/functionalRoutesFilters.adoc, httpServer/functionalRoutes/functionalRoutesGroups.adoc, httpServer/functionalRoutes/functionalRoutesGroups.adoc
- `io.micronaut.docs.server.functional.HelloRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes.adoc
- `io.micronaut.docs.server.functional.ItemRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesDeclaring.adoc
- `io.micronaut.docs.server.functional.LocatorRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesLocators.adoc
- `io.micronaut.docs.server.functional.MainApplication` (Python: yes, TypeScript: no): httpServer/functionalRoutes/functionalRoutesMain.adoc, httpServer/functionalRoutes/functionalRoutesMain.adoc, httpServer/functionalRoutes/functionalRoutesMain.adoc
- `io.micronaut.docs.server.functional.RespondRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesRespond.adoc
- `io.micronaut.docs.server.functional.StaticResourceRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesStaticResources.adoc, httpServer/functionalRoutes/functionalRoutesStaticResources.adoc, httpServer/functionalRoutes/functionalRoutesStaticResources.adoc
- `io.micronaut.docs.server.functional.StreamRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesStreaming.adoc
- `io.micronaut.docs.server.functional.ValidatedRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesLimitations.adoc, httpServer/functionalRoutes/functionalRoutesLimitations.adoc
- `io.micronaut.docs.server.functional.WebSocketRoutes` (Python: yes, TypeScript: yes): httpServer/functionalRoutes/functionalRoutesWebSocket.adoc, httpServer/functionalRoutes/functionalRoutesWebSocket.adoc, httpServer/functionalRoutes/functionalRoutesWebSocket.adoc, httpServer/functionalRoutes/functionalRoutesWebSocket.adoc
- `io.micronaut.docs.server.intro.Application` (Python: yes, TypeScript: no): httpServer/runningServer.adoc, quickStart/ideSetup.adoc
- `io.micronaut.docs.server.intro.HelloClientSpec` (Python: yes, TypeScript: yes): quickStart/creatingClient.adoc
- `io.micronaut.docs.server.intro.HelloClient` (Python: yes, TypeScript: yes): quickStart/creatingClient.adoc
- `io.micronaut.docs.server.intro.HelloControllerSpec` (Python: yes, TypeScript: yes): httpServer/runningServer.adoc, quickStart/creatingClient.adoc
- `io.micronaut.docs.server.intro.HelloController` (Python: yes, TypeScript: yes): appendix/architecture/httpServerArch.adoc, httpServer.adoc, languageSupport/typescript.adoc, quickStart/creatingServer.adoc
- `io.micronaut.docs.server.json.PersonController` (Python: yes, TypeScript: yes): httpServer/errorHandling/globalErrorHandling.adoc, httpServer/errorHandling/globalErrorHandling.adoc, httpServer/errorHandling/localErrorHandling.adoc, httpServer/errorHandling/localErrorHandling.adoc, httpServer/jsonBinding/bindingUsingCompletableFuture.adoc, httpServer/jsonBinding/bindingUsingPOJOs.adoc, httpServer/jsonBinding/bindingUsingReactiveFrameworks.adoc
- `io.micronaut.docs.server.request.MessageController` (Python: yes, TypeScript: yes): httpServer/requestResponse.adoc, httpServer/requestResponse.adoc, httpServer/requestResponse.adoc
- `io.micronaut.docs.server.response.ContentDispositionController` (Python: yes, TypeScript: yes): httpServer/contentDispositionAnnotation.adoc, httpServer/contentDispositionAnnotation.adoc
- `io.micronaut.docs.server.response.ProducesController` (Python: yes, TypeScript: yes): httpServer/producesAnnotation.adoc
- `io.micronaut.docs.server.response.StatusController` (Python: yes, TypeScript: yes): httpServer/statusAnnotation.adoc, httpServer/statusAnnotation.adoc, httpServer/statusAnnotation.adoc
- `io.micronaut.docs.server.routes.IssuesControllerTest` (Python: yes, TypeScript: yes): httpServer/routing.adoc, httpServer/routing.adoc
- `io.micronaut.docs.server.routes.IssuesController` (Python: yes, TypeScript: yes): httpServer/routing.adoc, httpServer/routing.adoc
- `io.micronaut.docs.server.routes.MyRoutes` (Python: no, TypeScript: yes): httpServer/routing.adoc
- `io.micronaut.docs.server.routing.BackwardCompatibleController` (Python: yes, TypeScript: yes): httpServer/routing.adoc
- `io.micronaut.docs.server.routing.RouteConditionController` (Python: yes, TypeScript: yes): httpServer/routing.adoc
- `io.micronaut.docs.server.sse.HeadlineController` (Python: yes, TypeScript: yes): httpServer/sse.adoc
- `io.micronaut.docs.server.sse.Headline` (Python: yes, TypeScript: yes): httpServer/sse.adoc
- `io.micronaut.docs.server.transfer.DownloadController` (Python: yes, TypeScript: yes): httpServer/transfers.adoc
- `io.micronaut.docs.server.upload.BytesUploadController` (Python: yes, TypeScript: yes): httpServer/uploads.adoc
- `io.micronaut.docs.server.upload.CompletedUploadController` (Python: yes, TypeScript: yes): httpServer/uploads.adoc
- `io.micronaut.docs.server.upload.UploadController` (Python: yes, TypeScript: yes): httpServer/uploads.adoc, httpServer/uploads.adoc
- `io.micronaut.docs.server.upload.WholeBodyUploadController` (Python: yes, TypeScript: yes): httpServer/uploads.adoc
- `io.micronaut.docs.server.uris.UriTemplateTest` (Python: yes, TypeScript: yes): httpServer/routing.adoc
- `io.micronaut.docs.sse.AsyncEventStreamSpec` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientAnnotationStreaming.adoc
- `io.micronaut.docs.sse.HeadlineClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientAnnotationStreaming.adoc
- `io.micronaut.docs.sse.HeadlineController` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientAnnotationStreaming.adoc
- `io.micronaut.docs.streaming.AsyncHeadlineClientSpec` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientAnnotationStreaming.adoc, httpClient/clientAnnotation/clientAnnotationStreaming.adoc
- `io.micronaut.docs.streaming.AsyncHeadlineClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientAnnotationStreaming.adoc
- `io.micronaut.docs.streaming.HeadlineClient` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientAnnotationStreaming.adoc
- `io.micronaut.docs.streaming.HeadlineControllerSpec` (Python: yes, TypeScript: yes): httpClient/clientAnnotation/clientAnnotationStreaming.adoc, httpClient/lowLevelHttpClient/clientStreaming.adoc
- `io.micronaut.docs.streaming.HeadlineController` (Python: yes, TypeScript: yes): httpClient/lowLevelHttpClient/clientStreaming.adoc
- `io.micronaut.docs.taskexecutors.HelloWorldController` (Python: yes, TypeScript: yes): httpServer/serverConfiguration/threadPools/virtualThreads.adoc
- `io.micronaut.docs.web.router.routematch.RouteMatchTest` (Python: yes, TypeScript: yes): httpServer/routing.adoc
- `io.micronaut.docs.web.router.version.VersionedController` (Python: yes, TypeScript: yes): httpServer/apiVersioning.adoc
- `io.micronaut.docs.writable.TemplateController` (Python: yes, TypeScript: yes): httpServer/serverIO.adoc
- `micronaut.docs.asyncio.AsyncBackendController` (Python: yes, TypeScript: no): languageSupport/python/asyncAwait.adoc, languageSupport/python/asyncAwait.adoc
- `micronaut.docs.asyncio.AsyncDemoController` (Python: yes, TypeScript: no): languageSupport/python/asyncAwait.adoc, languageSupport/python/asyncAwait.adoc, languageSupport/python/asyncAwait.adoc, languageSupport/python/asyncAwait.adoc, languageSupport/python/asyncAwait.adoc
- `micronaut.docs.asyncio.BackendClient` (Python: yes, TypeScript: no): languageSupport/python/asyncAwait.adoc, languageSupport/python/asyncAwait.adoc
- `micronaut.docs.asyncio.async_routes` (Python: yes, TypeScript: no): languageSupport/python/asyncAwait.adoc, languageSupport/python/asyncAwait.adoc
- `micronaut.docs.asyncio.streaming.StreamController` (Python: yes, TypeScript: no): languageSupport/python/asyncAwait/asyncioStreaming.adoc, languageSupport/python/asyncAwait/asyncioStreaming.adoc, languageSupport/python/asyncAwait/asyncioStreaming.adoc, languageSupport/python/asyncAwait/asyncioStreaming.adoc
- `micronaut.docs.asyncio.streaming.TickClient` (Python: yes, TypeScript: no): languageSupport/python/asyncAwait/asyncioStreaming.adoc
- `micronaut.docs.javabases.LocalEventListenerSpec` (Python: yes, TypeScript: no): languageSupport/python/javaInterfaces.adoc
- `micronaut.docs.javabases.PythonGreeter` (Python: yes, TypeScript: no): languageSupport/python/extendingJavaClasses.adoc
- `micronaut.docs.javabases.QueueInitializer` (Python: yes, TypeScript: no): languageSupport/python/extendingJavaClasses.adoc
- `micronaut.docs.javainterfaces.PythonMessageSender` (Python: yes, TypeScript: no): languageSupport/python/javaInterfaces.adoc
- `micronaut.docs.placeholders.BookClient` (Python: yes, TypeScript: no): languageSupport/python/decorators.adoc
- `micronaut.docs.reflection.AuditedRecord` (Python: yes, TypeScript: no): languageSupport/python/generatedClasses.adoc
- `micronaut.docs.sourceroots.GreetingServiceSpec` (Python: yes, TypeScript: no): languageSupport/python/sourceRoots.adoc
- `micronaut.docs.tostring.Feature` (Python: yes, TypeScript: no): languageSupport/python/generatedClasses.adoc

## Prose: Pages outside `languageSupport/` with language-specific prose or code

Candidates were taken from: column 8 of `docs-pages.tsv`, every `[.lang-*]` role block (10 pages), every `[source.multi-language-sample,…]` block (1 page), inline `[source,java|kotlin|groovy|python]` blocks, `dependency::` macros, Gradle/Maven/CLI fragments, lists of languages and IDE setup. Pages whose only code is `snippet::` and that say nothing about a language are not listed.

| Page | What is language-specific there | Need | Note |
|---|---|---|---|
| aop/adapterAdvice.adoc | 2 inline Java examples, no snippet | nothing | Java stands for all languages, as for Python |
| aop/aroundAdvice.adoc | NOTE: a Python decorator cannot be repeated | done: sentence | Written 20 Nov 2026 (DP3). Interceptor implements `MethodInterceptor.Required`; whether `annotation()` can declare a repeatable annotation is not shown (unsure) |
| aop/interceptorLifecycle.adoc | 4 role blocks: Java/Groovy/Kotlin `lazyInterceptorsPerTarget` vs Python runtime proxy; 2 inline Java | done: sentence | Written 20 Nov 2026 (DP3). Pick the role TypeScript belongs to. TS beans go through the compile-time pipeline, no `RuntimeProxy` found in the TS modules; `proxyTarget` untested (unsure) |
| aop/introductionAdvice.adoc | "annotate your abstract classes or interfaces" | done: sentence | Written 20 Nov 2026 (DP3). No decorator on an interface; class with `provided()` or abstract method (tsProvided) |
| aop/lifecycleAdvice.adoc | 1 inline Java | nothing | |
| aop/retry.adoc | `dependency::`, 1 inline Java | nothing | |
| aop/scheduling.adoc | `dependency::` | done: sentence | Written 20 Nov 2026 (DP3). A scheduled job runs on one event loop; `@EveryLoop` (tsEventLoops) |
| aop/springAop.adoc | 1 inline Java | nothing | |
| aop/validation.adoc | `dependency::` | nothing | |
| appendix/architecture/aopArch.adoc | 2 inline Java | nothing | |
| appendix/architecture/compilerArch.adoc | Compiler per language (APT, KAPT/KSP, Groovy AST) | done: sentence | Written 20 Nov 2026 (DP3). Add the TypeScript compiler (`micronaut-inject-typescript`, drives `tsc`) |
| appendix/architecture/httpServerArch.adoc | Inline Java `main` | nothing | |
| appendix/architecture/introspectionArch.adoc | Kotlin data classes, Groovy properties; 2 inline Java | nothing | |
| appendix/architecture/iocArch.adoc | 2 inline Java | nothing | |
| appendix/breaks.adoc | Groovy and Kotlin upgrade notes | nothing | |
| appendix/faq.adoc | "supports any JVM language with the Annotation Processor API" | done: sentence | Written 20 Nov 2026 (DP3). Statement is out of date for Python too |
| appendix/problems.adoc | Groovy `@Singleton` import | nothing | |
| appendix/usingsnapshots.adoc | Gradle and Maven repository fragments | nothing | |
| cli.adoc | `mn create-app`, `--lang` values | done: limitation | Written 20 Nov 2026 (DP3). No command-line tool for TypeScript (tsLimitations) |
| cli/commands.adoc | `--lang groovy`, generated `.java` files | nothing | Covered by the limitation on cli.adoc |
| cli/createProject.adoc | `--lang` flag, Groovy and Kotlin subsections | done: limitation | Written 20 Nov 2026 (DP3). No `--lang typescript`; say so beside the two subsections |
| cli/features.adoc | `mn create-app --features` | nothing | |
| cli/reloading.adoc | Dev-mode commands | nothing | |
| cli/reloading/automaticRestart.adoc | `./gradlew`, `mvnw` | nothing | |
| cloud/cloudConfiguration.adoc | 3 inline Java | nothing | |
| cloud/cloudConfiguration/distributedConfigurationConsul.adoc | `mn create-app` | nothing | |
| cloud/serviceDiscovery/serviceDiscoveryRoute53.adoc | 2 inline Java | nothing | |
| config.adoc | Groovy config, HOCON via Kotlin module | nothing | |
| config/banner.adoc | `./gradlew run`, `Application.main` | nothing | Depends on the missing "building and running" subject (task 2) |
| config/configurationProperties.adoc | 5 inline Java: setters, `@AccessorsStyle`, `@ReadableBytes` on a setter parameter; callouts about getters and setters | done: sentence | Written 20 Nov 2026 (DP3). TS binds the fields of a class (tsData). Where a setter-parameter annotation goes in TS is not shown (unsure) |
| config/environments/defaultEnvironment.adoc | Inline Java `main` | nothing | As config/banner |
| config/evaluatedExpressions.adoc | 2 Groovy and 6 Java inline blocks | nothing | |
| config/immutableConfig.adoc | `@ConfigurationProperties` on an interface; "Java record, Kotlin data class or frozen Python dataclass"; Kotlin default parameters | done: limitation | Written 20 Nov 2026 (DP3). No decorator on an interface (tsDecorators). Whether a TS class binds through its constructor with `@ConfigurationInject` is untested (unsure) |
| config/propertySource.adoc | `.groovy` tip, `./gradlew run --args`, Java `main` | nothing | |
| config/valueAnnotation.adoc | 4 Groovy and 3 Java inline fields | done: sentence | Written 20 Nov 2026 (DP3). Field form `@Value("${x}") private x!: T`. A placeholder must not sit in a template literal; whether the build rejects one is not shown (unsure) |
| configurations/dataAccess.adoc | Groovy build fragment | nothing | |
| configurations/dataAccess/cassandraSupport.adoc | `mn create-app --features` | nothing | |
| configurations/dataAccess/hibernateSupport.adoc | `mn create-app --features` | nothing | |
| configurations/dataAccess/mongoSupport.adoc | Groovy fragment, CLI | nothing | |
| configurations/dataAccess/neo4jSupport.adoc | `dependency::`, CLI | nothing | |
| configurations/dataAccess/postgresSupport.adoc | Groovy fragment, CLI | nothing | |
| configurations/dataAccess/redisSupport.adoc | Groovy fragment, CLI | nothing | |
| configurations/dataAccess/sqlSupport.adoc | CLI | nothing | |
| contextPropagation.adoc | 10 inline Java; Kotlin coroutine notes | done: sentence | Written 20 Nov 2026 (DP3). The propagated context of a call follows its `await`s since 24 Nov 2026, with two limits (tsLimitations) |
| contextPropagation/httpFilterContextPropagation.adoc | 2 Java includes | nothing | |
| devMode.adoc | `mnDev`, `mn:dev`, `pyronaut dev` | nothing | Covered by devModeLimits |
| devMode/devModeLaunch.adoc | Embedded compiler per language (Groovy, Kotlin, Python) | nothing | Covered by devModeLimits |
| devMode/devModeLimits.adoc | "Builds and languages" table; Kotlin and Python paragraphs | done: limitation | Written 20 Nov 2026 (DP3). No TypeScript compiler in `dev`, `dev-livereload`, `dev-test-report` (no file there names TypeScript) |
| devMode/devModeReload.adoc | "Python modules" section | nothing | |
| devMode/devModeStart.adoc | Gradle, Maven, Pyronaut sections | nothing | |
| devMode/devModeTest.adoc | pytest engine, GraalPy contexts | nothing | |
| devMode/devModeWatch.adoc | 1 inline Java; TCK harness writes Java | nothing | |
| httpClient/clientAnnotation.adoc | "declared on any interface or abstract class" | done: sentence | Written 20 Nov 2026 (DP3). TS client is a class with `provided()` (tsProvided) |
| httpClient/clientAnnotation/clientAnnotationStreaming.adoc | Callout: "The Python example adapts these reads to an async generator"; inline Java `Flux` | done: sentence | Written 20 Nov 2026 (DP3). `for await` over a `Publisher`, `AsyncIterable` result (tsAsync) |
| httpClient/clientAnnotation/clientJackson.adoc | 1 inline Java | nothing | |
| httpClient/clientAnnotation/clientParameters.adoc | 2 inline Java | nothing | |
| httpClient/clientAnnotation/clientRetry.adoc | `dependency::` | nothing | |
| httpClient/clientHttp2.adoc | 1 inline Java | nothing | |
| httpClient/clientSample.adoc | Links to the Java, Groovy and Kotlin guides | nothing | |
| httpClient/lowLevelHttpClient/clientBasics.adoc | Inline Java and Kotlin field injection of `HttpClient`; Kotlin `\$` escaping | done: code variant | Written 20 Nov 2026 (DP3). TS field: `@Client("…") @Inject private client!: HttpClient`; no escaping in a plain string |
| httpClient/lowLevelHttpClient/clientConfiguration.adoc | 4 inline Java | nothing | |
| httpClient/proxyClient.adoc | 1 inline Java | nothing | |
| httpServer/byteBody/byteBodyTrailers.adoc | 1 inline Java | nothing | |
| httpServer/datavalidation.adoc | `dependency::` | nothing | |
| httpServer/filters/filtermethods/filtermethodproceed.adoc | 1 Java include | nothing | |
| httpServer/functionalRoutes/functionalRoutesFilters.adoc | NOTE: Python `and_()`, `or_()` | nothing | No keyword clash in TS |
| httpServer/functionalRoutes/functionalRoutesLimitations.adoc | "no Kotlin DSL or `suspend` handlers" | done: sentence | Written 20 Nov 2026 (DP3). No TS source uses `HttpRoutes`; whether functional routes work from TS is untested (unsure) |
| httpServer/functionalRoutes/functionalRoutesStreaming.adoc | "Kotlin Coroutines" section with Kotlin code | done: sentence | Written 20 Nov 2026 (DP3). Async-generator counterpart, same doubt as above (unsure) |
| httpServer/functionalRoutes/functionalRoutesWebSocket.adoc | `dependency::` | nothing | |
| httpServer/http2Server.adoc | Groovy build fragment | nothing | |
| httpServer/jsonBinding/serializationUsingJacksonDatabind.adoc | Kotlin data class warning and code | nothing | |
| httpServer/jsonBinding/serializeUsingMicronautSerialization.adoc | `dependency::` | nothing | |
| httpServer/reactiveServer.adoc | `@ExecuteOn`, Kotlin `suspend`, Reactor `subscribeOn` | done: sentence | Written 20 Nov 2026 (DP3). TS runs on the event loop; a blocking Java call is a promise on a virtual thread (tsAsync). What `@ExecuteOn` does on a TS controller is untested (unsure) |
| httpServer/routing.adoc | 3 role blocks around `DefaultRouteBuilder` (Java/Groovy/Kotlin vs Python); Groovy tip | done: sentence | Written 20 Nov 2026 (DP3). TS needs its own block. A TS class extending `DefaultRouteBuilder` is untested (unsure) |
| httpServer/serverConfiguration/accessLogger.adoc | Logback XML | nothing | |
| httpServer/serverConfiguration/cors/annotationBasedCors.adoc | 1 inline Java | nothing | |
| httpServer/serverEvents.adoc | 2 inline Java | nothing | |
| httpServer/serverIO.adoc | Table of reactive return types (`Publisher`, `Flux`) | done: sentence | Written 20 Nov 2026 (DP3). `AsyncIterable<T>` and async generators (tsTypes, tsAsync) |
| httpServer/trainingRun.adoc | 1 inline Java | nothing | |
| httpServer/transfers.adoc | 2 inline Java | nothing | |
| httpServer/uploads.adoc | 3 inline Java | nothing | Multipart is untested in TS |
| httpServer/websocket.adoc | `dependency::` | nothing | |
| httpServer/websocket/websocketClient.adoc | Abstract class with abstract `send` methods; `mn create-websocket-client` | done: sentence | Written 20 Nov 2026 (DP3). Abstract methods as `provided()`; no TS source uses WebSocket (unsure) |
| httpServer/websocket/websocketServer.adoc | `mn create-websocket-server` | nothing | |
| introduction.adoc | "support for Java, Kotlin, Groovy and Python" | done: sentence | Written 20 Nov 2026 (DP3). Add TypeScript, as experimental |
| introduction/whatsNew.adoc | Language support summary; dev-mode commands | done: sentence | Written 20 Nov 2026 (DP3). Announce the experimental support |
| ioc.adoc | Role block (Java/Groovy/Kotlin): stand-alone IoC, Gradle plugin, `ApplicationContext.run` | done: limitation | Written 20 Nov 2026 (DP3). Hidden on a TS tab; no build plugin for TS |
| ioc/android.adoc | Groovy build fragments, 1 inline Java | nothing | |
| ioc/annotationMetadata.adoc | KSP note on `index()`; mapper on the `annotationProcessor`/`kapt` classpath; 4 inline Java | done: sentence | Written 20 Nov 2026 (DP3). Where a TS build puts annotation mappers, and that `@Inherited`/`@AliasFor` annotations are declared by a class handed to `annotation()` (tsDecorators); neither is tested (unsure) |
| ioc/beanConfigurations.adoc | `package-info` examples; Java and Kotlin note | done: limitation | Written 20 Nov 2026 (DP3). No package-level annotation in TS |
| ioc/beanImport.adoc | `dependency::`, 1 inline Java | nothing | |
| ioc/classImport.adoc | `dependency::`, 2 inline Java | nothing | |
| ioc/conditionalBeans.adoc | 3 inline Java `@Requires` forms | nothing | Member syntax is explained once in tsDecorators |
| ioc/contextEvents.adoc | `dependency::` | nothing | |
| ioc/how.adoc | "AST transformations (for Groovy) and annotation processors (for Java)" | sentence | |
| ioc/injection/fieldInjection.adoc | 4 role blocks (Java/Groovy/Kotlin, Python, Kotlin `lateinit`) | done: sentence | Written 20 Nov 2026 (DP3). `!` on the field; `private`/`readonly` need no reflection (tsDecorators) |
| ioc/injection/methodInjection.adoc | 1 role block: reflection warning for private methods | nothing | Warning does not apply |
| ioc/injection/nullableInjection.adoc | Per-language intro, callout and `@Nullable` considerations (6 role blocks) | done: sentence | Written 20 Nov 2026 (DP3). `Engine \| null` |
| ioc/introspection/accessKind.adoc | "not possible in Kotlin or Python" | done: sentence | Written 20 Nov 2026 (DP3). TS data classes declare fields, which are the properties; `accessKind` untested (unsure) |
| ioc/introspection/atCreator.adoc | Role blocks: several constructors vs Python single `__init__` | done: sentence | Written 20 Nov 2026 (DP3). A TS class has one constructor; join the Python note |
| ioc/introspection/atIntrospected.adoc | `package-info` block; Kotlin and Python note | done: sentence | Written 20 Nov 2026 (DP3). Add `lang-typescript` to the note |
| ioc/introspection/introspectedAccessorsStyle.adoc | Callout: "In Python, use normal dataclass attributes" | done: sentence | Written 20 Nov 2026 (DP3). Written, 20 November 2026: the properties of a data class, which Java reads as public fields |
| ioc/introspection/introspectionBuilders.adoc | Groovy `@Builder` note | nothing | |
| ioc/introspection/introspectionHierarchy.adoc | 2 inline Java | nothing | |
| ioc/introspection/introspectionTypeArguments.adoc | NOTE: Python has no wildcard or array type; 2 inline Java | done: sentence | Written 20 Nov 2026 (DP3). TS has no wildcard, and `T[]` is a `List` |
| ioc/introspection/kotlinAndBeanIntrospection.adoc | Kotlin-only page | nothing | TS counterpart is tsData |
| ioc/introspection/makingABeanAvailableForIntrospection.adoc | Processor dependency per language (`kapt`, `compileOnly`) | done: sentence | Written 20 Nov 2026 (DP3). TS needs no processor dependency of its own |
| ioc/introspection/propertyMembers.adoc | 2 inline Java; Groovy accessors | nothing | |
| ioc/iocDebugging.adoc | `./gradlew run`, `./mvnw mn:run` | nothing | |
| ioc/lifecycle.adoc | 1 inline Java | done: sentence | Written 20 Nov 2026 (DP3). `@PostConstruct` and `@PreDestroy` run once for each event loop (tsDecorators) |
| ioc/mixin.adoc | 4 inline Java | nothing | |
| ioc/nullabilityAnnotations.adoc | Kotlin interoperability questions; 2 inline Java | done: sentence | Written 20 Nov 2026 (DP3). TS says nullability with `T \| null` and `x?: T`, not with annotations |
| ioc/nullabilityAnnotations/jspecify.adoc | 1 inline Java | nothing | |
| ioc/reflection.adoc | 5 inline Java | nothing | |
| ioc/scopes/builtInScopes/eagerInit.adoc | 3 inline Java `main` | done: sentence | Written 20 Nov 2026 (DP3). `@Context`, eager initialization and `micronaut.typescript.warm-up` (tsDecorators, tsRuntime) |
| ioc/scopes/metaScopes.adoc | `multi-language-sample` blocks for Java, Groovy, Kotlin, Python | done: code variant | Written 20 Nov 2026 (DP3). The only hand-written language tabs in the guide; add `annotation(Requires(…), DefaultScope(Singleton))` |
| ioc/types.adoc | Per-language table of injectable container types (Python table, JVM table) | done: section | Written 20 Nov 2026 (DP3). A TS table: `T[]`, `Map`, `T \| null`, `Provider`; what injects is only partly tested (unsure) |
| languageSupport.adoc | "The current list of supported languages is: Java, Groovy, Kotlin … and Python" | done: sentence | Written 20 Nov 2026 (DP3). Chapter introduction; TS is listed in the toc but not here |
| logging/logback.adoc | `dependency::`, XML | nothing | |
| logging/loggingMessages.adoc | 1 inline Java | nothing | |
| management.adoc | `mn create-app --features` | nothing | |
| management/buildingEndpoints/endpointAnnotation.adoc | 1 inline Java | nothing | `@Endpoint` is untested in TS |
| management/buildingEndpoints/endpointConfiguration.adoc | 1 inline Java | nothing | |
| management/providedEndpoints/environmentEndpoint.adoc | 2 inline Java | nothing | |
| management/providedEndpoints/healthEndpoint/healthLogging.adoc | Logback XML | nothing | |
| management/providedEndpoints/healthEndpoint/healthMonitoringTask.adoc | `dependency::` | nothing | |
| management/providedEndpoints/infoEndpoint.adoc | Groovy build fragment | nothing | |
| management/providedEndpoints/metricsEndpoint.adoc | CLI feature | nothing | |
| quickStart.adoc | Role blocks: IDE advice for JVM languages and for Python | done: sentence | Written 20 Nov 2026 (DP3). Editor advice for TS, with the limitation that an editor has no Java declarations yet |
| quickStart/creatingServer.adoc | `mn create-app`; "Groovy, Java, or Kotlin"; where the file goes per language; `./gradlew run` | done: section | Written 20 Nov 2026 (DP3). How a TS project is laid out and run today (`src/main/typescript/<package dir>`), or the limitation until a tool exists |
| quickStart/creatingClient.adoc | "create an interface annotated with `@Client`" | done: sentence | Written 20 Nov 2026 (DP3). Class with `provided()` |
| quickStart/deployingApp.adoc | `./gradlew assemble`, `./mvnw package`, Docker | done: limitation | Written 20 Nov 2026 (DP3). No build plugin for TS applications |
| quickStart/ideSetup.adoc | Main class in `src/main/java` | done: sentence | Written 20 Nov 2026 (DP3). How a TS application is started is not documented anywhere (unsure) |
| quickStart/ideSetup/ideaSetup.adoc | Annotation processing in IntelliJ | nothing | |
| quickStart/ideSetup/eclipseSetup.adoc | Buildship, M2Eclipse | nothing | |
| quickStart/ideSetup/vsCodeSetup.adoc | Java extension pack, Micronaut tools | done: limitation | Written 20 Nov 2026 (DP3). "An editor is not yet given the declarations of the Java API" (tsLimitations) |
| serverlessFunctions/awsLambda.adoc | `mn create-function-app` | nothing | |
| serverlessFunctions/azureFunction.adoc | `mn create-function-app` | nothing | |
| serverlessFunctions/gcpCloudRun.adoc | CLI, shell | nothing | |
| serverlessFunctions/gcpFunction.adoc | `mn create-function-app` | nothing | |

Totals for the 140 pages listed: 92 `nothing`, 36 `sentence`, 2 `code variant`, 2 `section`, 8 `limitation`. 15 rows carry "(unsure)".

Not decided, on purpose: inline `[source,java]` blocks were treated as "Java stands for every language", because the guide does the same for Python. If the aim is that a TypeScript reader never sees Java, about 60 more pages need a code variant; that is a policy choice, not a finding.

## Python chapter against TypeScript chapter

"Cover" is `yes`, `partly` or `none`. Rows with "—" in the first column are subjects no Python page has either.

| Python page | Subject | TypeScript page | Cover | Applies to TypeScript? / what is missing |
|---|---|---|---|---|
| python.adoc | Chapter introduction | typescript.adoc | yes | |
| pythonRuntime | GraalVM JDK, interpreter fallback | tsRuntime | yes | TS page has no "detecting the fallback" part |
| pythonThreading | GIL, virtual threads, context pool | tsEventLoops, tsRuntime (Configuration) | yes | Different model, same subject |
| decorators | Annotations as decorators, custom annotations, placeholder bodies | tsDecorators, tsProvided, tsShapes (annotations on a shape) | yes | |
| sourceRoots | Main and test sources | tsModules | yes | |
| typeOrdering | Forward references in type hints | none | none | Mostly not: TS types are erased. A class named as a value in a decorator before it is declared is not discussed (unsure) |
| interfaces | Protocol/ABC as Java interface, introduction interfaces | tsProvided; one bullet in tsShapes | partly | Applies. No page says what Java type a TS interface with methods gets |
| standardTypes | `datetime` and other library types to Java | tsTypes | yes | tsTypes has no row for `Date`, binary data or `java.time` |
| javaCollections | Java collections by reference, serialization, persistence | tsData, tsEventLoops (lists), tsShapes (serializable) | partly | Applies. Scattered; nothing on what a Java `Map` or `List` is inside TS |
| runtimeTypes | Guest classes as `Class` arguments, `java.time` values, numeric overloads | tsJavaImports (interface as a value, Overloads) | partly | Applies. Passing a TS class where Java takes a `Class` is shown only by `inject(Library)` |
| javaImports | Importing Java types | tsJavaImports | yes | |
| keywords | Python keywords, snake_case aliases, `io` packages | none | none | Python only. TS counterpart is missing: Java names that shadow JavaScript globals (`Error as OnError`, `Function`, `Event`) |
| nestedTypes | Nested Java types | none | none | Applies; missing |
| pythonExceptions | Guest exceptions and Java exceptions | tsExceptions | yes | TS states the limitation: cannot extend a Java exception |
| functionalInterfaces | Callables as functional interfaces | tsJavaImports (Overloads) | partly | Applies. No page says a function is accepted for a functional interface; `interfaces.ts` relies on it |
| javaInterfaces | Implementing Java interfaces | tsJavaInterfaces | yes | |
| generatedClasses | The generated Java class: nesting, `toString`, runtime annotations, reflection | tsEventLoops (object never leaves its loop), tsData | partly | Applies. No page describes the Java class written for a TS class |
| aopProxies | AOP on guest beans | none | none | Applies; missing. Only one sentence in tsJavaInterfaces (`MethodInterceptor.Required`) |
| extendingJavaClasses | Extending Java classes | tsJavaInterfaces (Extending a Java class) | yes | |
| typeChecking | Pyronaut type checker | none | none | Python only; `tsc` checks, one sentence in tsJavaImports |
| staticCompilation | Python bodies to bytecode | none | none | Python only |
| moduleScripts | Module-level annotations, classless controllers | none | none | Does not apply: no decorator on a module variable, "a bean is a class" (tsDecorators) |
| moduleScripts/testing | Tests as modules | tsTesting | yes | |
| graalTools | CPU sampler, Chrome inspector, DAP | none | none | Applies; missing. The runtime exposes no engine options (`JsConfiguration` has `event-loops` and `warm-up` only), so it may be a limitation (unsure) |
| asyncAwait | `async def` routes | tsAsync | yes | |
| asyncAwait/asyncioRuntime | Event-loop integration | tsEventLoops, tsRuntime | yes | |
| asyncAwait/asyncioNetworking | asyncio sockets and TLS | none | none | Does not apply: no Node.js, no `fetch` (tsRuntime) |
| asyncAwait/asyncioStreaming | `async for` over a `Publisher`, async generators | tsAsync | yes | |
| asyncAwait/asyncioUnsupported | Unsupported runtime APIs | tsRuntime (web API list), tsLimitations | yes | |
| overloads (toc-python.yml only) | Overloads and varargs | tsJavaInterfaces, tsJavaImports (Overloads) | yes | Varargs not mentioned |
| — | Limitations page | tsLimitations | TS only | Python chapter has none |
| — | Data shapes without a class | tsShapes | TS only | |
| — | Building and running a project | none | missing | "There is no command-line tool or build plugin"; the only recipe is `test-suite-typescript/build.gradle.kts` (`TypeScriptCompile`, `--tsc`, `--packages`) |
| — | Starting the application (main) | none | missing | Not documented; no TS source has a `main` (unsure how it is meant to work) |
| — | Editor setup (`tsconfig`, declarations of the Java API) | none | missing | tsLimitations: editor not yet given the declarations |
| — | npm packages | tsModules, last 5 lines | thin | `NpmPackages` tool, `node_modules` location, `exports` resolution, ESM only |
| — | Setting up Vitest | tsTesting says what runs, not how | thin | `vitest` package, `-Pmicronaut.typescript.node-modules`, `micronaut-context-typescript-vitest` |
| — | Browser client | none | missing | `http-browser-client` writes `META-INF/micronaut/http/browser-client.ts`; tested by `BrowserClientTest.java`, documented nowhere |
| — | React views rendered on the server | none | missing | `example/react/pages.ts`, `ReactPageTest.java`; one clause in tsData |
| — | Development mode and reload | none | missing | Not supported; say so (task 1, devModeLimits) |
| — | Logging and `console` | none | missing | No `console` handling found in `context-typescript` (unsure) |
| — | Native image | none | missing | Nothing in the TS modules about it (unsure) |
| — | Debugging, source maps, stack traces | tsExceptions (line numbers) | thin | |

Totals for the 30 Python pages: 16 `yes`, 5 `partly`, 9 `none`. Of the 9: 3 Python only (keywords, typeChecking, staticCompilation), 3 not applicable (typeOrdering, moduleScripts, asyncioNetworking), 3 that apply and are missing (nestedTypes, aopProxies, graalTools).

## `[source,typescript]` blocks of the TypeScript chapter

**DP4, first half, done 20 Nov 2026:** of the chapter's 32 inline blocks, 31 now come by `snippet::` from sources of test-suite-typescript that tests run (docs/async, docs/data, docs/decorators, docs/eventloops, docs/javaimports, docs/implementing, docs/modules, docs/shapes, docs/types). The one left inline is the import from a library jar of tsModules, which the suite has no jar for; LibraryJarSpec tests it. The table below is the state of 16 November.

"Kind" is `include` (the block already pulls a tagged region of a suite source with `include::`) or `inline` (typed into the page). For `include` blocks the last column names the source; they can become `snippet::` once the macro is pointed at the module file (for example `snippet::docs.books[tags="bean",source="main"]`; whether the macro accepts a lower-case module name was not run). `tsRuntime.adoc` and `tsLimitations.adoc` have no TypeScript block.

| Page | Line | Description | Kind | Tested equivalent in `test-suite-typescript/src` |
|---|---|---|---|---|
| typescript.adoc | 5 | Hello controller, whole file | include | `main/typescript/example/hello.ts`; test `HelloControllerTest.ts` |
| tsEventLoops.adoc | 13 | Singleton with per-loop map | include | `main/typescript/docs/books.ts` tag `bean` |
| tsEventLoops.adoc | 27 | `@EveryLoop` method clearing cache | inline | No. Only as a string in `RuntimeSpec.groovy` |
| tsEventLoops.adoc | 54 | Plain object handed to Java | inline | No. Nearest: `orders.ts` `counter()` returns `new Pairs()`; `PlainClassSpec.groovy` |
| tsAsync.adoc | 30 | Route that returns a promise | inline | No. `greeter.ts` `greetLater` and `books.ts` `findLater` are bean methods, not routes |
| tsAsync.adoc | 45 | Server-sent events, async generators | include | `main/typescript/example/ticker.ts` tag `events` (page adds a closing `}` by hand) |
| tsDecorators.adoc | 3 | Decorators with members, on parameters | inline | No. `account.ts` has `@Header` on a parameter only |
| tsDecorators.adoc | 31 | Injected fields of a bean | include | `main/typescript/docs/fields.ts` tag `fields`; test `FieldsTest.ts` |
| tsDecorators.adoc | 67 | Declaring annotations with `annotation()` | inline | Partly: `shop.ts` `Featured = annotation(Qualifier)`, used in `orders.ts`. No form with members |
| tsJavaImports.adoc | 3 | Three `java:` import lines | inline | Partly: `books.ts` tag `imports` |
| tsJavaImports.adoc | 16 | `int` on constructor properties | inline | Yes, near: `books.ts` tags `imports` + `data` (`Book`, `pages: int`) |
| tsJavaImports.adoc | 38 | Catching a Java exception | inline | No. `CaughtTest.ts` catches a TS error that Java threw, not a Java class |
| tsJavaInterfaces.adoc | 5 | Implementing `Function.Required` | inline | No. `interfaces.ts` has the merged-interface form only |
| tsJavaInterfaces.adoc | 27 | One method for two overloads | inline | No |
| tsJavaInterfaces.adoc | 40 | Class merged with interface | include | `main/typescript/docs/interfaces.ts` tag `merged`; test `InterfacesTest.ts` |
| tsJavaInterfaces.adoc | 60 | Class extending a Java class | include | `main/typescript/docs/extending.ts` tag `extends`; test `ExtendingTest.ts` |
| tsProvided.adoc | 5 | Client with `provided()` bodies | include | `test/typescript/docs/clients.ts` tag `client` |
| tsProvided.adoc | 14 | Abstract client method, `@ts-expect-error` | include | `test/typescript/docs/clients.ts` tag `abstractClient` |
| tsData.adoc | 3 | Serdeable data class, imports | include | `main/typescript/docs/books.ts` tags `imports`, `data` |
| tsData.adoc | 21 | Class bound to configuration | inline | No. Only in `FrameworkSpec.groovy` |
| tsShapes.adoc | 3 | Interface with only properties | include | `main/typescript/docs/books.ts` tag `shape` |
| tsShapes.adoc | 17 | Object types written in place | inline | No. Only in `ShapeSpec.groovy` |
| tsShapes.adoc | 41 | Annotations on a shape | include | `main/typescript/docs/annotated.ts` tag `annotated`; test `AnnotatedShapeTest.java` |
| tsTypes.adoc | 74 | Inferred `int` and `double` | inline | No. Only in `InferenceSpec.groovy` |
| tsTypes.adoc | 110 | Accessors as getter and setter | inline | No. Only in `InferenceSpec.groovy` |
| tsTypes.adoc | 135 | String enum crossing to Java | inline | Yes, near: `main/typescript/example/shirts.ts` (`Fit`, `Grade`, `ShirtController`); test `ShirtsTest.ts` |
| tsTypes.adoc | 172 | Named string union as enum | inline | Yes, near: `shirts.ts` `Cut` and `longer`; test `ShirtsTest.ts` |
| tsTypes.adoc | 192 | Doc comment on a route | inline | No. Only in `DocumentationSpec.groovy` |
| tsExceptions.adoc | 3 | Error class with a property | include | `main/typescript/docs/books.ts` tag `error` |
| tsExceptions.adoc | 11 | Controller with error handler | include | `main/typescript/docs/books.ts` tag `controller` |
| tsModules.adoc | 9 | Relative import of a sibling | inline | Yes: line 3 of `GreeterTest.ts` and `greeter.test.ts` (needs a tag) |
| tsModules.adoc | 18 | Test types built on application's | inline | Yes, near: `test/typescript/example/orders.ts` (`Offer extends Item`, `Discontinued`, `Orders.cheapest`); test `OtherSourceSetTest.java`. Other names |
| tsModules.adoc | 56 | Import from a library jar | inline | No. `fields.ts` imports `../example/greeter` in one source set; the jar case is in `LibraryJarSpec.groovy` |
| tsTesting.adoc | 3 | Vitest file with `inject` | include | `test/typescript/docs/books.test.ts` tag `test` |
| tsTesting.adoc | 26 | JUnit test class as decorators | include | `test/typescript/example/GreeterTest.ts` tag `test` |

Totals: 35 blocks, 15 `include`, 20 `inline`. Of the 20 inline: 5 have a tested near-equivalent (tsJavaImports 16, tsTypes 135 and 172, tsModules 9 and 18), 2 a partial one (tsDecorators 67, tsJavaImports 3), 13 none. "Near" means the same construct under other names, so the page text or the suite source has to change before a `snippet::` fits. `tsJavaInterfaces.adoc` line 54 is a `[source,java]` include of `Notice.java` and is not counted.

## Snippet classes Python does not resolve

36 references, 27 classes, 16 pages. "Stated" means the guide says why; "inferred" means the Java example makes the reason likely and nothing says it; "not shown" means neither.

| Class (references) | Page | Why Python lacks it | Evidence | Same reason for TypeScript? |
|---|---|---|---|---|
| aop.binding.Audit (1) | aop/aroundAdvice | A Python decorator cannot be repeated; the annotation is declared in Java and imported | Stated: NOTE on the page; `PaymentService.py` imports the Java `Audit` | Probably: nothing in the TS modules declares a repeatable annotation (unsure) |
| aop.lifecycle.pertarget.Audited (1) | aop/interceptorLifecycle | `lazyInterceptorsPerTarget` has no meaning for a runtime proxy | Stated: `[.lang-python]` note; the block is Java/Groovy/Kotlin only | No: TS beans are not runtime proxies. `proxyTarget` is untested in TS (unsure) |
| aop.lifecycle.pertarget.AuditInterceptor (1) | aop/interceptorLifecycle | Same | Stated | As above |
| aop.lifecycle.pertarget.AuditInterceptorSpec (1) | aop/interceptorLifecycle | Same | Stated | As above |
| devmode.tck.GreetingRegistryReloadTest (2) | devMode/devModeWatch | The TCK harness writes and compiles Java sources | Inferred: "The sources the test writes are Java" | Yes, and more: dev mode has no TypeScript compiler |
| server.form.FormController (7) | httpServer/form/formBinding | Not shown. Python has `form/PersonController.py` only | Not shown | Unknown: no TS source uses multipart or uploads (unsure) |
| server.functional.FormLocatorRoutes (1) | functionalRoutes/functionalRoutesLocators | Not shown. Python has `FormRoutes.py` and `LocatorRoutes.py`, not the two combined | Not shown | No functional route is ported or tested in TS at all |
| server.routes.MyRoutes (1) | httpServer/routing | Python declares routes as module functions, not as a `DefaultRouteBuilder` subclass | Stated: `[.lang-python]` block | No: TS has no module scripts. A TS subclass of `DefaultRouteBuilder` is untested, so a sample or a limitation is needed (unsure) |
| inject.anninheritance.SqlRepository (1) | ioc/annotationMetadata | Annotation declared with `@Inherited` and an `@AliasFor` member; a Python annotation is a function whose parameters are the members | Inferred from decorators.adoc "Custom Annotations" | Partly: TS declares members by a class handed to `annotation()`, but no test declares `@Inherited` or `@AliasFor` (unsure) |
| inject.anninheritance.BaseSqlRepository (1) | ioc/annotationMetadata | Uses the annotation above | Inferred | As above |
| inject.anninheritance.BookRepository (1) | ioc/annotationMetadata | Uses the annotation above | Inferred | As above |
| inject.aliasfor.ComposedZip (1) | ioc/annotationMetadata | `@AliasFor(annotation = Size.class, …)` on an annotation member | Inferred | As above |
| ioc.beans.User (1) | ioc/introspection/accessKind | "Introspections on fields are not possible in Kotlin or Python" (Kotlin lacks it too) | Stated: IMPORTANT on the page | No: a TS class declares fields. `accessKind` itself is untested in TS (unsure) |
| ioc.beans.Vehicle (1) | ioc/introspection/atCreator | A Python class has a single `__init__`, so no constructor to choose | Stated: `[.lang-python]` note | Yes: a TS class has one constructor |
| ioc.introspection.pck.foobar.package-info (1) | ioc/introspection/atIntrospected | `package-info` exists in Java and Groovy only (Kotlin lacks it too) | Stated: `[.lang-kotlin.lang-python]` note | Yes |
| ioc.introspection.Book (1) | ioc/introspection/introspectedProperty | `@Introspected.Property` on `title()` and `title(String)`: needs two methods of one name | Inferred from overloads.adoc ("Python has no method overloading") | Probably yes: one method of a name in TS (unsure) |
| ioc.introspection.IntrospectedPropertyTest (1) | ioc/introspection/introspectedProperty | Test of the class above | Inferred | As above |
| ioc.introspection.User (1) | ioc/introspection/introspectedProperty | `@JsonGetter`/`@JsonSetter` on same-named methods | Inferred | As above |
| ioc.builders.Person (1) | ioc/introspection/introspectionBuilders | Private constructor with a nested static `Builder` class | Not shown | Ported, 20 November 2026: the builder is a class of its own, created on the loop that asks for it |
| ioc.builders.IntrospectionBuilderSpec (1) | ioc/introspection/introspectionBuilders | Test of the class above | Not shown | Ported, 20 November 2026 |
| ioc.beans.Shipment (1) | ioc/introspection/introspectionConstructors | `constructors = true` describes several constructors; Python has one | Inferred from the atCreator note | Yes: one constructor |
| ioc.beans.Delivery (1) | ioc/introspection/introspectionConstructors | `@Executable` on a second constructor | Inferred | Yes |
| ioc.beans.Greeter (1) | ioc/introspection/introspectionIncludeInjected | Not shown | Not shown | Unknown: `includeInjected` is untested in TS (unsure) |
| inject.tracer.TimingTracer (1) | ioc/iocDebugging/beanResolutionTracers | A tracer exists before the context and cannot be a bean | Inferred from the page text | Yes: stays Java, with a note for TypeScript (D38, 20 November 2026) |
| inject.tracer.TimingTracerSpec (1) | ioc/iocDebugging/beanResolutionTracers | Registers the tracer on `ApplicationContextBuilder` | Inferred | Yes: stays Java, with a note for TypeScript (D38, 20 November 2026) |
| inject.tracer.TimingTracerProvider (1) | ioc/iocDebugging/beanResolutionTracers | `ServiceLoader` provider created before any context | Inferred | Yes: stays Java, with a note for TypeScript (D38, 20 November 2026) |
| reactor.ReactorContextPropagationSpec (3) | languageSupport/kotlin/kotlinContextPropagation | Page of the Kotlin chapter; Java and Groovy do not resolve it either | Stated by where the page is | Yes: not a TypeScript subject |

Totals by evidence: stated 9 classes (11 references), inferred 13 classes (14 references), not shown 5 classes (11 references). By what follows for TypeScript: same reason holds for 10 classes (devmode TCK, `Vehicle`, `package-info`, `Shipment`, `Delivery`, 3 tracer classes, Reactor spec, and `Audit` with doubt); does not hold for 5 (3 per-target classes, `MyRoutes`, `User`), where TypeScript needs a sample or its own limitation; open for 12 (form binding, functional form locator, 4 annotation classes, 3 `@Introspected.Property` classes, 2 builder classes, `Greeter`).

## Not verified

- How a TypeScript application is built and started outside `test-suite-typescript`. Several task 1 rows are "nothing" only because that belongs in one missing section.
- Whether features no TypeScript test touches work at all: functional routes, WebSocket, multipart, `@ExecuteOn`, `@Endpoint`, `DefaultRouteBuilder` subclasses, repeatable or inherited annotations, `@Introspected` members `accessKind`, `builder`, `includeInjected`. I marked these "(unsure)" and did not run anything.
- Whether `snippet::` resolves a lower-case module file such as `docs/books.ts` with `source="main"`. `docs.pl` suggests it does; I did not run the docs build.
- The treatment of inline `[source,java]` blocks as needing nothing follows the Python precedent and is a judgement.
- "Inferred" reasons in task 4 are my reading of the Java example, not something the repository says.
