package io.micronaut.http.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.Order
import io.micronaut.core.order.Ordered
import io.micronaut.http.*
import io.micronaut.http.annotation.*
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.filter.*
import io.micronaut.runtime.server.EmbeddedServer
import org.reactivestreams.Publisher
import spock.lang.Specification
import java.util.concurrent.*

class ProbeBatch2HttpSpec extends Specification {
    static def log = new ConcurrentLinkedQueue()
    static String attempt(Closure c) { try { def v = c.call(); v instanceof byte[] ? 'bytes ' + new String(v) : (v == null ? 'NULL' : v.class.simpleName + ' ' + v) } catch (Throwable t) { "${t.class.simpleName}: ${t.message}" } }

    // raw server answering without Content-Type
    static ServerSocket raw(String body) {
        def ss = new ServerSocket(0)
        Thread.startDaemon { while (true) { try { def s = ss.accept(); Thread.startDaemon { s.withCloseable { def r = s.inputStream.newReader(); String l; def accept = ''; while ((l = r.readLine())) { if (l.toLowerCase().startsWith('accept:')) accept = l }; log.add(accept); s.outputStream << "HTTP/1.1 200 OK\r\nContent-Length: ${body.length()}\r\nConnection: close\r\n\r\n$body"; s.outputStream.flush() } } } catch (e) { break } } }
        ss
    }

    void "5978"() {
        given:
        def json = raw('{"name":"Fred"}'); def quoted = raw('"hello"'); def arr = raw('[{"name":"Fred"}]'); def txt = raw('OK')
        def ctx = ApplicationContext.run(['spec.name': 'ProbeBatch2HttpSpec', 'j': "http://localhost:$json.localPort".toString(), 'q': "http://localhost:$quoted.localPort".toString(), 'a': "http://localhost:$arr.localPort".toString()])
        def j = ctx.getBean(J); def q = ctx.getBean(Q); def a = ctx.getBean(A)
        println "PROBE 5978 pojo=${attempt { j.pojo() }} accept=$log"
        println "PROBE 5978 response=${attempt { j.response().body() }}"
        println "PROBE 5978 consumes=${attempt { j.consumes() }}"
        println "PROBE 5978 string=${attempt { j.string() }} bytes=${attempt { j.bytes() }} map=${attempt { j.map() }}"
        println "PROBE 5978 quoted string=${attempt { q.string() }}"
        println "PROBE 5978 list=${attempt { a.list() }}"
        println "PROBE 5978 mono=${attempt { reactor.core.publisher.Mono.from(j.mono()).block() }} flux=${attempt { reactor.core.publisher.Flux.from(a.flux()).collectList().block() }}"
        def low = ctx.createBean(HttpClient, new URL("http://localhost:$json.localPort")).toBlocking()
        println "PROBE 5978 low-level pojo=${attempt { low.retrieve(HttpRequest.GET('/'), Person) }} withAccept=${attempt { low.retrieve(HttpRequest.GET('/').accept(MediaType.APPLICATION_JSON_TYPE), Person) }} xmlAccept=${attempt { low.retrieve(HttpRequest.GET('/').accept(MediaType.APPLICATION_XML_TYPE), Person) }}"
        def lowT = ctx.createBean(HttpClient, new URL("http://localhost:$txt.localPort")).toBlocking()
        println "PROBE 5978 text body: exchange pojo=${attempt { lowT.exchange(HttpRequest.GET('/'), Person).body() }} map=${attempt { lowT.exchange(HttpRequest.GET('/'), Map).body() }} string=${attempt { lowT.retrieve('/') }}"
        ctx.close(); [json, quoted, arr]*.close()
        expect: true
    }

