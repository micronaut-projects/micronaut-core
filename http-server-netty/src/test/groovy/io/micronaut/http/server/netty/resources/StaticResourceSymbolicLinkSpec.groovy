package io.micronaut.http.server.netty.resources

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assumptions
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/7935")
class StaticResourceSymbolicLinkSpec extends Specification {

    @TempDir
    Path tempDir

    Path data
    Path external

    void setup() {
        data = Files.createDirectory(tempDir.resolve("data"))
        external = Files.createDirectory(tempDir.resolve("external"))
        Files.writeString(data.resolve("hello.txt"), "data")
        Files.createDirectory(data.resolve("inside"))
        Files.writeString(data.resolve("inside/hello.txt"), "inside")
        Files.writeString(external.resolve("hello.txt"), "external")
        Files.writeString(tempDir.resolve("secret.txt"), "secret")
        try {
            Files.createSymbolicLink(external.resolve("secret.txt"), tempDir.resolve("secret.txt"))
            Files.createSymbolicLink(data.resolve("linked"), external)
            Files.createSymbolicLink(data.resolve("alias"), data.resolve("inside"))
        } catch (UnsupportedOperationException | IOException e) {
            Assumptions.abort("Symbolic links cannot be created here: " + e)
        }
    }

    void "a link that stays inside the directory is followed and one that leads outside is refused"() {
        when:
        Map<String, Object> result = get([
            'micronaut.router.static-resources.data.mapping': '/static/**',
            'micronaut.router.static-resources.data.paths'  : 'file:' + data
        ], ['/static/hello.txt', '/static/alias/hello.txt', '/static/linked/hello.txt'])

        then:
        result == [
            '/static/hello.txt'       : 'data',
            '/static/alias/hello.txt' : 'inside',
            '/static/linked/hello.txt': HttpStatus.NOT_FOUND
        ]
    }

    void "a linked directory outside is served when it is configured as a path of its own"() {
        when:
        Map<String, Object> result = get([
            'micronaut.router.static-resources.data.mapping'  : '/static/**',
            'micronaut.router.static-resources.data.paths'    : 'file:' + data,
            'micronaut.router.static-resources.linked.mapping': '/static/linked/**',
            'micronaut.router.static-resources.linked.paths'  : 'file:' + data.resolve("linked")
        ], ['/static/hello.txt', '/static/linked/hello.txt', '/static/linked/secret.txt'])

        then: 'the files of the link are served, but a link out of it is still refused'
        result == [
            '/static/hello.txt'        : 'data',
            '/static/linked/hello.txt' : 'external',
            '/static/linked/secret.txt': HttpStatus.NOT_FOUND
        ]
    }

    private static Map<String, Object> get(Map<String, Object> config, List<String> uris) {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer, config);
             HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)) {
            BlockingHttpClient blocking = client.toBlocking()
            return uris.collectEntries { uri ->
                try {
                    [uri, blocking.retrieve(uri)]
                } catch (HttpClientResponseException e) {
                    [uri, e.status]
                }
            }
        }
    }
}
