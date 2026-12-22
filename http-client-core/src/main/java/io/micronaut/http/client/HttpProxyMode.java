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
package io.micronaut.http.client;

/**
 * How the client sends requests through an HTTP proxy, see
 * {@link HttpClientConfiguration#getProxyMode()}. The mode applies to HTTP proxies only,
 * including those a {@link HttpClientConfiguration#getProxySelector() proxy selector} returns,
 * and not to SOCKS proxies.
 * <p>
 * [available in the Netty HTTP client].
 *
 * @since 5.3.4
 */
public enum HttpProxyMode {
    /**
     * Ask the proxy to open a tunnel to the target with a {@code CONNECT} request, and send the
     * requests through the tunnel as to the target itself. The default.
     */
    TUNNEL,
    /**
     * Send each request to the proxy, with the absolute URI of the target as the request target,
     * e.g. {@code GET http://example.com/path HTTP/1.1}, so that the proxy can read and change
     * it. The {@code Proxy-Authorization} header of the configured proxy credentials is added to
     * every request.
     * <p>
     * Only {@code http} requests over HTTP/1.1 are supported. A request to an {@code https}
     * target, a {@code ws} or {@code wss} websocket, a request that asks to switch protocols, or
     * an {@code http} request over HTTP/2 without TLS (h2c) fails when it would go through an HTTP
     * proxy in this mode. An HTTP/3 client rejects an {@code https} request to which a proxy
     * applies in both proxy modes.
     * <p>
     * The proxy routes the request by the absolute URI, and replaces a {@code Host} header that
     * names another authority, e.g. one the caller set explicitly. The proxy credentials are
     * part of every request but {@code TRACE}, so they appear in the wire log of the client when
     * it is enabled.
     */
    FORWARD,
}
