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
package io.micronaut.core.io.socket;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.net.InetAddress;
import java.util.Locale;

/**
 * The host names a browser can only resolve to the machine it runs on, and the parsing of a {@code Host} header
 * value into a comparable name. Shared by the host check of a server bound to a loopback address and the
 * development mode's access check, so that both accept the same names.
 *
 * @author Jonas Konrad
 * @since 5.3.0
 */
@Internal
public final class LoopbackHosts {

    private static final String DOT_LOCALHOST = "." + SocketUtils.LOCALHOST;
    private static final int IPV4_PARTS = 4;
    private static final int MAX_OCTET = 255;
    private static final int LOOPBACK_OCTET = 127;
    private static final int MAX_PORT_SUFFIX = 6;

    private LoopbackHosts() {
    }

    /**
     * Whether a host name is one of this machine's loopback names, which a browser resolves to this machine whatever
     * the DNS answers: {@code localhost} and its subdomains, the IPv4 loopback addresses {@code 127.0.0.0/8}, and the
     * IPv6 loopback address {@code [::1]} and the IPv4-mapped forms of the IPv4 ones. No name is resolved.
     *
     * @param name A host name as {@link #hostName(String)} returns it
     * @return Whether it is a loopback name
     */
    public static boolean isLoopbackName(String name) {
        if (name.equals(SocketUtils.LOCALHOST) || name.endsWith(DOT_LOCALHOST)) {
            return true;
        }
        if (name.startsWith("[")) {
            // an IPv6 literal. ofLiteral never resolves a name, unlike getByName, which would look up a value such as
            // "abc.de" in the DNS. An IPv4-mapped address is parsed to the IPv4 address it maps
            try {
                return InetAddress.ofLiteral(name.substring(1, name.length() - 1)).isLoopbackAddress();
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        return isIpv4Loopback(name);
    }

    /**
     * Whether a host name is the wildcard address, {@code 0.0.0.0} or {@code [::]}, which a server binds to but no
     * client names.
     *
     * @param name A host name as {@link #hostName(String)} returns it
     * @return Whether it is the wildcard address
     */
    public static boolean isWildcardName(String name) {
        try {
            String literal = name.startsWith("[") ? name.substring(1, name.length() - 1) : name;
            return InetAddress.ofLiteral(literal).isAnyLocalAddress();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isIpv4Loopback(String name) {
        String[] parts = name.split("\\.", -1);
        if (parts.length != IPV4_PARTS) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3 || !part.chars().allMatch(c -> c >= '0' && c <= '9') || Integer.parseInt(part) > MAX_OCTET) {
                return false;
            }
        }
        return Integer.parseInt(parts[0]) == LOOPBACK_OCTET;
    }

    /**
     * The host name of a {@code Host} value, without its port: lower case, without a trailing dot, an IPv6 address in
     * brackets. A bare IPv6 address, as a setting may give it, is put in brackets.
     *
     * @param host The value
     * @return The name, or null when the value is not a host
     */
    public static @Nullable String hostName(@Nullable String host) {
        if (host == null) {
            return null;
        }
        String value = host.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            if (end < 0 || end + 1 < value.length() && !isPort(value.substring(end + 1))) {
                return null;
            }
            String name = value.substring(0, end + 1);
            String address = name.substring(1, name.length() - 1);
            return address.indexOf(':') >= 0 && isIpv6Chars(address) ? name : null;
        }
        int colon = value.indexOf(':');
        if (colon >= 0) {
            if (value.indexOf(':', colon + 1) >= 0) {
                // a bare IPv6 address, as a setting gives it: never what a Host header carries
                return isIpv6Chars(value) ? "[" + value + "]" : null;
            }
            if (!isPort(value.substring(colon))) {
                return null;
            }
            value = value.substring(0, colon);
        }
        if (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty() || !value.chars().allMatch(c -> c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '.' || c == '_')) {
            return null;
        }
        return value;
    }

    private static boolean isIpv6Chars(String value) {
        return value.chars().allMatch(c -> Character.digit(c, 16) >= 0 || c == ':' || c == '.');
    }

    private static boolean isPort(String suffix) {
        return suffix.length() > 1 && suffix.length() <= MAX_PORT_SUFFIX && suffix.charAt(0) == ':'
            && suffix.substring(1).chars().allMatch(c -> c >= '0' && c <= '9');
    }
}
