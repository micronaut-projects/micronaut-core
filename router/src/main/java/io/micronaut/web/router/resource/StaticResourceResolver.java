/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.web.router.resource;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.core.util.AntPathMatcher;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.PathMatcher;
import io.micronaut.core.util.StringUtils;
import org.jspecify.annotations.Nullable;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Resolves resources from a set of resource loaders.
 *
 * @author James Kleeh
 * @since 1.0
 */
public class StaticResourceResolver {
    /**
     * An empty resolver to use as a constant.
     */
    public static final StaticResourceResolver EMPTY = new StaticResourceResolver(Collections.emptyList()) {
        @Override
        public Optional<URL> resolve(String resourcePath) {
            return Optional.empty();
        }
    };

    private static final String INDEX_PAGE = "index.html";
    private final AntPathMatcher pathMatcher = PathMatcher.ANT;
    private volatile boolean responseOptions;
    private volatile Map<String, Mapping> resourceMappings; // NOSONAR java:S3077 a fresh map per update, never mutated once published

    /**
     * Default constructor.
     *
     * @param configurations The static resource configurations
     */
    StaticResourceResolver(List<StaticResourceConfiguration> configurations) {
        this.resourceMappings = mappingsOf(configurations);
        this.responseOptions = hasResponseOptions(resourceMappings);
    }

    /**
     * Replaces the mappings with the ones of the given configurations, which the factory does when
     * the {@code micronaut.router.static-resources} configuration changed.
     *
     * @param configurations The static resource configurations
     * @since 5.3.0
     */
    @Internal
    public void update(List<StaticResourceConfiguration> configurations) {
        Map<String, Mapping> mappings = mappingsOf(configurations);
        this.resourceMappings = mappings;
        this.responseOptions = hasResponseOptions(mappings);
    }

    /**
     * Whether a mapping serves pre-compressed siblings or caches its resources, so that a server
     * builds the responses of its resources with {@link #resolveResource(String)}.
     *
     * @return Whether a mapping has one of the options
     * @since 5.3.0
     */
    @Internal
    public boolean hasResponseOptions() {
        return responseOptions;
    }

