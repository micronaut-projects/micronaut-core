/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.http.util;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpHeaders;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Utility class to work with {@link io.micronaut.http.HttpHeaders} or HTTP Headers.
 *
 * @author Sergio del Amo
 * @since 3.8.0
 */
public final class HttpHeadersUtil {
    private static final Charset DEFAULT_CHARSET = StandardCharsets.UTF_8;
    private static final String PROXY_HEADER_PREFIX = "proxy-";
    private static final String TE_TRAILERS = "trailers";
    private static final List<String> FORWARDING_HEADERS = List.of(
        HttpHeaders.FORWARDED,
        "X-Forwarded-For",
        "X-Forwarded-Proto",
        "X-Forwarded-Host",
        "X-Forwarded-Port",
        "X-Forwarded-Prefix"
    );
    /**
     * The headers a {@code Connection} option must not remove: how a message is framed and where
     * it is routed is not specific to one connection (RFC 9110, section 7.6.1), so a client cannot
     * name them as connection options to have them stripped from the message a proxy relays.
     */
    private static final List<String> MESSAGE_HEADERS = List.of(
        HttpHeaders.CONTENT_LENGTH,
        HttpHeaders.HOST
    );
    /**
     * The longest Accept-Language tag that is resolved to a {@link Locale}. Longer tags are
     * ignored, since the JDK caches per-locale data for every distinct tag it resolves.
     */
    private static final int MAX_LANGUAGE_TAG_LENGTH = 64;
    private static final int MAX_ACCEPT_LANGUAGE_RANGES = 32;
    private static final Supplier<Pattern> HEADER_MASK_PATTERNS = SupplierUtil.memoized(() ->
        Pattern.compile(".*(password|cred|cert|key|secret|token|auth|signat).*", Pattern.CASE_INSENSITIVE)
    );

    private HttpHeadersUtil() {

    }

    /**
     * Remove the hop-by-hop headers, as a proxy must before it relays a request or a response
     * (RFC 9110, section 7.6.1): {@code Connection} and the headers it lists, {@code Keep-Alive},
     * {@code Proxy-*}, {@code TE}, {@code Trailer}, {@code Transfer-Encoding} and
     * {@code Upgrade}. The forwarding headers ({@code Forwarded} and {@code X-Forwarded-*}) are
     * kept even when {@code Connection} lists them: a proxy writes them for the next hop itself.
     * {@code Content-Length} and {@code Host} are kept as well: they belong to the message rather
     * than to the connection, so a {@code Connection} option must not strip the length of a body
     * that is still relayed, nor the host the message is routed to.
     * {@code TE: trailers} is kept when {@code TE} lists it: the trailers of a
     * message travel with its body, so the next hop may send them.
     *
     * @param headers The headers to change
     * @since 5.3.0
     */
    @Experimental
    public static void stripHopByHopHeaders(MutableHttpHeaders headers) {
        boolean acceptsTrailers = acceptsTrailers(headers);
        for (String connection : headers.getAll(HttpHeaders.CONNECTION)) {
            int length = connection.length();
            int start = 0;
            while (start < length) {
                int comma = connection.indexOf(',', start);
                int end = comma < 0 ? length : comma;
                String name = connection.substring(start, end).trim();
                if (!name.isEmpty() && !isForwardingHeader(name) && !isMessageHeader(name)) {
                    headers.remove(name);
                }
                start = end + 1;
            }
        }
        headers.remove(HttpHeaders.CONNECTION);
        headers.remove(HttpHeaders.KEEP_ALIVE);
        headers.remove(HttpHeaders.TE);
        headers.remove(HttpHeaders.TRAILER);
        headers.remove(HttpHeaders.TRANSFER_ENCODING);
        headers.remove(HttpHeaders.UPGRADE);
        List<String> proxyHeaders = null;
        for (String name : headers.names()) {
            if (name.regionMatches(true, 0, PROXY_HEADER_PREFIX, 0, PROXY_HEADER_PREFIX.length())) {
                if (proxyHeaders == null) {
                    proxyHeaders = new ArrayList<>(2);
                }
                proxyHeaders.add(name);
            }
        }
        if (proxyHeaders != null) {
            for (String name : proxyHeaders) {
                headers.remove(name);
            }
        }
        if (acceptsTrailers) {
            headers.set(HttpHeaders.TE, TE_TRAILERS);
        }
    }

