package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The application that a Python main method starts uses the engine of the method when it would build the same.
 */
final class GraalPyMainEngineTest {

    private static final ClassLoader GENERATED_ONLY = new GeneratedOnly();

    @Test
    void anApplicationWithoutEngineConfigurationTakesTheEngine() throws Exception {
        GraalPyMainEngine main = GraalPyMainEngine.create(GENERATED_ONLY);
        Context mainContext = GraalPyContextFactory.buildContext(main.hostAccess(), main.engine(), GENERATED_ONLY);
        try (ApplicationContext application = run(GENERATED_ONLY, Map.of())) {
            assertSame(main.engine(), engine(application));
            assertSame(main.hostAccess(), application.getBean(HostAccess.class, Qualifiers.byName(PYTHON)));
            assertEquals(3, application.getBean(Context.class, Qualifiers.byName(PYTHON)).eval(PYTHON, "1 + 2").asInt());
        }

        // the application has closed its engine bean, and the context of the main method goes on
        assertEquals(3, mainContext.eval(PYTHON, "1 + 2").asInt());

        main.release();
        GraalPyContextFactory.closeContext(mainContext);
        assertThrows(IllegalStateException.class, () -> Context.newBuilder(PYTHON).engine(main.engine()).build(),
            "the engine closes with its last context");
    }

    @Test
    void anApplicationThatConfiguresItsEngineHasItsOwn() {
        GraalPyMainEngine main = GraalPyMainEngine.create(GENERATED_ONLY);
        try (ApplicationContext application = run(GENERATED_ONLY, Map.of("graalpy.engine.use-system-properties", true))) {
            assertNotSame(main.engine(), engine(application));
        } finally {
            main.release();
        }
    }

    @Test
    void anApplicationOfAnotherClassLoaderHasItsOwn() {
        GraalPyMainEngine main = GraalPyMainEngine.create(new GeneratedOnly());
        try (ApplicationContext application = run(GENERATED_ONLY, Map.of())) {
            assertNotSame(main.engine(), engine(application));
        } finally {
            main.release();
        }
    }

    /**
     * The test classpath has a provider that is a service and no bean, where a generated one is both.
     */
    @Test
    void anApplicationWithOtherConversionsHasItsOwn() {
        ClassLoader classLoader = getClass().getClassLoader();
        GraalPyMainEngine main = GraalPyMainEngine.create(classLoader);
        try (ApplicationContext application = run(classLoader, Map.of())) {
            assertNotSame(main.engine(), engine(application));
        } finally {
            main.release();
        }
    }

    @Test
    void aReleasedEngineIsTakenByNoApplication() {
        GraalPyMainEngine main = GraalPyMainEngine.create(GENERATED_ONLY);
        main.release();
        try (ApplicationContext application = run(GENERATED_ONLY, Map.of())) {
            assertNotSame(main.engine(), engine(application));
        }
    }

    private static ApplicationContext run(ClassLoader classLoader, Map<String, Object> properties) {
        return ApplicationContext.builder(properties)
            .classLoader(classLoader)
            .properties(Map.of("micronaut.python.pool.enabled", false))
            .start();
    }

    private static Engine engine(ApplicationContext application) {
        return application.getBean(Engine.class, Qualifiers.byName(PYTHON));
    }

    /**
     * Hides the provider of the test classpath that is no bean.
     */
    private static final class GeneratedOnly extends ClassLoader {

        private GeneratedOnly() {
            super(GraalPyMainEngineTest.class.getClassLoader());
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            return name.endsWith(PythonFunctionalInterfaceProvider.class.getName()) ? Collections.emptyEnumeration() : super.getResources(name);
        }
    }
}
