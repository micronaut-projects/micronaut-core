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

    void "a subclass without mappings resolves only a request path that the decoding does not change"() {
        given:
        URL url = new URL('file:/index.html')
        StaticResourceResolver resolver = new StaticResourceResolver([]) {
            @Override
            Optional<URL> resolve(String resourcePath) {
                return resourcePath == '/intranet/index.html' ? Optional.of(url) : Optional.empty()
            }
        }

        expect:
        resolver.resolveRequest('/intranet/index.html', '/intranet/index.html').get().url() == url
        !resolver.resolveRequest('/%69ntranet/index.html', '/intranet/index.html').isPresent()
        !resolver.resolveRequest('/intranet/other.html', '/intranet/other.html').isPresent()
    }

    void "a subclass does not resolve a path spelled for a broader mapping to the resource of a narrower one"() {
        given:
        ResourceResolver rr = new ResourceResolver()
        StaticResourceConfiguration narrow = new StaticResourceConfiguration(rr, null)
        narrow.setPaths(['classpath:public'])
        narrow.setMapping('/intranet/**')
        StaticResourceConfiguration broad = new StaticResourceConfiguration(rr, null)
        broad.setPaths(['classpath:other'])
        broad.setMapping('/**')
        StaticResourceResolver resolver = new StaticResourceResolver([narrow, broad]) {
            @Override
            Optional<URL> resolve(String resourcePath) {
                return super.resolve(resourcePath)
            }
        }

        expect:
        resolver.resolveRequest('/intranet/index.html', '/intranet/index.html').get().url().toString().endsWith('public/index.html')
        !resolver.resolveRequest('/%69ntranet/index.html', '/intranet/index.html').isPresent()
        resolver.resolveRequest('/%69ndex.html', '/index.html').get().url().toString().endsWith('other/index.html')
    }

    @Unroll
    void "the mapping #mapping is spelled by #rawPath: #resolves"() {
        given:
        ResourceResolver rr = new ResourceResolver()
        StaticResourceConfiguration config = new StaticResourceConfiguration(rr, null)
        config.setPaths([paths])
        config.setMapping(mapping)
        StaticResourceResolver resolver = new StaticResourceResolver([config])

        expect:
        resolver.resolveRequest(rawPath, URI.create(rawPath).getPath()).isPresent() == resolves

        where:
        mapping           | paths                      | rawPath                       | resolves
        '/team files/**'  | 'classpath:team files'     | '/team%20files/index.html'    | true
        '/team files/**'  | 'classpath:team files'     | '/team%20files'               | true
        '/team files/**'  | 'classpath:team files'     | '/t%65am%20files/index.html'  | false
        '/équipe/**'      | 'classpath:team files'     | '/%C3%A9quipe/index.html'     | true
        '/équipe/**'      | 'classpath:team files'     | '/%c3%a9quipe/index.html'     | true
        '/équipe/**'      | 'classpath:team files'     | '/%C3%A9quip%65/index.html'   | false
        '/équipe/**'      | 'classpath:team files'     | '/%C3%A8quipe/index.html'     | false
        '/intranet/**'    | 'classpath:public'         | '/intranet/x/../index.html'   | false
        '/intranet/**'    | 'classpath:public'         | '/intranet/x/%2e%2e/index.html' | false
        '/intranet/**'    | 'classpath:public'         | '/intranet/./index.html'      | false
    }

    void "a dot segment is a single or double dot"() {
        expect:
        StaticResourceResolver.hasDotSegment('a/../b')
        StaticResourceResolver.hasDotSegment('./b')
        StaticResourceResolver.hasDotSegment('a/..')
        !StaticResourceResolver.hasDotSegment('a/.well-known/b')
        !StaticResourceResolver.hasDotSegment('a/b..c')
        !StaticResourceResolver.hasDotSegment('')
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
