package io.micronaut.http.server.netty

import io.micronaut.http.server.HttpServerConfiguration
import io.netty.buffer.Unpooled
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.multipart.Attribute
import io.netty.handler.codec.http.multipart.HttpPostStandardRequestDecoder
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class MicronautHttpDataSpec extends Specification {
    def 'add to chunk'(def threshold) {
        given:
        def cfg = new HttpServerConfiguration.MultipartConfiguration()
        cfg.mixed = true
        cfg.threshold = threshold
        def data = new MicronautHttpData.Factory(cfg, StandardCharsets.UTF_8).createAttribute("")

        when:
        data.addContent(Unpooled.wrappedBuffer("foo".bytes), false)
        data.addContent(Unpooled.wrappedBuffer("bar".bytes), true)
        def chunk1 = data.pollChunk()
        then:
        chunk1.claim().toString(StandardCharsets.UTF_8) == "foobar"

        cleanup:
        data.release()

        where:
        threshold << [0, 4, 1000]
    }

    def 'url encoded attribute is decoded by the netty decoder'(def threshold, boolean split) {
        given:
        def cfg = new HttpServerConfiguration.MultipartConfiguration()
        cfg.mixed = true
        cfg.threshold = threshold
        def factory = new MicronautHttpData.Factory(cfg, StandardCharsets.UTF_8)
        def request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/")
        def decoder = new HttpPostStandardRequestDecoder(factory, request, StandardCharsets.UTF_8)

        when:
        if (split) {
            decoder.offer(new DefaultHttpContent(Unpooled.wrappedBuffer("name=Fred+Flint".bytes)))
            decoder.offer(new DefaultLastHttpContent(Unpooled.wrappedBuffer("stone%21&age=45".bytes)))
        } else {
            decoder.offer(new DefaultLastHttpContent(Unpooled.wrappedBuffer("name=Fred+Flintstone%21&age=45".bytes)))
        }
        def name = (Attribute) decoder.getBodyHttpData("name")
        def age = (Attribute) decoder.getBodyHttpData("age")

        then:
        name.getString(StandardCharsets.UTF_8) == "Fred Flintstone!"
        age.getString(StandardCharsets.UTF_8) == "45"

        cleanup:
        decoder.destroy()

        where:
        [threshold, split] << [[0, 4, 1000], [false, true]].combinations()
    }
}
