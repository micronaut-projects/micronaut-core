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
package io.micronaut.http.client.netty;

import io.micronaut.core.annotation.Internal;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.util.ReferenceCountUtil;
import org.jspecify.annotations.Nullable;

/**
 * Rewrites the requests of a connection to an HTTP proxy in the
 * {@link io.micronaut.http.client.HttpProxyMode#FORWARD forward mode}: the
 * origin-form request target becomes the absolute-form of RFC 9112 section 3.2.2, e.g.
 * {@code GET http://example.com/path HTTP/1.1}, and the {@code Proxy-Authorization} header of
 * the configured proxy credentials is added. Sits right after the HTTP codec, so that it sees
 * the requests before they are encoded.
 * <p>
 * The client only writes origin-form targets. Any other target, e.g. one a customizer writes,
 * fails, rather than reaching the proxy with the credentials for a target the connection was
 * not made for. A request that asks to switch protocols fails too: the {@code Upgrade} header is
 * hop-by-hop, so the proxy would not pass it on. The client checks this before it acquires a
 * connection, but a proxy selector may have routed the request directly at that point, while a
 * pooled connection of the same target goes through the proxy. The credentials are not added to a {@code TRACE} request, whose response may
 * reflect them (RFC 9110 section 9.3.8).
 * <p>
 * The request is copied rather than changed, because the client may send the same request
 * again, e.g. on a retry, and the credentials of the proxy must not end up on it.
 *
 * @since 5.3.3
 */
@Internal
final class ForwardProxyRequestHandler extends ChannelOutboundHandlerAdapter {
    private static final int DEFAULT_HTTP_PORT = 80;

    /**
     * The scheme and authority of the target, e.g. {@code http://example.com:8080}.
     */
    private final String origin;
    /**
     * The value of the {@code Proxy-Authorization} header, or {@code null} to leave the header
     * of the request as it is.
     */
    @Nullable
    private final String proxyAuthorization;

    /**
     * @param origin             The scheme and authority of the target, see {@link #origin}
     * @param proxyAuthorization The value of the {@code Proxy-Authorization} header, or
     *                           {@code null} to leave the header of the request as it is
     */
    ForwardProxyRequestHandler(String origin, @Nullable String proxyAuthorization) {
        this.origin = origin;
        this.proxyAuthorization = proxyAuthorization;
    }

    /**
     * The scheme and authority of a plaintext target. The host is the one the request key was
     * parsed and checked as, so that the user info of the request URI never reaches the proxy.
     *
     * @param requestKey The target
     * @return The origin, e.g. {@code http://example.com:8080}
     */
    static String origin(NettyHttpClient.RequestKey requestKey) {
        StringBuilder builder = new StringBuilder("http://");
        String host = requestKey.getHost();
        if (host.indexOf(':') != -1 && !host.startsWith("[")) {
            // an IPv6 literal
            builder.append('[').append(host).append(']');
        } else {
            builder.append(host);
        }
        if (requestKey.getPort() != DEFAULT_HTTP_PORT) {
            builder.append(':').append(requestKey.getPort());
        }
        return builder.toString();
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (msg instanceof HttpRequest request) {
            String failure = null;
            if (!request.uri().startsWith("/")) {
                failure = "Cannot forward a request with the request target " + request.uri() + " to an HTTP proxy, only origin-form targets are supported";
            } else if (request.headers().contains(HttpHeaderNames.UPGRADE)) {
                failure = "Cannot send a request that asks to switch protocols through an HTTP proxy in the forward proxy mode, which only supports http requests over HTTP/1.1. Use the tunnel proxy mode instead";
            }
            if (failure != null) {
                ReferenceCountUtil.release(msg);
                promise.setFailure(new HttpClientException(failure));
                return;
            }
            msg = forward(request);
        }
        ctx.write(msg, promise);
    }

    /**
     * @param request The request to the target, with an origin-form request target
     * @return The request to send to the proxy
     */
    private HttpRequest forward(HttpRequest request) {
        String target = origin + request.uri();
        HttpHeaders headers = request.headers().copy();
        if (proxyAuthorization != null && !HttpMethod.TRACE.equals(request.method())) {
            headers.set(HttpHeaderNames.PROXY_AUTHORIZATION, proxyAuthorization);
        }
        if (request instanceof FullHttpRequest full) {
            // the copy takes over the content, which is released when it is written
            return new DefaultFullHttpRequest(full.protocolVersion(), full.method(), target, full.content(), headers, full.trailingHeaders().copy());
        }
        return new DefaultHttpRequest(request.protocolVersion(), request.method(), target, headers);
    }
}
