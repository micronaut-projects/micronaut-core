/*
 * Copyright 2017-2024 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.server.netty;

import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.micronaut.http.netty.cookies.NettyCookie;
import io.micronaut.http.server.HttpServerConfiguration;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NettyHttpRequestSerializedCookieTest {

    @Test
    void deserializedCookieReachesTheRequestHeader() throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        try {
            NettyHttpRequest<Object> request = new NettyHttpRequest<>(
                new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/foo"),
                NettyByteBodyFactory.empty(),
                channel.pipeline().firstContext(),
                ConversionService.SHARED,
                new HttpServerConfiguration()
            );

            MutableHttpRequest<Object> mutated = request.mutate().cookie(serializeAndDeserialize(new NettyCookie("SID", "one")));

            assertEquals("SID=one", mutated.getHeaders().get(HttpHeaders.COOKIE));
            request.release();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static Cookie serializeAndDeserialize(Cookie cookie) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(cookie);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (Cookie) in.readObject();
        }
    }
}
