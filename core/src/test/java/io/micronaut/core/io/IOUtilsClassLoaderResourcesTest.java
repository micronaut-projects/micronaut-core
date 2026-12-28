package io.micronaut.core.io;

import io.micronaut.core.util.NativeImageUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link IOUtils#getClassLoaderResources(ClassLoader, String)} on the JVM and, with the image code property set,
 * as at image run time. The native image answer, the resources of the image alone, is simulated by a parent class
 * loader that answers with a {@code resource:} URL.
 */
class IOUtilsClassLoaderResourcesTest {

    private static final String NAME = "META-INF/services/example.Service";
    private static final URLStreamHandler NO_CONNECTION = new URLStreamHandler() {
        @Override
        protected URLConnection openConnection(URL u) throws IOException {
            throw new IOException("not opened in this test");
        }
    };

    @TempDir
    Path parentDir;

    @TempDir
    Path childDir;

    private String previousImageCode;

    @AfterEach
    void restoreImageCode() {
        if (previousImageCode == null) {
            System.clearProperty(NativeImageUtils.PROPERTY_IMAGE_CODE_KEY);
        } else {
            System.setProperty(NativeImageUtils.PROPERTY_IMAGE_CODE_KEY, previousImageCode);
        }
    }

    @Test
    void onTheJvmTheAnswerOfTheClassLoaderIsReturned() throws IOException {
        URL imageResource = imageResource();
        ClassLoader loader = new FixedAnswerClassLoader(List.of(imageResource));
        assertEquals(List.of(imageResource), Collections.list(IOUtils.getClassLoaderResources(loader, NAME)));
    }

    @Test
    void atImageRunTimeAnAnswerWithoutAnImageResourceIsReturned() throws IOException {
        URL child = write(childDir);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {childDir.toUri().toURL()}, new FixedAnswerClassLoader(List.of()))) {
            runAsImage();
            assertEquals(List.of(child), Collections.list(IOUtils.getClassLoaderResources(loader, NAME)));
        }
    }

    @Test
    void atImageRunTimeTheResourcesOfTheUrlClassLoadersAreAddedToAnImageAnswerParentsFirst() throws IOException {
        URL imageResource = imageResource();
        URL parent = write(parentDir);
        URL child = write(childDir);
        try (URLClassLoader parentLoader = new URLClassLoader(new URL[] {parentDir.toUri().toURL()}, new FixedAnswerClassLoader(List.of(imageResource)));
             URLClassLoader childLoader = new URLClassLoader(new URL[] {childDir.toUri().toURL()}, parentLoader)) {
            runAsImage();
            // on the JVM the class loaders already list their resources: each one is listed once
            assertEquals(externalForms(List.of(imageResource, parent, child)),
                externalForms(Collections.list(IOUtils.getClassLoaderResources(childLoader, NAME))));
        }
    }

    @Test
    void atImageRunTimeASubclassOfUrlClassLoaderKeepsItsOwnAnswer() throws IOException {
        URL imageResource = imageResource();
        write(childDir);
        try (URLClassLoader loader = new ParentOnlyClassLoader(childDir.toUri().toURL(), new FixedAnswerClassLoader(List.of(imageResource)))) {
            runAsImage();
            assertEquals(List.of(imageResource), Collections.list(IOUtils.getClassLoaderResources(loader, NAME)));
        }
    }

    private void runAsImage() {
        previousImageCode = System.getProperty(NativeImageUtils.PROPERTY_IMAGE_CODE_KEY);
        System.setProperty(NativeImageUtils.PROPERTY_IMAGE_CODE_KEY, NativeImageUtils.PROPERTY_IMAGE_CODE_VALUE_RUNTIME);
    }

    private static URL imageResource() throws IOException {
        return URL.of(URI.create("resource:/" + NAME), NO_CONNECTION);
    }

    private static URL write(Path dir) throws IOException {
        Path file = dir.resolve(NAME);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "example.Provider\n");
        return file.toUri().toURL();
    }

    private static List<String> externalForms(List<URL> urls) {
        List<String> forms = new ArrayList<>();
        for (URL url : urls) {
            forms.add(url.toExternalForm());
        }
        return forms;
    }

    /**
     * A class loader that answers every lookup of {@link #NAME} with the same resources, as the image does.
     */
    private static final class FixedAnswerClassLoader extends ClassLoader {

        private final List<URL> answer;

        FixedAnswerClassLoader(List<URL> answer) {
            super(null);
            this.answer = answer;
        }

        @Override
        public Enumeration<URL> getResources(String name) {
            return NAME.equals(name) ? Collections.enumeration(answer) : Collections.emptyEnumeration();
        }
    }

    /**
     * A class loader that asks only its parent for its resources.
     */
    private static final class ParentOnlyClassLoader extends URLClassLoader {

        ParentOnlyClassLoader(URL url, ClassLoader parent) {
            super(new URL[] {url}, parent);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            return getParent().getResources(name);
        }
    }
}
