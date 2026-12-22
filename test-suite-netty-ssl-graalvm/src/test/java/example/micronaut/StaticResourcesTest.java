package example.micronaut;

import io.micronaut.context.annotation.Property;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.core.io.scan.ClassPathResourceLoader;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A native image has no file system or jar behind its resources, so the resource loader has to tell files and
 * directories apart by their names.
 */
@MicronautTest
@Property(name = "micronaut.router.static-resources.test.paths", value = "classpath:static-resources")
@Property(name = "micronaut.router.static-resources.test.mapping", value = "/static/**")
class StaticResourcesTest {

    @Inject
    EmbeddedServer server;

    @Inject
    ClassPathResourceLoader resourceLoader;

    @Test
    void testDirectoryWithADotIsNotListed() throws IOException {
        assertEquals(404, open("/static/v1.0").getResponseCode());
        assertEquals(404, open("/static/v1.0/").getResponseCode());
    }

    @Test
    void testFileInADirectoryWithADot() throws IOException {
        assertEquals("Release notes", read("/static/v1.0/notes.txt"));
    }

    @Test
    void testFileWithoutADot() throws IOException {
        assertEquals("License text", read("/static/LICENSE"));
    }

    @Test
    void testResourceStreams() throws IOException {
        ResourceLoader loader = resourceLoader.forBase("classpath:static-resources");

        try (InputStream in = loader.getResourceAsStream("LICENSE").orElseThrow()) {
            assertEquals("License text", new String(in.readAllBytes(), StandardCharsets.UTF_8).trim());
        }
        assertTrue(loader.getResourceAsStream("v1.0").isEmpty());
    }

    private HttpURLConnection open(String path) throws IOException {
        return (HttpURLConnection) URI.create(server.getURL() + path).toURL().openConnection();
    }

    private String read(String path) throws IOException {
        HttpURLConnection connection = open(path);
        assertEquals(200, connection.getResponseCode());
        try (InputStream in = connection.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
    }
}
