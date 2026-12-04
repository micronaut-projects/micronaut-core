package io.micronaut.web.router.resource

import io.micronaut.core.io.ResourceResolver
import spock.lang.Specification
import spock.lang.Unroll

class StaticResourceResolverRequestSpec extends Specification {

    @Unroll
    void "the literal part of the mapping #mapping is #prefix"() {
        expect:
        StaticResourceResolver.literalPrefix(mapping) == prefix

        where:
        mapping                 | prefix
        '/**'                   | '/'
        '/intranet/**'          | '/intranet/'
        '/intranet/docs/*.html' | '/intranet/docs/'
        '/intranet/a?c/**'      | '/intranet/'
        '/intranet/{x}/**'      | '/intranet/'
        '/intranet/index.html'  | '/intranet/index.html'
    }

    @Unroll
    void "the request #rawPath (#decodedPath) resolves: #resolves"() {
        given:
        StaticResourceResolver resolver = new StaticResourceResolver(configurations())

        expect:
        resolver.resolveRequest(rawPath, decodedPath).isPresent() == resolves

        where:
        rawPath                  | decodedPath            | resolves
        '/intranet/index.html'   | '/intranet/index.html' | true
        '/intranet/'             | '/intranet/'           | true
        '/intranet'              | '/intranet'            | true
        '/intranet/%69ndex.html' | '/intranet/index.html' | true
        '/intranet/other'        | '/intranet/other'      | true
        '/%69ntranet/index.html' | '/intranet/index.html' | false
        '/%69ntranet'            | '/intranet'            | false
        '/intranet/%6Fther'      | '/intranet/other'      | false
        '/intran'                | '/intran'              | false
    }

    @Unroll
    void "a subclass resolves the request #rawPath (#decodedPath) when the raw path spells a matching mapping: #resolves"() {
        given:
        StaticResourceResolver resolver = new StaticResourceResolver(configurations()) {
            @Override
            Optional<URL> resolve(String resourcePath) {
                return super.resolve(resourcePath)
            }
        }

        expect:
        resolver.resolveRequest(rawPath, decodedPath).isPresent() == resolves

        where:
        rawPath                  | decodedPath            | resolves
        '/intranet/index.html'   | '/intranet/index.html' | true
        '/intranet/%69ndex.html' | '/intranet/index.html' | true
        '/%69ntranet/index.html' | '/intranet/index.html' | false
    }

    void "a subclass without mappings resolves the request itself"() {
        given:
        URL url = new URL('file:/index.html')
        StaticResourceResolver resolver = new StaticResourceResolver([]) {
            @Override
            Optional<URL> resolve(String resourcePath) {
                return resourcePath == '/intranet/index.html' ? Optional.of(url) : Optional.empty()
            }
        }

        expect:
        resolver.resolveRequest('/%69ntranet/index.html', '/intranet/index.html').get().url() == url
        !resolver.resolveRequest('/intranet/other.html', '/intranet/other.html').isPresent()
    }

    private static List<StaticResourceConfiguration> configurations() {
        ResourceResolver rr = new ResourceResolver()
        StaticResourceConfiguration root = new StaticResourceConfiguration(rr, null)
        root.setPaths(['classpath:public'])
        root.setMapping('/intranet/**')
        StaticResourceConfiguration other = new StaticResourceConfiguration(rr, null)
        other.setPaths(['classpath:other'])
        other.setMapping('/intranet/other/**')
        return [root, other]
    }
}