    private static boolean hasResponseOptions(Map<String, Mapping> mappings) {
        for (Mapping mapping : mappings.values()) {
            if (mapping.preCompressed() != null || mapping.cache() != null) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Mapping> mappingsOf(List<StaticResourceConfiguration> configurations) {
        if (CollectionUtils.isEmpty(configurations)) {
            return Collections.emptyMap();
        }
        Map<String, Mapping> mappings = new LinkedHashMap<>();
        for (StaticResourceConfiguration config : configurations) {
            if (config.isEnabled()) {
                mappings.put(config.getMapping(), new Mapping(literalPrefix(config.getMapping()), config.getResourceLoaders(),
                    config.isPreCompressed() ? new PreCompressedResources() : null,
                    config.getCacheMaxEntries() > 0 ? new StaticResourceCache(config.getCacheMaxEntries(), config.getCacheMaxEntrySize()) : null));
            }
        }
        return mappings;
    }

    /**
     * Resolves a path to a URL.
     *
     * @param resourcePath The path to the resource
     * @return The optional URL
     */
    public Optional<URL> resolve(String resourcePath) {
        return resolveMapped(resourcePath).map(MappedResource::url);
    }

    /**
     * Resolves a path to the resource of the first mapping that has it, with what the server
     * needs to serve a pre-compressed sibling of it, see
     * {@link StaticResourceConfiguration#setPreCompressed(boolean)}.
     *
     * <p>A subclass is asked for the URL with {@link #resolve(String)}, which decides: a resource
     * other than the one of the mapping has no pre-compressed siblings, and is not cached.</p>
     *
     * @param resourcePath The path to the resource
     * @return The resource, if a mapping has it
     * @since 5.3.0
     */
    @Internal
    public Optional<MappedResource> resolveResource(String resourcePath) {
        if (getClass() == StaticResourceResolver.class) {
            return resolveMapped(resourcePath);
        }
        // the resolution of a subclass decides; the options of a mapping apply to the resource the
        // mapping resolves the path to
        Optional<URL> url = resolve(resourcePath);
        if (url.isEmpty()) {
            return Optional.empty();
        }
        String resolved = url.get().toExternalForm();
        Optional<MappedResource> mapped = resolveMapped(resourcePath).filter(resource -> resource.url().toExternalForm().equals(resolved));
        return mapped.isPresent() ? mapped : Optional.of(new MappedResource(new ResolvedResource(url.get(), false), null, null));
    }

    /**
     * Resolves the path of a request to the resource of the first mapping that has it, like
     * {@link #resolveResource(String)}. The literal part of a mapping, e.g. the server context path
     * and the directories before its first wildcard, must be spelled out in the raw path of the
     * request, as the router requires of the literal segments of a route: only the part of the path
     * that the wildcards of the mapping match is percent-decoded. A request whose raw path spells
     * the literal part of the mapping in another form, e.g. {@code /%69ntranet/a.txt} for the mapping
     * {@code /intranet/**}, resolves to no resource, so that the server does not serve a resource
     * on a path the filters and the security rules of the mapping do not see as that mapping's. A
     * literal character that a URI path cannot hold as it is, e.g. a space, is spelled
     * percent-encoded. For the same reason a path with a {@code .} or {@code ..} segment in the part
     * the wildcards match resolves to no resource. A subclass that resolves paths itself resolves a
     * path that the decoding changes only to the resource the mappings resolve the raw spelling to.
     *
     * @param rawPath     The raw, percent-encoded path of the request
     * @param decodedPath The percent-decoded path of the request
     * @return The resource, if a mapping has it
     * @since 5.3.1
     */
    @Internal
    public Optional<MappedResource> resolveRequest(String rawPath, String decodedPath) {
        if (getClass() == StaticResourceResolver.class) {
            return resolveMapped(rawPath, decodedPath);
        }
        // the resolution of a subclass decides. A path that the decoding changes resolves only to
        // the resource the mappings resolve the raw spelling of the path to: the subclass cannot
        // tell which part of the path its resolution took literally
        Optional<MappedResource> resolved = resolveResource(decodedPath);
        if (resolved.isEmpty() || rawPath.equals(decodedPath)) {
            return resolved;
        }
        String url = resolved.get().url().toExternalForm();
        Optional<MappedResource> spelled = resolveMapped(rawPath, decodedPath);
        return spelled.isPresent() && spelled.get().url().toExternalForm().equals(url) ? resolved : Optional.empty();
    }

    private Optional<MappedResource> resolveMapped(String resourcePath) {
        return resolveMapped(null, resourcePath);
    }

    private Optional<MappedResource> resolveMapped(@Nullable String rawPath, String resourcePath) {
        for (Map.Entry<String, Mapping> entry : resourceMappings.entrySet()) {
            List<ResourceLoader> loaders = entry.getValue().loaders();
            String mapping = entry.getKey();
            if (!loaders.isEmpty() && (rawPath == null || entry.getValue().spelledBy(rawPath)) && pathMatcher.matches(mapping, resourcePath)) {
                String path = pathMatcher.extractPathWithinPattern(mapping, resourcePath);
                if (rawPath != null && hasDotSegment(path)) {
                    // another spelling of a path the filters may see under another pattern
                    continue;
                }
                Optional<ResolvedResource> resource = resolveResource(loaders, path, INDEX_PAGE);
                if (resource.isPresent()) {
                    return Optional.of(new MappedResource(resource.get(), entry.getValue().preCompressed(), entry.getValue().cache()));
                }
            }
        }

        return Optional.empty();
    }

    /**
     * Resolves the path of a resource, relative to the base of the resource loaders, to a URL: the
     * first loader that has the resource provides it. An empty path is the index page, and a path
     * without an extension that no loader has, e.g. a directory, is tried with the index page
     * under it.
     *
     * @param loaders   The resource loaders, tried in order
     * @param path      The path of the resource, relative to the base of the loaders
     * @param indexPage The name of the index page, or {@code null} for none
     * @return The URL of the resource, if a loader has it
     * @since 5.3.0
     */
    @Internal
    public static Optional<URL> resolve(List<ResourceLoader> loaders, String path, @Nullable String indexPage) {
        return resolveResource(loaders, path, indexPage).map(ResolvedResource::url);
    }

    /**
     * Resolves the path of a resource like {@link #resolve(List, String, String)}, and tells
     * whether the URL is the index page of the path.
     *
     * @param loaders   The resource loaders, tried in order
     * @param path      The path of the resource, relative to the base of the loaders
     * @param indexPage The name of the index page, or {@code null} for none
     * @return The resource, if a loader has it
     * @since 5.3.0
     */
    @Internal
    public static Optional<ResolvedResource> resolveResource(List<ResourceLoader> loaders, String path, @Nullable String indexPage) {
        return resolveResource(loaders, path, indexPage, resource -> true);
    }

    /**
     * Resolves the path of a resource like {@link #resolveResource(List, String, String)}, taking
     * only the resources a predicate accepts: a resource it refuses, e.g. another spelling of the
     * path on a file system that ignores the case, is a miss, and the next location is tried.
     *
     * @param loaders    The resource loaders, tried in order
     * @param path       The path of the resource, relative to the base of the loaders
     * @param indexPage  The name of the index page, or {@code null} for none
     * @param acceptable Whether a resource of a loader is the resource
     * @return The resource, if a loader has one the predicate accepts
     * @since 5.3.0
     */
    @Internal
    public static Optional<ResolvedResource> resolveResource(List<ResourceLoader> loaders, String path, @Nullable String indexPage,
                                                             Predicate<? super ResolvedResource> acceptable) {
        if (path.startsWith("/")) {
            path = path.substring(1);
        }
        boolean root = StringUtils.isEmpty(path);
        if (root) {
            //A request to the root of the mapping
            if (indexPage == null) {
                return Optional.empty();
            }
            for (ResourceLoader loader : loaders) {
                Optional<ResolvedResource> resource = accepted(loader, indexPage, true, acceptable);
                if (resource.isPresent()) {
                    return resource;
                }
            }
            return Optional.empty();
        }
        String indexPath = null;
        if (!root && indexPage != null && path.indexOf('.', path.lastIndexOf('/') + 1) == -1) {
            // a path whose last segment has no extension may be a directory
            indexPath = (path.endsWith("/") ? path : path + "/") + indexPage;
        }
        for (ResourceLoader loader : loaders) {
            Optional<ResolvedResource> resource = accepted(loader, path, false, acceptable);
            if (resource.isPresent()) {
                return resource;
            }
            if (indexPath != null) {
                resource = accepted(loader, indexPath, true, acceptable);
                if (resource.isPresent()) {
                    return resource;
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<ResolvedResource> accepted(ResourceLoader loader, String path, boolean index,
                                                       Predicate<? super ResolvedResource> acceptable) {
        return loader.getResource(path).map(url -> new ResolvedResource(url, index, loader, path)).filter(acceptable);
    }

    /**
     * Whether a path has a {@code .} or {@code ..} segment.
     *
     * @param path The decoded path
     * @return Whether a segment of the path is a dot segment
     */
    static boolean hasDotSegment(String path) {
        int start = 0;
        while (start <= path.length()) {
            int end = path.indexOf('/', start);
            if (end == -1) {
                end = path.length();
            }
            String segment = path.substring(start, end).trim();
            if (segment.equals(".") || segment.equals("..")) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    /**
     * Matches the literal part of a mapping against the start of a raw request path, as the URI
     * spells it: a character that a URI path holds as it is must be the same character, and any
     * other character, e.g. a space or a character outside ASCII, its percent-encoded UTF-8
     * bytes, in either case of the hex digits.
     *
     * @param literal The literal part of a mapping
     * @param rawPath The raw request path
     * @return The length of the raw path that spells the literal, or {@code -1} if it does not
     */
    static int spelledLength(String literal, String rawPath) {
        int position = 0;
        int i = 0;
        while (i < literal.length()) {
            int codePoint = literal.codePointAt(i);
            i += Character.charCount(codePoint);
            if (position < rawPath.length() && rawPath.codePointAt(position) == codePoint) {
                position += Character.charCount(codePoint);
                continue;
            }
            if (codePoint < 128 && isPathCharacter((char) codePoint)) {
                // a URI path holds this character as it is: an encoded form is another spelling
                return -1;
            }
            for (byte b : new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8)) {
                if (position + 3 > rawPath.length() || rawPath.charAt(position) != '%'
                    || Character.digit(rawPath.charAt(position + 1), 16) != ((b >> 4) & 0xF)
                    || Character.digit(rawPath.charAt(position + 2), 16) != (b & 0xF)) {
                    return -1;
                }
                position += 3;
            }
        }
        return position;
    }

    /**
     * Whether a URI path holds a character as it is: the unreserved characters, the sub-delimiters,
     * {@code :}, {@code @} and {@code /}, see RFC 3986.
     *
     * @param c The character
     * @return Whether a URI path holds it unencoded
     */
    private static boolean isPathCharacter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
            || "-._~!$&'()*+,;=:@/".indexOf(c) >= 0;
    }

    /**
     * The literal part of a mapping: the whole mapping without wildcards, otherwise the mapping up to
     * the slash before its first wildcard, e.g. {@code /intranet/} of {@code /intranet/**}.
     *
     * @param mapping The mapping
     * @return The literal part of the mapping
     */
    static String literalPrefix(String mapping) {
        for (int i = 0; i < mapping.length(); i++) {
            char c = mapping.charAt(i);
            if (c == '*' || c == '?' || c == '{') {
                return mapping.substring(0, mapping.lastIndexOf('/', i) + 1);
            }
        }
        return mapping;
    }

    /**
     * A resolved resource.
     *
     * @param url    The URL of the resource
     * @param index  Whether it is the index page of the path, not the path itself
     * @param loader The loader that has the resource, or {@code null} if it is not known
     * @param path   The path of the resource for the loader, or {@code null} if it is not known
     * @since 5.3.0
     */
    @Internal
    public record ResolvedResource(URL url, boolean index, @Nullable ResourceLoader loader, @Nullable String path) {

        /**
         * @param url   The URL of the resource
         * @param index Whether it is the index page of the path, not the path itself
         */
        public ResolvedResource(URL url, boolean index) {
            this(url, index, null, null);
        }
    }

    /**
     * A resource of a mapping.
     *
     * @param resource      The resource
     * @param preCompressed The pre-compressed siblings of the mapping, or {@code null} if it does not serve them
     * @param cache         The in-memory cache of the mapping, or {@code null} for none
     * @since 5.3.0
     */
    @Internal
    public record MappedResource(ResolvedResource resource, @Nullable PreCompressedResources preCompressed,
                                 @Nullable StaticResourceCache cache) {

        /**
         * @return The URL of the resource
         */
        public URL url() {
            return resource.url();
        }
    }

    /**
     * @param literalPrefix The literal part of the mapping, see {@link #literalPrefix(String)}
     * @param loaders       The loaders of the mapping
     * @param preCompressed The pre-compressed siblings of the mapping, or {@code null} if it does not serve them
     * @param cache         The in-memory cache of the mapping, or {@code null} for none
     */
    private record Mapping(String literalPrefix, List<ResourceLoader> loaders, @Nullable PreCompressedResources preCompressed,
                           @Nullable StaticResourceCache cache) {

        /**
         * Whether a raw request path spells the literal part of the mapping as a URI spells it,
         * see {@link #spelledLength(String, String)}: the path starts with it, or is it without its
         * trailing slash, e.g. {@code /intranet} for the mapping {@code /intranet/**}.
         *
         * @param rawPath The raw, percent-encoded request path
         * @return Whether the path spells the literal part of the mapping
         */
        boolean spelledBy(String rawPath) {
            if (spelledLength(literalPrefix, rawPath) >= 0) {
                return true;
            }
            int length = literalPrefix.length();
            return length > 1 && literalPrefix.charAt(length - 1) == '/'
                && spelledLength(literalPrefix.substring(0, length - 1), rawPath) == rawPath.length();
        }
    }
}
