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
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Python's own networking works in the application context once the application allows it: HTTP clients and
 * database drivers written in Python open sockets, resolve names and wait on them with select.
 */
final class PythonHostSocketAccessTest {

    private static final String ALLOW_HOST_SOCKET_ACCESS = "graalpy.context.allow-host-socket-access";

    private static ApplicationContext run(Map<String, Object> extra) {
        Map<String, Object> properties = new HashMap<>(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ));
        properties.putAll(extra);
        return ApplicationContext.run(properties);
    }

    @Test
    void pythonOpensATcpConnectionResolvesNamesAndSelects() throws IOException {
        try (ApplicationContext applicationContext = run(Map.of(ALLOW_HOST_SOCKET_ACCESS, true));
             ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread acceptor = Thread.ofVirtual().start(() -> {
                try (Socket accepted = server.accept(); OutputStream out = accepted.getOutputStream()) {
                    out.write("hello".getBytes(StandardCharsets.US_ASCII));
                } catch (IOException ignored) {
                    // the assertion on the received bytes reports it
                }
            });
            Context context = applicationContext.getBean(Context.class);
            context.getBindings(PYTHON).putMember("port", server.getLocalPort());
            String received = context.eval(PYTHON, """
                import select, socket
                with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
                    readable, _, _ = select.select([s], [], [], 10)
                    chunks = []
                    while readable:
                        # TCP may deliver the bytes in more than one segment: read until the server closes
                        chunk = s.recv(5)
                        if not chunk:
                            break
                        chunks.append(chunk)
                    received = b"".join(chunks).decode() if readable else "not readable"
                received
                """).asString();
            assertEquals("hello", received);
            assertTrue(context.eval(PYTHON, """
                import socket
                any(info[4][0] in ("127.0.0.1", "::1") for info in socket.getaddrinfo("localhost", port))
                """).asBoolean());
            acceptor.join(10_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    void asyncioOpensAConnection() throws IOException {
        // asyncio resolves the host in its default executor, a thread pool, as CPython does
        try (ApplicationContext applicationContext = run(Map.of(ALLOW_HOST_SOCKET_ACCESS, true, "graalpy.context.allow-create-thread", true));
             ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread acceptor = Thread.ofVirtual().start(() -> {
                try (Socket accepted = server.accept(); OutputStream out = accepted.getOutputStream()) {
                    out.write("hello".getBytes(StandardCharsets.US_ASCII));
                } catch (IOException ignored) {
                    // the assertion on the received bytes reports it
                }
            });
            Context context = applicationContext.getBean(Context.class);
            context.getBindings(PYTHON).putMember("port", server.getLocalPort());
            assertEquals("hello", context.eval(PYTHON, """
                import asyncio

                async def receive():
                    reader, writer = await asyncio.open_connection("127.0.0.1", port)
                    try:
                        return (await reader.readexactly(5)).decode()
                    finally:
                        writer.close()

                asyncio.run(receive())
                """).asString());
            acceptor.join(10_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    void pythonRunsASubprocess() {
        // capture_output waits on the child's pipes with select
        try (ApplicationContext applicationContext = run(Map.of(ALLOW_HOST_SOCKET_ACCESS, true))) {
            Context context = applicationContext.getBean(Context.class);
            // sys.executable names the interpreter in the virtual file system, so the test runs the JDK's java
            context.getBindings(PYTHON).putMember("java_executable",
                Path.of(System.getProperty("java.home"), "bin", "java").toString());
            assertTrue(context.eval(PYTHON, """
                import subprocess
                completed = subprocess.run([java_executable, "-version"], capture_output=True, text=True, timeout=60)
                completed.returncode == 0 and "version" in completed.stderr
                """).asBoolean());
        }
    }

    @Test
    void hostSocketAccessIsOffByDefault() {
        try (ApplicationContext applicationContext = run(Map.of())) {
            Context context = applicationContext.getBean(Context.class);
            PolyglotException denied = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, """
                import socket
                socket.create_connection(("127.0.0.1", 9), timeout=1)
                """));
            assertTrue(denied.getMessage().contains("was excluded"), denied.getMessage());
        }
    }
}
