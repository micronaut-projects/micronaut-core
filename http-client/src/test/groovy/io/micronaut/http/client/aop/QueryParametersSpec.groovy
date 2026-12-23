package io.micronaut.http.client.aop

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.exceptions.IntrospectionException
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Filter
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.filter.ClientFilterChain
import io.micronaut.http.filter.HttpClientFilter
import io.micronaut.runtime.server.EmbeddedServer
import org.reactivestreams.Publisher
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import jakarta.annotation.Nullable

class QueryParametersSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            'spec.name': 'QueryParametersSpec',
            'micronaut.server.netty.max-initial-line-length': 65536,
    ])

    @Shared
    ItunesClient client = embeddedServer.getApplicationContext().getBean(ItunesClient)

    void "test parameters retained when context path present"() {
        expect:
        client.search("Riverside").albums.size() == 2
    }

    void "test @QueryValue parameters are appended to the URL"() {
        expect:
        client.searchTwo("Riverside").albums.size() == 2
    }

    void "test client mappping URL parameters appended through a Map (served through #flavour)"() {
        expect:
        client.searchExplodedMap(flavour, [term: "Riverside"]).albums.size() == 2
        where:
        flavour << [ "pojo", "singlePojo", "list", "map" ]
    }

    @Issue('https://github.com/micronaut-projects/micronaut-core/issues/8338')
    void "test client mappping URL parameters appended through a Map does not modify the Map"() {
        when:
        // this modification is relatively benign, but if the user passed a Map.of, then trying to remove null leads to
        // an exception. Unfortunately we can't test with Map.of.
        def map = [term: "Riverside", foo: null]
        def result = client.searchExplodedMap("map", map)
        then:
        result.albums.size() == 2
        map.containsValue(null)
    }

    void "test client mappping multiple URL parameters appended through a Map (served through #flavour)"() {
        expect:
        client.searchExplodedMap(flavour, [term: ["Tool", 'Agnes Obel']]).albums.size() == 4
        where:
        flavour << [ "pojo", "list", "map" ]
    }

    void "test client mappping URL parameters appended through a List (served through #flavour)"() {
        expect:
        client.searchExplodedList(flavour, ["Tool", 'Riverside']).albums.size() == 3
        where:
        flavour << [ "pojo", "list", "map" ]
    }

    void "test client mappping URL parameters through singleton list (served through #flavour)"() {
        expect:
        client.searchExplodedList(flavour, ["Tool"]).albums.size() == 1
        where:
        flavour << [ "pojo", "singlePojo", "list", "map" ]
    }

    void "test client mappping URL parameters appended through a POJO (served through #flavour)"() {
        expect:
        client.searchExplodedSinglePojo(flavour, new SearchParams(term: "Agnes Obel")).albums.size() == 3
        where:
        flavour << [ "pojo", "singlePojo", "list", "map" ]
    }

    void "test client mappping URL parameters appended through a POJO with a list (served through #flavour)"() {
        when:
        client.searchExplodedPojo("list", new SearchParamsAsList(term: ["Tool", "Agnes Obel"]))

        then:
        thrown(IntrospectionException)
    }

    void "test client mappping URL parameters appended through an introspected POJO with a list"() {
        expect:
        client.searchExplodedIntrospectedPojo(flavour, new IntrospectedSearchParamsAsList(term: ["Tool", "Agnes Obel"])).albums.size() == 4

        where:
        flavour << [ "pojo", "list", "map" ]
    }

    void "test client mapping URL parameters appended through multiple POJOs"() {
        expect: ""
            client.searchExplodedMultiplePojos(new SearchParams(term: "Agnes Obel"), new SearchParams2(song: 'Citizen of Glass')).albums.size() == 1
    }

    void "test client mapping URL parameters appended through multiple optional POJOs"() {
        expect: ""
            client.searchExplodedMultipleOptionalPojos(null, null).albums.size() == 6
        and:
            client.searchExplodedMultipleOptionalPojos(new SearchParams(term: "Agnes Obel"), null).albums.size() == 3
        and:
            client.searchExplodedMultipleOptionalPojos(new SearchParams(term: "Agnes Obel"), new SearchParams2(song: 'Citizen of Glass')).albums.size() == 1
        and:
            client.searchExplodedMultipleOptionalPojos(null, new SearchParams2(song: 'Citizen of Glass')).albums.size() == 1
    }

    void "test query value with default value"() {
        given:
        HttpClient lowLevelClient = embeddedServer.getApplicationContext().createBean(HttpClient.class, embeddedServer.getURL())

        expect:
        client.searchDefault("Riverside").albums.size() == 2
        client.searchDefault(null).albums.size() == 1
        lowLevelClient.toBlocking().retrieve(HttpRequest.GET('/itunes/search-default'), SearchResult).albums.size() == 1

        when:
        lowLevelClient.toBlocking().retrieve(HttpRequest.GET('/itunes/search-exploded/list'), SearchResult)

        then:
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND // because null is returned

        when:
        lowLevelClient.toBlocking().retrieve(HttpRequest.GET('/itunes/search-exploded/map'), SearchResult)

        then:
        ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND // because null is returned

        when:
        lowLevelClient.toBlocking().retrieve(HttpRequest.GET('/itunes/search-exploded/pojo'), SearchResult)

        then:
        ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND // because null is returned

        cleanup:
        lowLevelClient.close()
    }

    void "test template query parameters are not dropped when extra query values are appended"() {
        given:
        def ids = (0..<1100).collect { String.valueOf(it) }

        when:
        String rawQuery = client.rawQuery(ids, "alice", "x")
        List<String> params = rawQuery.split('&') as List<String>

        then:
        params.count { it.startsWith('ids=') } == 1100
        params.contains('owner=alice')
        params.contains('extra=x')
    }

    void "test a client filter adding #name=#value keeps all existing parameters"() {
        given:
        def ids = (0..<1100).collect { String.valueOf(it) }

        when:
        String rawQuery = client.rawQueryFiltered(ids, "alice", "$name=$value")
        List<String> params = rawQuery.split('&') as List<String>

        then:
        params.count { it.startsWith('ids=') } == expectedIds
        params.findAll { it.startsWith('owner=') } == expectedOwner
        params.contains("$name=$value".toString())

        where:
        name     | value    | expectedIds | expectedOwner
        'apikey' | 'secret' | 1100        | ['owner=alice']
        'ids'    | 'x'      | 1101        | ['owner=alice']
        'owner'  | 'bob'    | 1100        | ['owner=alice', 'owner=bob']
    }

    void "test template literal query is still encoded when extra query values are appended"() {
        expect:
        client.rawQueryLiteral("x") == 'filter=a%7Cb&extra=x'
    }

    @Requires(property = 'spec.name', value = 'QueryParametersSpec')
    @Filter('/itunes/raw-query-filtered')
    static class AddQueryParameterFilter implements HttpClientFilter {
        @Override
        Publisher<? extends HttpResponse<?>> doFilter(MutableHttpRequest<?> request, ClientFilterChain chain) {
            String[] param = request.headers.get('X-Add-Param').split('=', 2)
            request.parameters.add(param[0], param[1])
            return chain.proceed(request)
        }
    }

    static class SearchParamsAsList {
        List<String> term // POJO parameters can bind request params to list fields
    }

    @Introspected
    static class IntrospectedSearchParamsAsList {
        List<String> term // POJO parameters can bind request params to list fields
    }

    @Introspected
    static class SearchParams {
        String term // Now, POJO parameters can bind request params to simple fields, too.
    }

    @Introspected
    static class SearchParams2 {
        String song // Now, POJO parameters can bind request params to multiple POJOs, too.
    }

    @Controller('/itunes')
    @Requires(property = 'spec.name', value = 'QueryParametersSpec')
    static class ItunesController {

        Map<String, List<String>> artists = [
                Riverside:["Out of Myself", "Second Life Syndrome"],
                Tool:["Undertow"],
                'Agnes Obel': ['Late Night Tales', 'Citizen of Glass', 'Philharmonics']]

        @Get("/search")
        SearchResult search(@QueryValue String term) {
            def albums = artists.get(term)
            if(albums) {
                return new SearchResult(albums: albums)
            }
        }

        @Get("/search-exploded/map{?params*}")
        SearchResult searchExploded1(@QueryValue Map<String, List<?>> params) {
            // Exploded parameters from query params come in as a map of lists (to accomodate "url?a=1&a=2")
            // We only use the first one
            def albums = (params.term ?: []).collectMany { artists.get(it) }
            if(albums) {
                return new SearchResult(albums: albums)
            }
        }

        @Get("/search-exploded/list{?term*}")
        SearchResult searchExploded2(@QueryValue List term) {
            // Yes, we get a list of terms, but we only use the first one
            def albums = (term ?: []).collectMany { artists.get(it) }
            if(albums) {
                return new SearchResult(albums: albums)
            }
        }

        @Get("/search-exploded/pojo{?params*}")
        SearchResult searchExploded3(@QueryValue SearchParamsAsList params) {
            // We get a POJO with a list of terms, but we only use the first one
            def albums = (params.term ?: []).collectMany { artists.getOrDefault(it, []) }
            if (albums) {
                return new SearchResult(albums: albums)
            }
        }

        @Get("/search-exploded/singlePojo{?params*}")
        SearchResult searchExploded4(@QueryValue SearchParams params) {
            // We get a POJO with a list of terms, but we only use the first one
            def albums = params.term?.with { artists.get(it) }
            if (albums) {
                return new SearchResult(albums: albums)
            }
        }

        @Get("/search-exploded/multipleExplodedPojos{?term*}{&song*}")
        SearchResult searchMultipleExplodedPojos(@QueryValue SearchParams term, @QueryValue SearchParams2 song) {
            // We get a POJO with terms and song
            def albums = term.term?.with { artists.get(it) }
            return new SearchResult(albums: albums.findAll { it.matches(song.song)})
        }

        @Get("/search-exploded/multipleOptionalExplodedPojos{?term*}{?song*}")
        SearchResult searchMultipleOptionalExplodedPojos(@QueryValue SearchParams term, @QueryValue SearchParams2 song) {
            // We get a POJO with terms and/or song
            def albums = term.term?.with { artists.get(it) } ?: artists.values().flatten()
            if (song?.song) {
                albums = albums.findAll { it.matches(song.song)}
            }
            return new SearchResult(albums: albums)
        }

        @Get("/raw-query")
        String rawQuery(HttpRequest<?> request) {
            // read the raw query: the server side decoder has its own parameter limit
            return request.uri.rawQuery
        }

        @Get("/raw-query-filtered")
        String rawQueryFiltered(HttpRequest<?> request) {
            return request.uri.rawQuery
        }

        @Get("/search-default")
        SearchResult searchDefault(@QueryValue(defaultValue = "Tool") String term) {
            def albums = artists.get(term)
            if(albums) {
                return new SearchResult(albums: albums)
            }
        }
    }


    @Client("/itunes")
    @Requires(property = 'spec.name', value = 'QueryParametersSpec')
    static interface ItunesClient {

        @Get("/search?limit=25&media=music&entity=album&term={term}")
        SearchResult search(String term)

        @Get("/search")
        SearchResult searchTwo(@QueryValue String term)

        @Get("/search-exploded/{flavour}{?params*}")
        SearchResult searchExplodedMap(String flavour, Map<String, ?> params)

        @Get("/search-exploded/{flavour}{?term*}")
        SearchResult searchExplodedList(String flavour, List<String> term)

        @Get("/search-exploded/{flavour}{?params*}")
        SearchResult searchExplodedSinglePojo(String flavour, SearchParams params)

        @Get("/search-exploded/multipleExplodedPojos{?term*}{&song*}")
        SearchResult searchExplodedMultiplePojos(SearchParams term, SearchParams2 song)

        @Get("/search-exploded/multipleOptionalExplodedPojos{?term*}{?song*}")
        SearchResult searchExplodedMultipleOptionalPojos(@Nullable SearchParams term, @Nullable SearchParams2 song)

        @Get("/search-exploded/{flavour}{?params*}")
        SearchResult searchExplodedPojo(String flavour, SearchParamsAsList params)

        @Get("/search-exploded/{flavour}{?params*}")
        SearchResult searchExplodedIntrospectedPojo(String flavour, IntrospectedSearchParamsAsList params)

        @Get("/raw-query{?ids*,owner}")
        String rawQuery(List<String> ids, String owner, @QueryValue("extra") String extra)

        @Get("/raw-query-filtered{?ids*,owner}")
        String rawQueryFiltered(List<String> ids, String owner, @Header('X-Add-Param') String addParam)

        @Get("/raw-query?filter=a|b")
        String rawQueryLiteral(@QueryValue("extra") String extra)

        @Get("/search-default")
        SearchResult searchDefault(@QueryValue(defaultValue = "Tool") String term)
    }

    static class SearchResult {
        List<String> albums
    }
}
