package io.micronaut.web.router.resource

import io.micronaut.core.io.ResourceResolver
import spock.lang.Specification
import spock.lang.Unroll

class StaticResourceResolverRequestSpec extends Specification {

    @Unroll
    void "the mapping #mapping is spelled #spelled in a URI"() {
        expect:
        StaticResourceResolver.uriSpelling(mapping) == spelled

        where:
        mapping                  | spelled
        '/**'                    | '/**'
        '/intranet/**'           | '/intranet/**'
        '/team files/**'         | '/team%20files/**'
        '/100%/**'               | '/100%25/**'
        '/équipe/*.html'         | '/%C3%A9quipe/*.html'
        '{docs}'                 | '%7Bdocs%7D'
        'a?c'                    | 'a%3Fc'
    }

    @Unroll
    void "the raw path #rawPath spells the mapping #mapping: #matches"() {
        expect:
        StaticResourceResolver.matchesRawPath(mapping, rawPath) == matches

        where:
        mapping           | rawPath                       | matches
        '/intranet/**'    | '/intranet/a.txt'             | true
        '/intranet/**'    | '/intranet/%61.txt'           | false
        '/intranet/**'    | '/intranet/a.tx%74'           | false
        '/intranet/**'    | '/intranet/%2E%2E/a.txt'      | false
        '/intranet/**'    | '/intranet/a%7Eb.txt'         | false
        '/intranet/**'    | '/intranet/a%2Bb.txt'         | true
        '/intranet/**'    | '/intranet/a%40b.txt'         | true
        '/intranet/**'    | '/intranet/'                  | true
        '/assets/*'       | '/assets/'                    | true
        '/assets/*'       | '/assets'                     | false
        '/assets/*'       | '/assets/a.css'               | true
        '/assets/*.css'   | '/assets/'                    | false
        '/assets/*/x'     | '/assets/x/'                  | false
        '/intranet/**'    | '/intranet'                   | true
        '/intranet/**'    | '/%69ntranet/a.txt'           | false
        '/intranet/**'    | '/%2Fintranet/a.txt'          | false
        '/intranet/**'    | '/intranet%2Fa.txt'           | false
        '/intranet/**'    | '/intranet/a%2F..%2Fb.txt'    | false
        '/intranet/**'    | '/intranet/a%5Cb.txt'         | false
        '/intranet/**'    | '/intranet/%20a.txt'          | false
        '/intranet/**'    | '/intranet/%zz.txt'           | false
        '/files/?.txt'    | '/files/%C3%A9.txt'           | true
        '/files/?.txt'    | '/files/ab.txt'               | false
        '/files/*.txt'    | '/files/%61%62.txt'           | false
        '/files/*.txt'    | '/files/a.tx%74'              | false
        '/files/*.txt'    | '/files/%C3%A9.txt'           | true
        '/files/*.txt'    | '/files/a%2Fb.txt'            | false
        '/{docs}/**'      | '/%7Bdocs%7D/index.html'      | true
        '/{docs}/**'      | '/%7bdocs%7d/index.html'      | true
        '/{docs}/**'      | '/docs/index.html'            | false
        '/team files/**'  | '/team%20files/index.html'    | true
        '/team files/**'  | '/team+files/index.html'      | false
        '/100%/**'        | '/100%/index.html'           | true
        '/100%/**'        | '/100%25/index.html'         | true
        '/100%/**'        | '/100%2525/index.html'       | false
        '/100%/**'        | '/100%/%zz.html'             | false
        '/a/**/b/**'      | '/a/x/y/b/z'                  | true
        '/a/**/b/**'      | '/a/x/y/%62/z'                | false
    }

    void "the escapes of a raw path are upper cased"() {
        expect:
        StaticResourceResolver.normalizeEscapes('/%c3%a9quipe/a%2fb') == '/%C3%A9quipe/a%2Fb'
        StaticResourceResolver.normalizeEscapes('/plain') == '/plain'
        StaticResourceResolver.normalizeEscapes('/trailing%2') == '/trailing%2'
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
        '/intranet/%69ndex.html' | '/intranet/index.html' | false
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
        '/intranet/%69ndex.html' | '/intranet/index.html' | false
        '/%69ntranet/index.html' | '/intranet/index.html' | false
    }

    void "a subclass without mappings resolves only a request path that the decoding does not change"() {
        given:
        URL url = new URL('file:/index.html')
        StaticResourceResolver resolver = new StaticResourceResolver([]) {
            @Override
            Optional<URL> resolve(String resourcePath) {
                return resourcePath.endsWith('/index.html') ? Optional.of(url) : Optional.empty()
            }
        }

        expect:
        resolver.resolveRequest('/intranet/index.html', '/intranet/index.html').get().url() == url
        !resolver.resolveRequest('/%69ntranet/index.html', '/intranet/index.html').isPresent()
        !resolver.resolveRequest('/intranet/other.html', '/intranet/other.html').isPresent()
        !resolver.resolveRequest('/intranet/x/../index.html', '/intranet/x/../index.html').isPresent()
    }

    void "a trailing single wildcard mapping resolves the index page of its directory"() {
        given:
        StaticResourceConfiguration assets = new StaticResourceConfiguration(new ResourceResolver(), null)
        assets.setPaths(['classpath:public'])
        assets.setMapping('/assets/*')
        StaticResourceResolver resolver = new StaticResourceResolver([assets])

        expect:
        resolver.resolveRequest('/assets/', '/assets/').get().url().toString().endsWith('public/index.html')
        resolver.resolveRequest('/assets/index.html', '/assets/index.html').isPresent()
        !resolver.resolveRequest('/%61ssets/', '/assets/').isPresent()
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
        !resolver.resolveRequest('/%69ndex.html', '/index.html').isPresent()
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
        '/100%/**'        | 'classpath:team files'     | '/100%25/index.html'          | true
        '/*/team files/**' | 'classpath:nested'        | '/x/team%20files/index.html'  | true
        '/*/team files/**' | 'classpath:nested'        | '/x/t%65am%20files/index.html' | false
        '/*/team files/**' | 'classpath:nested'        | '/%78/team%20files/index.html' | false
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
