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
package io.micronaut.context.python.netty;

import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnixDomainSocketAddress;
import java.net.UnknownHostException;
import java.util.List;

/**
 * Socket address conversion and family-matching helpers for the Netty Python event loop.
 */
final class NettyPythonAddresses {
    private static final String INET = "inet";
    private static final String INET6 = "inet6";

    private NettyPythonAddresses() {
    }

    /**
     * Whether an address belongs to the family asyncio asked for: {@code inet}, {@code inet6} or empty for any.
     *
     * @param address The resolved socket address
     * @param family The requested family
     * @return Whether the address matches the family
     */
    static boolean matchesFamily(InetSocketAddress address, String family) {
        return switch (family) {
            case INET -> address.getAddress() instanceof Inet4Address;
            case INET6 -> address.getAddress() instanceof Inet6Address;
            default -> true;
        };
    }

    static InetSocketAddress wildcardAddress(int port, String family) {
        try {
            return switch (family) {
                case INET -> new InetSocketAddress(InetAddress.getByName("0.0.0.0"), port);
                case INET6 -> new InetSocketAddress(InetAddress.getByName("::"), port);
                default -> new InetSocketAddress(port);
            };
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    static InetAddress wildcardOf(InetSocketAddress remote) {
        try {
            return remote.getAddress() instanceof Inet6Address ? InetAddress.getByName("::") : InetAddress.getByName("0.0.0.0");
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    /*
     * Python asyncio datagram addresses use tuple-like values, while Netty uses
     * SocketAddress variants. Keep conversion small and explicit so unsupported
     * address shapes fail before Netty writes a packet to an unintended target.
     */
    static @Nullable InetSocketAddress toSocketAddress(@Nullable Object address) {
        if (address == null) {
            return null;
        }
        if (address instanceof InetSocketAddress socketAddress) {
            return socketAddress;
        }
        if (address instanceof Value value) {
            if (value.isNull()) {
                return null;
            }
            if (value.hasArrayElements() && value.getArraySize() >= 2) {
                int scopeId = value.getArraySize() >= 4 ? value.getArrayElement(3).asInt() : 0;
                return toSocketAddress(value.getArrayElement(0).asString(), value.getArrayElement(1).asInt(), scopeId);
            }
        }
        if (address instanceof Object[] values && values.length >= 2) {
            int scopeId = values.length >= 4 ? ((Number) values[3]).intValue() : 0;
            return toSocketAddress(values[0].toString(), ((Number) values[1]).intValue(), scopeId);
        }
        if (address instanceof List<?> values && values.size() >= 2) {
            // a Python tuple or list arrives as a list proxy, not as a Value
            int scopeId = values.size() >= 4 ? ((Number) values.get(3)).intValue() : 0;
            return toSocketAddress(values.get(0).toString(), ((Number) values.get(1)).intValue(), scopeId);
        }
        throw new IllegalArgumentException("Unsupported datagram address: " + address);
    }

    /**
     * An asyncio IPv6 address is {@code (host, port, flowinfo, scope_id)}: a scope on a literal
     * address is kept, a name goes to the resolver.
     *
     * @param host The host string
     * @param port The port number
     * @param scopeId The IPv6 scope id
     * @return The socket address
     */
    static InetSocketAddress toSocketAddress(String host, int port, int scopeId) {
        if (scopeId != 0) {
            try {
                InetAddress literal = InetAddress.getByName(host);
                if (literal instanceof Inet6Address inet6Address) {
                    return new InetSocketAddress(Inet6Address.getByAddress(null, inet6Address.getAddress(), scopeId), port);
                }
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("A scope id needs an IPv6 literal, not " + host, e);
            }
        }
        return InetSocketAddress.createUnresolved(host, port);
    }

    static @Nullable InetSocketAddress toUnresolvedSocketAddress(@Nullable String host, int port) {
        if (host == null || port < 0) {
            return null;
        }
        return InetSocketAddress.createUnresolved(host, port);
    }

    static Object[] toPythonAddress(InetSocketAddress address) {
        // asyncio's shape: (host, port) for IPv4, (host, port, flowinfo, scope_id) for IPv6
        if (address.getAddress() instanceof Inet6Address inet6Address) {
            // the host without its "%scope": the scope is the fourth element, as asyncio has it
            String host;
            try {
                host = InetAddress.getByAddress(inet6Address.getAddress()).getHostAddress();
            } catch (UnknownHostException e) {
                host = inet6Address.getHostAddress();
            }
            return new Object[] {host, address.getPort(), 0, inet6Address.getScopeId()};
        }
        return new Object[] {address.getHostString(), address.getPort()};
    }

    /*
     * Python's transport.get_extra_info("sockname"/"peername") expects either a
     * (host, port) tuple-like value or a Unix-domain socket path. NIO domain
     * sockets use the JDK address type, while native epoll/kqueue channels use
     * Netty's DomainSocketAddress from netty-transport-native-unix-common.
     */
    static @Nullable Object toPythonAddress(@Nullable SocketAddress address) {
        if (address == null) {
            return null;
        }
        if (address instanceof InetSocketAddress inetSocketAddress) {
            return toPythonAddress(inetSocketAddress);
        }
        if (address instanceof UnixDomainSocketAddress domainSocketAddress) {
            return domainSocketAddress.getPath().toString();
        }
        return NettyPythonEventLoopSupport.domainSocketPath(address);
    }
}
