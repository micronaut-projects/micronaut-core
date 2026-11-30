/*
 * Copyright 2017-2026 original authors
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

import io.micronaut.core.annotation.Internal;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.LoopbackHostCheck;
import io.micronaut.http.server.netty.handler.OutboundAccess;
import io.micronaut.http.server.netty.handler.ProxyProtocolHandler;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ServerChannel;
import io.netty.channel.socket.DatagramChannel;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.jspecify.annotations.Nullable;

import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The {@link LoopbackHostCheck} of a request as it arrives, before anything of the server runs for it: its
 * {@link io.micronaut.http.context.event.HttpRequestReceivedEvent}, the handling of a request target or head that
 * cannot be read, the redirect to HTTPS, the filters and the routes.
 *
 * @author Jonas Konrad
 * @since 5.3.0
 */
@Internal
public final class NettyLoopbackHostCheck {

    private static final byte[] REFUSED = LoopbackHostCheck.REFUSED.getBytes(StandardCharsets.UTF_8);

    private NettyLoopbackHostCheck() {
    }

    /**
     * Answers a request to a listener bound to a loopback address whose host the listener does not answer.
     *
     * @param ctx The context of the request
     * @param request The request
     * @param body The body of the request, closed if the request is answered
     * @param outboundAccess The access to answer through
     * @param configuration The configuration of the server of the listener
     * @return Whether the request was answered, and nothing else is to be done for it
     */
    public static boolean refuse(ChannelHandlerContext ctx, HttpRequest request, CloseableByteBody body,
                                 OutboundAccess outboundAccess, HttpServerConfiguration configuration) {
        if (!configuration.isLoopbackHostCheck()) {
            return false;
        }
        Channel channel = ctx.channel();
        if (!LoopbackHostCheck.isLoopback(listenerAddress(channel)) || ProxyProtocolHandler.find(channel) != null) {
            // the connections of a PROXY protocol listener come from a proxy, not from a browser
            return false;
        }
        List<String> hosts = request.headers().getAll(HttpHeaderNames.HOST);
        HttpResponseStatus status;
        byte[] content;
        if (hosts.isEmpty() && request.decoderResult().isFailure()) {
            // the decoder drops the host of a request line or a head that is too long, which a page can send: such
            // a request is answered without the error handlers of the application, whose answer the page could read
            status = request.decoderResult().cause() instanceof TooLongFrameException
                ? HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE : HttpResponseStatus.BAD_REQUEST;
            content = new byte[0];
        } else if (LoopbackHostCheck.refuses(hosts, request.uri(), configuration)) {
            status = HttpResponseStatus.MISDIRECTED_REQUEST;
            content = REFUSED;
        } else {
            return false;
        }
        body.close();
        HttpHeaders headers = new DefaultHttpHeaders()
            .set(HttpHeaderNames.CACHE_CONTROL, HttpHeaderValues.NO_STORE)
            .set(HttpHeaderNames.CONTENT_LENGTH, content.length);
        if (content.length > 0) {
            headers.set(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=utf-8");
        }
        // a client that sent a host this listener does not answer does not reuse the connection
        outboundAccess.closeAfterWrite();
        outboundAccess.write(HttpVersion.HTTP_1_1, status, headers, content.length == 0
            ? NettyByteBodyFactory.empty()
            : new NettyByteBodyFactory(channel).adapt(Unpooled.wrappedBuffer(content)));
        return true;
    }

    /**
     * The address of the listener of a channel, as {@link NettyHttpRequest#getListenerAddress()} gives it.
     */
    private static @Nullable SocketAddress listenerAddress(Channel channel) {
        while (channel.parent() != null) {
            channel = channel.parent();
        }
        return channel instanceof ServerChannel || channel instanceof DatagramChannel ? channel.localAddress() : null;
    }
}
