package io.micronaut.dev;

import io.micronaut.context.AbstractInitializableBeanDefinition;
import io.micronaut.context.AbstractInitializableBeanDefinitionAndReference;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanResolutionContext;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.dev.manifest.DevManifest;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * A bean definition of the parent tier compiled before 5.3.0, as in a published module, keeps the failure of its static
 * initializer as it was thrown, for as long as its class lives. The failure's backtrace holds the classes on the stack
 * that initialized the definition, so the first generation, whose main builds the context, must not be on it.
 */
class DefinitionFailureGenerationMemoryTest {

    private static final String COLLECTED = "generation 1 collected";
    private static final String REPORTED = "the failure is reported";

    @TempDir
    Path project;

    @Test
    void theFailureOfAPublishedDefinitionDoesNotKeepTheGenerationThatInitializedIt() throws Exception {
        // the definition is in the parent tier of the probe alone, not on the classpath of the other tests
        Path parentTier = project.resolve("parent-tier");
        Path services = Files.createDirectories(parentTier.resolve("META-INF/micronaut").resolve(BeanDefinitionReference.class.getName()));
        Files.createFile(services.resolve(PublishedDefinition.class.getName()));
        Path classpath = project.resolve("parent-tier.argfile");
        String path = System.getProperty("java.class.path") + File.pathSeparator + parentTier;
        Files.write(classpath, List.of("-cp", "\"" + path.replace("\\", "\\\\") + "\""));
        // with two processors the common pool has one worker, and the thread that builds the context, which runs the
        // application's main, reads the definitions itself
        ProbeJvm.assertPasses(Probe.class, project, REPORTED + System.lineSeparator() + COLLECTED,
            "@" + classpath, "-XX:ActiveProcessorCount=2");
    }

    /**
     * The bean of the definition, whose optional dependency is missing.
     */
    static final class Published {
    }

    /**
     * What the processor generated before 5.3.0 for a definition whose static initializer fails.
     */
    @SuppressWarnings("unused") // instantiated through its service entry
    public static final class PublishedDefinition extends AbstractInitializableBeanDefinitionAndReference<Published> {

        private static final Throwable FAILURE;

        static {
            Throwable failure = null;
            try {
                missing();
            } catch (Throwable e) {
                failure = e;
            }
            FAILURE = failure;
        }

        public PublishedDefinition() {
            super(Published.class, null, AnnotationMetadata.EMPTY_METADATA, null, null, null, null, Map.of(),
                AbstractInitializableBeanDefinition.PrecalculatedInfo.SINGLETON, null, null, FAILURE);
        }

        @Override
        public BeanDefinition<Published> load() {
            return this;
        }

        @Override
        public Published instantiate(BeanResolutionContext resolutionContext, BeanContext context) {
            throw new IllegalStateException("The definition fails as it is loaded");
        }

        private static void missing() {
            throw new NoClassDefFoundError("optional/Missing");
        }
    }

    /**
     * Runs an application, restarts it once, and reports whether the definition's failure is still reported and
     * whether the first generation was collected.
     */
    public static final class Probe {

        public static void main(String[] args) throws Exception {
            int status;
            try {
                status = run(Path.of(args[0]));
            } catch (Throwable e) {
                e.printStackTrace(System.out);
                status = 2;
            }
            System.out.flush();
            System.exit(status);
        }

        private static int run(Path project) throws Exception {
            Path src = Files.createDirectories(project.resolve("src/main/java/app"));
            Files.writeString(src.resolve("Application.java"), """
                package app;
                public class Application {
                    public static void main(String[] args) {
                        io.micronaut.runtime.Micronaut.build(args)
                            .properties(java.util.Map.of("spec.name", "DefinitionFailureGenerationMemoryTest", "micronaut.server.port", -1))
                            .mainClass(Application.class)
                            .start();
                    }
                }
                """);
            Files.write(project.resolve("cp.argfile"), List.of(System.getProperty("java.class.path").split(File.pathSeparator)));
            Path manifestFile = project.resolve("dev.properties");
            Files.writeString(manifestFile, """
                micronaut.dev.main-class=app.Application
                micronaut.dev.strategy=restart
                micronaut.dev.reloadable=build/classes
                micronaut.dev.compile-classpath=@cp.argfile
                micronaut.dev.processor-path=@cp.argfile
                micronaut.dev.sources.java=src/main/java
                micronaut.dev.compile.java.output=build/classes
                micronaut.dev.patch-in-place=false
                """);
            DevRuntime runtime = new MicronautDevMain().launch(DevManifest.load(manifestFile), new String[0]);
            try {
                WeakReference<ClassLoader> first = firstLoader(runtime);
                runtime.restart();
                ApplicationContext second = runtime.awaitGeneration(2, Duration.ofMinutes(2));
                try {
                    second.getBean(Published.class);
                    System.out.println("the definition did not fail");
                    return 1;
                } catch (BeanInstantiationException e) {
                    if (!e.getMessage().endsWith(": optional/Missing") || !(e.getCause() instanceof NoClassDefFoundError cause)
                        || !cause.getStackTrace()[0].getMethodName().equals("missing")) {
                        throw e;
                    }
                    System.out.println(REPORTED);
                }
                if (ProbeJvm.collected(first)) {
                    System.out.println(COLLECTED);
                    return 0;
                }
                System.out.println("generation 1 is still reachable");
                return 1;
            } finally {
                runtime.close();
            }
        }

        /**
         * A weak reference to the first generation's loader, taken in a frame of its own so that no local keeps it.
         */
        private static WeakReference<ClassLoader> firstLoader(DevRuntime runtime) {
            ApplicationContext context = runtime.context().orElseThrow();
            if (!context.isRunning()) {
                throw new IllegalStateException("the first generation did not start");
            }
            return new WeakReference<>(context.getClassLoader());
        }
    }
}