    private static boolean isForwardingHeader(String name) {
        for (String forwarding : FORWARDING_HEADERS) {
            if (forwarding.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMessageHeader(String name) {
        for (String message : MESSAGE_HEADERS) {
            if (message.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return Whether a {@code TE} header lists {@code trailers}, e.g.
     * {@code TE: gzip, trailers}, with or without a weight
     */
    private static boolean acceptsTrailers(HttpHeaders headers) {
        for (String te : headers.getAll(HttpHeaders.TE)) {
            int length = te.length();
            int start = 0;
            while (start < length) {
                int comma = te.indexOf(',', start);
                int end = comma < 0 ? length : comma;
                int weight = te.indexOf(';', start);
                int codingEnd = weight >= 0 && weight < end ? weight : end;
                int from = start;
                while (from < codingEnd && Character.isWhitespace(te.charAt(from))) {
                    from++;
                }
                int to = codingEnd;
                while (to > from && Character.isWhitespace(te.charAt(to - 1))) {
                    to--;
                }
                if (to - from == TE_TRAILERS.length() && te.regionMatches(true, from, TE_TRAILERS, 0, TE_TRAILERS.length())) {
                    return true;
                }
                start = end + 1;
            }
        }
        return false;
    }

    /**
     * Trace HTTP headers using the named logger and the standard masking policy.
     *
     * @param loggerName Logger name
     * @param httpHeaders HTTP headers
     * @since 5.2.14
     */
    public static void trace(String loggerName, HttpHeaders httpHeaders) {
        trace(LoggerFactory.getLogger(loggerName), httpHeaders);
    }

    /**
     * Trace HTTP Headers.
     *
     * @param log         Logger
     * @param httpHeaders HTTP Headers
     */
    public static void trace(Logger log,
                             HttpHeaders httpHeaders) {
        if (log.isTraceEnabled()) {
            trace(log, httpHeaders.names(), httpHeaders::getAll);
        }
    }

    /**
     * Trace HTTP Headers.
     *
     * @param log           Logger
     * @param names         HTTP Header names
     * @param getAllHeaders Function to get all the header values for a particular header name
     */
    public static void trace(Logger log,
                             Set<String> names,
                             Function<String, List<String>> getAllHeaders) {
        if (log.isTraceEnabled()) {
            names.forEach(name -> trace(log, name, getAllHeaders));
        }
    }

    /**
     * Trace HTTP Headers.
     *
     * @param log           Logger
     * @param namesSupplier HTTP Header names Provider
     * @param getAllHeaders Function to get all the header values for a particular header name
     */
    public static void trace(Logger log,
                             Supplier<Set<String>> namesSupplier,
                             Function<String, List<String>> getAllHeaders) {
        if (log.isTraceEnabled()) {
            trace(log, namesSupplier.get(), getAllHeaders);
        }
    }

    /**
     * Trace HTTP Headers.
     *
     * @param log           Logger
     * @param name          HTTP Header name
     * @param getAllHeaders Function to get all the header values for a particular header name
     */
    public static void trace(Logger log,
                             String name,
                             Function<String, List<String>> getAllHeaders) {
        boolean isMasked = HEADER_MASK_PATTERNS.get().matcher(name).matches();
        List<String> all = getAllHeaders.apply(name);
        if (all.size() > 1) {
            for (String value : all) {
                String maskedValue = isMasked ? mask(value) : value;
                log.trace("{}: {}", name, maskedValue);
            }
        } else if (!all.isEmpty()) {
            String maskedValue = isMasked ? mask(all.get(0)) : all.get(0);
            log.trace("{}: {}", name, maskedValue);
        }
    }

    @Nullable
    private static String mask(@Nullable String value) {
        if (value == null) {
            return null;
        }
        return "*MASKED*";
    }

    /**
     * Split an accept-x header and get the first component. If the header is {@code *} or its
     * first component is empty, return null.
     *
     * @param text The input header
     * @return The first part of the header, or {@code null} if the header is {@code *} or the first part is empty
     * @since 4.0.0
     */
    @Internal
    @Nullable
    public static String splitAcceptHeader(String text) {
        int len = text.length();
        if (len == 0 || (len == 1 && text.charAt(0) == '*')) {
            return null;
        }
        int end = 0;
        while (end < len && text.charAt(end) != ';' && text.charAt(end) != ',') {
            end++;
        }
        return end == 0 ? null : text.substring(0, end);
    }

    /**
     * Resolve the locale of an {@code Accept-Language} header. The default locale is returned if
     * the header is {@code *} or its first language tag is longer than the supported maximum.
     * The number of distinct locales is bounded: once many locales the JDK does not provide have
     * been seen, a new one resolves to the closest available locale.
     *
     * @param text The Accept-Language header value
     * @return The locale
     * @since 5.2.21
     */
    @Internal
    public static Locale parseAcceptLanguage(String text) {
        String part = splitAcceptHeader(text);
        if (part == null) {
            return Locale.getDefault();
        }
        if (part.length() > MAX_LANGUAGE_TAG_LENGTH) {
            return Locale.getDefault();
        }
        return BoundedLocales.INSTANCE.resolve(Locale.forLanguageTag(part));
    }

    /**
     * Parse the values of {@code Accept-Language} headers into the accepted languages, ordered by
     * descending quality. Languages of equal quality keep their order; ranges with a quality of
     * {@code 0}, the wildcard {@code *} and overly long tags are omitted, as are tags
     * without a language (such as malformed tags, which would otherwise resolve to
     * {@link Locale#ROOT}). At most the first {@value #MAX_ACCEPT_LANGUAGE_RANGES} ranges by quality
     * are considered.
     *
     * @param values The header values
     * @return The accepted languages
     * @since 5.3.0
     */
    public static List<Locale> parseAcceptLanguages(Iterable<? extends CharSequence> values) {
        List<Locale> locales = new ArrayList<>();
        List<HeaderElement> elements = HeaderElement.parseQualityOrderedList(values);
        int count = Math.min(elements.size(), MAX_ACCEPT_LANGUAGE_RANGES);
        for (HeaderElement element : elements.subList(0, count)) {
            String tag = element.value();
            if (tag.isEmpty() || tag.equals("*") || tag.length() > MAX_LANGUAGE_TAG_LENGTH) {
                continue;
            }
            Locale locale = Locale.forLanguageTag(tag);
            if (!locale.getLanguage().isEmpty()) {
                locales.add(BoundedLocales.INSTANCE.resolve(locale));
            }
        }
        return locales;
    }

    /**
     * Resolve the {@link Charset} to use for request identified by the Content-Type HTTP Header value and the Accept-Charset HTTP Header value.
     *
     * @param contentTypeHeaderValue   Content-Type HTTP Header Value
     * @param acceptCharsetHeaderValue Accept-Charset HTTP Header Value
     * @return A {@link Charset}
     * @since 4.8.8
     */
    public static Charset parseCharacterEncoding(@Nullable String contentTypeHeaderValue, @Nullable String acceptCharsetHeaderValue) {
        MediaType contentType = contentTypeHeaderValue == null ? null : MediaType.of(contentTypeHeaderValue);
        Charset charset = acceptCharsetHeaderValue != null ? parseAcceptCharset(acceptCharsetHeaderValue) : StandardCharsets.UTF_8;
        return parseCharacterEncoding(contentType, charset);
    }

    /**
     * Resolve the {@link Charset} to use for the request.
     *
     * @param contentType   ContenType
     * @param acceptCharset Accept Charset
     * @return An {@link Optional} of {@link Charset}
     * @since 4.8.8
     */
    public static Charset parseCharacterEncoding(@Nullable MediaType contentType,
                                                 Charset acceptCharset) {
        try {

            if (contentType != null) {
                String charset = contentType.getParametersMap().get(MediaType.CHARSET_PARAMETER);
                if (charset != null) {
                    try {
                        return Charset.forName(charset);
                    } catch (Exception e) {
                        return DEFAULT_CHARSET;
                    }
                }
            }
        } catch (UnsupportedCharsetException e) {
            return DEFAULT_CHARSET;
        }
        return acceptCharset;
    }

    /**
     *
     * @param acceptCharsetHeaderValue Accept-Charset HeaderValue
     * @return Accept Charset
     * @since 4.8.8
     */
    public static Charset parseAcceptCharset(String acceptCharsetHeaderValue) {
        String text = HttpHeadersUtil.splitAcceptHeader(acceptCharsetHeaderValue);
        if (text != null) {
            try {
                return Charset.forName(text);
            } catch (Exception ignored) {
                // an unknown or illegal charset falls back to the default
            }
        }
        return DEFAULT_CHARSET;
    }
}
