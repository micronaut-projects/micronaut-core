package io.micronaut.dev.typescript;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.typescript.JsRuntime;
import io.micronaut.dev.DevRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A retired generation is collectable: nothing the parent tier holds, such as what the TypeScript run time keeps
 * for the static methods of the generated types, or an event loop development mode keeps across restarts, keeps its
 * class loader, its application context or its JavaScript contexts reachable.
 */
class TypeScriptGenerationMemoryTest {

    private static final Duration COLLECTION_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration START = Duration.ofMinutes(2);
    private static final String FAILED_LOADER = "micronaut.dev.typescript.test.failed-loader";

    // an edit of what a method does starts a generation, as every other edit does: generations are what is measured
    private static final String RESTARTS = "micronaut.dev.patch-in-place=false\n";

    @TempDir
    Path project;

    @Test
    void aRetiredGenerationItsContextAndItsJavaScriptAreCollected() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        DevRuntime runtime = fixture.launch(RESTARTS);
        try {
            fixture.writeHello("two");
            runtime.changed(List.of(fixture.hello()), List.of());
            runtime.awaitGeneration(2, START);
            // the second generation, not the first: whatever the JVM initializes once, on the thread of the first
            // generation that needs it, keeps that thread's context class loader for good
            Retired second = retire(runtime);

            fixture.writeHello("three");
            runtime.changed(List.of(fixture.hello()), List.of());
            runtime.awaitGeneration(3, START);
            fixture.writeHello("four");
            runtime.changed(List.of(fixture.hello()), List.of());
            ApplicationContext fourth = runtime.awaitGeneration(4, START);
            assertEquals("Hello Ada four", greet(fourth));

            awaitCollected(second.loader, "the class loader of generation 2");
            awaitCollected(second.applicationContext, "the application context of generation 2");
            awaitCollected(second.javaScript, "the JavaScript of generation 2");
        } finally {
            runtime.close();
        }
    }

    /**
     * A generation whose start fails after the JavaScript of the application was started: its context is not
     * running, and what was started of it must not stay behind.
     */
    @Test
    void aGenerationThatFailedToStartIsCollected() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        DevRuntime runtime = fixture.launch(RESTARTS);
        try {
            fixture.writeHello("two");
            runtime.changed(List.of(fixture.hello()), List.of());
            runtime.awaitGeneration(2, START);

            // a bean of the application that refuses to be created as the context starts, and says which loader it was
            Path startup = fixture.java().resolve("base/Startup.java");
            Files.writeString(startup, """
                package base;

                import io.micronaut.context.annotation.Context;
                import io.micronaut.context.typescript.JsRuntime;

                @Context
                public class Startup {
                    public Startup(JsRuntime javaScript) {
                        System.getProperties().put("%s", new java.lang.ref.WeakReference<>(Startup.class.getClassLoader()));
                        throw new IllegalStateException("This application does not start");
                    }
                }
                """.formatted(FAILED_LOADER));
            System.getProperties().remove(FAILED_LOADER);
            runtime.changed(List.of(startup), List.of());
            @SuppressWarnings("unchecked")
            WeakReference<ClassLoader> failed = (WeakReference<ClassLoader>) System.getProperties().remove(FAILED_LOADER);
            assertNotNull(failed, "the bean that fails the start was not created");

            Files.delete(startup);
            runtime.changed(List.of(), List.of(startup));
            fixture.writeHello("three");
            runtime.changed(List.of(fixture.hello()), List.of());
            fixture.writeHello("four");
            runtime.changed(List.of(fixture.hello()), List.of());
            assertEquals("Hello Ada four", greet(runtime.context().orElseThrow()));

            awaitCollected(failed, "the class loader of the generation that failed to start");
        } finally {
            System.getProperties().remove(FAILED_LOADER);
            runtime.close();
        }
    }

    /**
     * Weak references to what the running generation owns, taken in a frame of its own so that no local of the
     * test keeps them.
     */
    private static Retired retire(DevRuntime runtime) {
        ApplicationContext context = runtime.context().orElseThrow();
        return new Retired(
            new WeakReference<>(context.getClassLoader()),
            new WeakReference<>(context),
            new WeakReference<>(context.getBean(JsRuntime.class))
        );
    }

    private static void awaitCollected(WeakReference<?> reference, String what) throws InterruptedException {
        long deadline = System.nanoTime() + COLLECTION_TIMEOUT.toNanos();
        while (reference.get() != null && System.nanoTime() < deadline) {
            System.gc();
            Thread.sleep(200);
        }
        assertNull(reference.get(), what + " is still reachable");
    }

    private static String greet(ApplicationContext context) throws Exception {
        Class<?> type = context.getClassLoader().loadClass("app.Greeter");
        return (String) type.getMethod("greet", String.class).invoke(context.getBean(type), "Ada");
    }

    private record Retired(WeakReference<ClassLoader> loader, WeakReference<ApplicationContext> applicationContext, WeakReference<JsRuntime> javaScript) {
    }
}