    void "12019"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ProbeBatch2HttpSpec'])
        def client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        log.clear()
        client.retrieve('/ord')
        println "PROBE 12019 order=$log"
        def r = server.applicationContext.getBean(io.micronaut.web.router.Router)
        println "PROBE 12019 orders=" + r.findFilters(HttpRequest.GET('/ord')).collect { it.toString().take(80) + '#' + (it instanceof Ordered ? it.order : '?') }
        server.close()
        expect: true
    }

    void "13584"() {
        given:
        def cases = [
          'nothing configured': [:],
          'enabled=false + config allows evil': ['micronaut.server.cors.enabled': false, 'micronaut.server.cors.configurations.x.allowed-origins': ['http://evil.com']],
          'enabled unset + config allows evil': ['micronaut.server.cors.configurations.x.allowed-origins': ['http://evil.com']],
          'enabled=true, no configurations': ['micronaut.server.cors.enabled': true],
          'enabled=true + config allows evil': ['micronaut.server.cors.enabled': true, 'micronaut.server.cors.configurations.x.allowed-origins': ['http://evil.com']],
          'enabled=true + misspelled key': ['micronaut.server.cors.enabled': true, 'micronaut.server.cors.configurations.x.allowed-origin': ['http://good.com']],
          'enabled=true + only methods': ['micronaut.server.cors.enabled': true, 'micronaut.server.cors.configurations.x.allowed-methods': ['GET']],
        ]
        cases['@CrossOrigin route, enabled unset'] = [:]
        ['loopback host': null, 'public host': 'example.org'].each { hn, host ->
            cases.each { k, v ->
                def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ProbeBatch2HttpSpec', 'micronaut.server.host': '0.0.0.0'] + v)
                def c = { boolean pre -> 
                    def s = new Socket('127.0.0.1', server.port)
                    s.outputStream << "${pre ? 'OPTIONS' : 'GET'} ${k.startsWith('@') ? '/ann' : '/ord'} HTTP/1.1\r\nHost: ${host ?: 'localhost:' + server.port}\r\nOrigin: http://evil.com\r\n${pre ? 'Access-Control-Request-Method: GET\r\n' : ''}Connection: close\r\n\r\n"
                    s.outputStream.flush(); def t = s.inputStream.text; s.close()
                    t.readLines()[0].split(' ')[1] + ' ACAO=' + (t.readLines().find { it.toLowerCase().startsWith('access-control-allow-origin') }?.split(': ')?.getAt(1))
                }
                println "PROBE 13584 [$hn] $k: GET ${c(false)} | preflight ${c(true)}"
                server.close()
            }
        }
        expect: true
    }

    @Introspected static class Person { String name; String toString() { "Person($name)" } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @Client('${j}') static interface J {
        @Get Person pojo()
        @Get HttpResponse<Person> response()
        @Get @Consumes(MediaType.APPLICATION_JSON) Person consumes()
        @Get String string()
        @Get byte[] bytes()
        @Get Map<String, Object> map()
        @Get @io.micronaut.core.async.annotation.SingleResult Publisher<Person> mono()
    }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @Client('${q}') static interface Q { @Get String string() }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @Client('${a}') static interface A { @Get List<Person> list(); @Get Publisher<Person> flux() }

    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @Controller('/ann') static class CA { @io.micronaut.http.server.cors.CrossOrigin('http://evil.com') @Get(produces = 'text/plain') String x() { 'x' } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @Controller('/ord') static class C { @Get(produces = 'text/plain') String x() { 'x' } }

    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @ServerFilter('/ord') static class AMethodDefault { @RequestFilter void f() { log.add('method-default') } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @ServerFilter('/ord') @Order(10) static class BMethod10 { @RequestFilter void f() { log.add('class-order10') } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @ServerFilter('/ord') @Order(-10) static class BMethodM10 { @RequestFilter void f() { log.add('class-order-10') } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @ServerFilter('/ord') static class CM { @RequestFilter @Order(5) void f() { log.add('method-order5') } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @ServerFilter('/ord') static class CO implements Ordered { int getOrder() { 7 }
        @RequestFilter void f() { log.add('iface-order7') } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @ServerFilter('/ord') static class CLow { @RequestFilter @Order(Ordered.LOWEST_PRECEDENCE) void f() { log.add('lowest') } }
    @Requires(property = 'spec.name', value = 'ProbeBatch2HttpSpec') @Filter('/ord') static class Legacy implements HttpServerFilter { Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> r, ServerFilterChain c) { log.add('legacy-default'); c.proceed(r) } }
}
