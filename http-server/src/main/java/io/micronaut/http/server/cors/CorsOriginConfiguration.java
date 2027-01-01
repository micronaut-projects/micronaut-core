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
package io.micronaut.http.server.cors;

import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpMethod;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Stores configuration for CORS.
 *
 * @author James Kleeh
 * @author Graeme Rocher
 * @since 1.0
 */
public class CorsOriginConfiguration {
    /**
     * Constant to represent any value.
     */
    public static final List<String> ANY = Collections.singletonList("*");

    /**
     * Constant to represent any method.
     */
    public static final List<HttpMethod> ANY_METHOD = Collections.emptyList();

    /**
     * Default value for allow private network.
     */
    public static final boolean DEFAULT_ALLOW_PRIVATE_NETWORK = true;
    private List<String> allowedOrigins = Collections.emptyList();
    @Nullable
    private String allowedOriginsRegex;
    private final AtomicReference<Pattern> allowedOriginsPattern = new AtomicReference<>();
    private List<HttpMethod> allowedMethods = ANY_METHOD;
    private List<String> allowedHeaders = ANY;
    private List<String> exposedHeaders = Collections.emptyList();
    private boolean allowCredentials = false;
    private boolean allowPrivateNetwork = DEFAULT_ALLOW_PRIVATE_NETWORK;
    private Long maxAge = 1800L;

    /**
     * The allowed origins. By default there are none: any origin is allowed only if this is {@link #ANY}.
     *
     * @return The allowed origins
     */
    public List<String> getAllowedOrigins() {
        return allowedOrigins;
    }

    /**
     * Sets the allowed origins. Set {@code *} to allow any origin. If neither this nor
     * {@link #setAllowedOriginsRegex(String) a regular expression} is set, no origin is allowed.
     *
     * @param allowedOrigins The allow origins
     */
    public void setAllowedOrigins(@Nullable List<String> allowedOrigins) {
        if (allowedOrigins != null) {
            this.allowedOrigins = allowedOrigins;
        }
    }

    /**
     * @return a regular expression for matching Allowed Origins.
     */
    public Optional<String> getAllowedOriginsRegex() {
        if (allowedOriginsRegex == null || allowedOriginsRegex.equals(StringUtils.EMPTY_STRING)) {
            return Optional.empty();
        }
        return Optional.ofNullable(allowedOriginsRegex);
    }

    /**
     * Sets a regular expression for matching Allowed Origins.
     *
     * @param allowedOriginsRegex a regular expression for matching Allowed Origins.
     */
    public void setAllowedOriginsRegex(String allowedOriginsRegex) {
        this.allowedOriginsRegex = allowedOriginsRegex;
        this.allowedOriginsPattern.set(compileAllowedOriginsRegex(allowedOriginsRegex));
    }

    /**
     * The compiled allowed origins regular expression.
     *
     * @param regex The allowed origins regular expression, as returned by {@link #getAllowedOriginsRegex()}
     * @return The compiled regular expression
     */
    Pattern getAllowedOriginsPattern(String regex) {
        Pattern pattern = allowedOriginsPattern.get();
        // A subclass can override getAllowedOriginsRegex, so check that the precompiled pattern is still the one asked for
        if (pattern == null || !pattern.pattern().equals(regex)) {
            pattern = Pattern.compile(regex);
            allowedOriginsPattern.set(pattern);
        }
        return pattern;
    }

    @Nullable
    private static Pattern compileAllowedOriginsRegex(@Nullable String regex) {
        if (regex == null || regex.isEmpty()) {
            return null;
        }
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            // An invalid regular expression fails when a request is matched against it, not when it is configured
            return null;
        }
    }

    /**
     * @return The allowed methods
     */
    public List<HttpMethod> getAllowedMethods() {
        return allowedMethods;
    }

    /**
     * Sets the allowed methods.
     *
     * @param allowedMethods The allowed methods
     */
    public void setAllowedMethods(@Nullable List<HttpMethod> allowedMethods) {
        if (allowedMethods != null) {
            this.allowedMethods = allowedMethods;
        }
    }

    /**
     * @return The allowed headers
     */
    public List<String> getAllowedHeaders() {
        return allowedHeaders;
    }

    /**
     * Sets the allowed headers.
     *
     * @param allowedHeaders The allowed headers
     */
    public void setAllowedHeaders(@Nullable List<String> allowedHeaders) {
        if (allowedHeaders != null) {
            this.allowedHeaders = allowedHeaders;
        }
    }

    /**
     * @return The exposed headers
     */
    public List<String> getExposedHeaders() {
        return exposedHeaders;
    }

    /**
     * Sets the exposed headers.
     *
     * @param exposedHeaders The exposed headers
     */
    public void setExposedHeaders(@Nullable List<String> exposedHeaders) {
        if (exposedHeaders != null) {
            this.exposedHeaders = exposedHeaders;
        }
    }

    /**
     * @return Whether to allow credentials
     */
    public boolean isAllowCredentials() {
        return allowCredentials;
    }

    /**
     * Sets whether to allow credentials.
     *
     * @param allowCredentials The credentials
     */
    public void setAllowCredentials(boolean allowCredentials) {
        this.allowCredentials = allowCredentials;
    }

    /**
     * @return The max age. A value of -1 indicates no max age
     */
    public Long getMaxAge() {
        return maxAge;
    }

    /**
     * Sets the max age.
     *
     * @param maxAge The max age
     */
    public void setMaxAge(@Nullable Long maxAge) {
        if (maxAge == null) {
            this.maxAge = -1L;
        } else {
            this.maxAge = maxAge;
        }
    }

    /**
     * @return Whether to allow private network
     * @since 4.3.0
     */
    public boolean isAllowPrivateNetwork() {
        return allowPrivateNetwork;
    }

    /**
     * Sets whether to allow private network. Defaults to {@code #DEFAULT_ALLOW_PRIVATE_NETWORK}.
     *
     * @param allowPrivateNetwork Allow private network
     * @since 4.3.0
     */
    public void setAllowPrivateNetwork(boolean allowPrivateNetwork) {
        this.allowPrivateNetwork = allowPrivateNetwork;
    }
}
