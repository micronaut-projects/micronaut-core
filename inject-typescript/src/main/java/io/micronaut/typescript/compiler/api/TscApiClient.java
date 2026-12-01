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
package io.micronaut.typescript.compiler.api;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.utils.JsonWriter;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A client of the TypeScript compiler's API server, the mode {@code tsc --api} starts.
 *
 * <p>The client and the server exchange MessagePack tuples of {@code [type, method, payload]} over the standard
 * streams of the compiler process. There are no request identifiers: the exchange is strictly sequential, so a
 * client is used by one thread at a time. A payload is JSON, except for a source file, which arrives in the binary
 * form {@link TscSourceFile} reads.</p>
 *
 * <p>The compiler documents this protocol as an implementation detail of the release, so a client is only expected
 * to work with the compiler version it was written against, {@link #COMPILER_VERSION}.</p>
 */
@Experimental
@Internal
public final class TscApiClient implements AutoCloseable {

    /**
     * The compiler release this client speaks the protocol of, such as {@code 7.1.0-beta}: the one the build of this
     * module pins, which it writes to the resource {@code compiler.version} beside this class.
     */
    public static final String COMPILER_VERSION = compilerVersion();

    /**
     * The system property that sets how many seconds a request may take before the process of the compiler is ended;
     * zero or less sets no limit.
     */
    public static final String TIMEOUT_PROPERTY = "micronaut.typescript.compiler.timeout";

    /**
     * How long a request may take where the system property does not say: long enough for the checking of a large
     * project, short enough that a compiler that hangs does not hold a build for ever.
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(10);

    private static final int TUPLE_OF_THREE = 0x93;
    private static final int UINT8 = 0xCC;
    private static final int BIN8 = 0xC4;
    private static final int BIN16 = 0xC5;
    private static final int BIN32 = 0xC6;

    private static final int TYPE_REQUEST = 1;
    private static final int TYPE_CALL_ERROR = 3;
    private static final int TYPE_RESPONSE = 4;
    private static final int TYPE_ERROR = 5;
    private static final int TYPE_CALL = 6;

    private static final int MAX_STDERR = 16 * 1024;
    // how long the compiler may take to say which release it is
    private static final Duration VERSION_TIMEOUT = Duration.ofSeconds(30);

    private final Process process;
    private final InputStream in;
    private final OutputStream out;
    private final StringBuilder stderr = new StringBuilder();
    private final Duration timeout;

    private long requestCount;
    private long requestNanos;

    private TscApiClient(Process process, Duration timeout) {
        this.process = process;
        this.timeout = timeout;
        this.in = new BufferedInputStream(process.getInputStream(), 1 << 16);
        this.out = new BufferedOutputStream(process.getOutputStream(), 1 << 16);
        Thread drain = new Thread(this::drainStderr, "tsc-api-stderr");
        drain.setDaemon(true);
        drain.start();
    }

    /**
     * Starts the compiler's API server.
     *
     * @param executable The {@code tsc} executable
     * @param workingDirectory The directory relative paths resolve against
     * @return The client, initialized
     */
    public static TscApiClient start(Path executable, Path workingDirectory) {
        return start(executable, workingDirectory, configuredTimeout());
    }

    /**
     * Starts the compiler's API server, whose process is ended where a request takes longer than the timeout. The
     * request then fails, and so does every later one, as for a process that died.
     *
     * @param executable The {@code tsc} executable
     * @param workingDirectory The directory relative paths resolve against
     * @param timeout How long a request may take; zero or less for no limit
     * @return The client, initialized
     */
    public static TscApiClient start(Path executable, Path workingDirectory, Duration timeout) {
        ProcessBuilder builder = new ProcessBuilder(
            executable.toString(), "--api", "--cwd", workingDirectory.toString()
        );
        builder.directory(workingDirectory.toFile());
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new TscApiException(null, "Cannot start the TypeScript compiler at " + executable + ": " + e.getMessage(), e);
        }
        TscApiClient client = new TscApiClient(process, timeout);
        try {
            client.request("initialize", null);
        } catch (RuntimeException e) {
            client.close();
            throw e;
        }
        return client;
    }

    private static String compilerVersion() {
        try (InputStream in = TscApiClient.class.getResourceAsStream("compiler.version")) {
            if (in == null) {
                throw new IllegalStateException("The resource compiler.version beside " + TscApiClient.class.getName()
                    + " is missing: the build of micronaut-inject-typescript writes it from .github/typescript/package.json");
            }
            String version = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
            if (version.isEmpty()) {
                throw new IllegalStateException("The resource compiler.version beside " + TscApiClient.class.getName() + " is empty");
            }
            return version;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Asks a compiler executable which release it is, by running it with {@code --version}.
     *
     * @param executable The {@code tsc} executable
     * @return The version, such as {@code 7.1.0-beta}
     * @throws TscApiException If the executable cannot be run or does not say
     */
    public static String version(Path executable) {
        return version(executable, VERSION_TIMEOUT);
    }

    /**
     * Asks a compiler executable which release it is, and ends its process where it does not say within a time.
     *
     * @param executable The {@code tsc} executable
     * @param limit How long it may take
     * @return The version
     * @throws TscApiException If the executable cannot be run, fails, or does not say in time
     */
    static String version(Path executable, Duration limit) {
        Process process;
        try {
            process = new ProcessBuilder(executable.toString(), "--version").redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new TscApiException(null, "Cannot start the TypeScript compiler at " + executable + ": " + e.getMessage(), e);
        }
        // the output is read to its end, which the output of a process that hangs has not: the watchdog ends it
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> watchdog = Watchdog.INSTANCE.schedule(() -> {
            timedOut.set(true);
            destroy(process);
        }, limit.toMillis(), TimeUnit.MILLISECONDS);
        try (InputStream output = process.getInputStream()) {
            process.getOutputStream().close();
            String text = new String(output.readAllBytes(), StandardCharsets.UTF_8).strip();
            if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS) || timedOut.get()) {
                throw new TscApiException(null, "The TypeScript compiler at " + executable + " did not say which version it is within "
                    + limit.toSeconds() + " seconds", null);
            }
            if (process.exitValue() != 0) {
                throw new TscApiException(null, "The TypeScript compiler at " + executable + " failed with exit code " + process.exitValue()
                    + " when asked for its version: " + text, null);
            }
            // "Version 7.1.0-beta"
            String version = text.substring(text.lastIndexOf(' ') + 1);
            if (version.isEmpty() || !Character.isDigit(version.charAt(0))) {
                throw new TscApiException(null, "The executable at " + executable + " does not say which version of the TypeScript compiler it is: " + text, null);
            }
            return version;
        } catch (IOException e) {
            throw new TscApiException(null, "Cannot read the version of the TypeScript compiler at " + executable + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TscApiException(null, "Interrupted while asking the TypeScript compiler at " + executable + " for its version", e);
        } finally {
            watchdog.cancel(false);
            destroy(process);
        }
    }

    // ends a process and what it started, which may hold its output open
    private static void destroy(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    /**
     * Sends a request whose response is JSON.
     *
     * @param method The API method
     * @param params The parameters, a structure of maps, lists, strings, numbers and booleans
     * @return The response
     */
    public JsonNode request(String method, @Nullable Object params) {
        byte[] payload = requestBinary(method, params);
        try {
            JsonNode node = Mapper.INSTANCE.readValue(payload, Argument.of(JsonNode.class));
            return node != null ? node : JsonNode.nullNode();
        } catch (IOException e) {
            throw new TscApiException(method, "The response is not JSON: " + e.getMessage(), e);
        }
    }

    /**
     * Sends a request and returns the response payload as the server wrote it.
     *
     * @param method The API method
     * @param params The parameters
     * @return The response payload
     */
    public byte[] requestBinary(String method, @Nullable Object params) {
        long start = System.nanoTime();
        // whether the watchdog of this request ended the process: one that fires after the answer was read leaves the
        // next request a process that is gone, which to that request is a lost connection
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> watchdog = timeout.isPositive() ? Watchdog.INSTANCE.schedule(() -> {
            timedOut.set(true);
            destroy(process);
        }, timeout.toMillis(), TimeUnit.MILLISECONDS) : null;
        try {
            writeTuple(TYPE_REQUEST, method, new JsonWriter().value(params).toString().getBytes(StandardCharsets.UTF_8));
            while (true) {
                int type = readTupleStart();
                String responseMethod = new String(readBin(), StandardCharsets.UTF_8);
                byte[] payload = readBin();
                switch (type) {
                    case TYPE_RESPONSE -> {
                        answers(method, responseMethod);
                        return payload;
                    }
                    case TYPE_ERROR -> {
                        answers(method, responseMethod);
                        throw new TscApiException(method, new String(payload, StandardCharsets.UTF_8), null);
                    }
                    // The server only calls back for the file system operations a client asked to serve
                    case TYPE_CALL -> writeTuple(TYPE_CALL_ERROR, responseMethod, "The client serves no callbacks".getBytes(StandardCharsets.UTF_8));
                    default -> throw new TscApiException(method, "Unexpected message type " + type, null);
                }
            }
        } catch (IOException e) {
            if (timedOut.get()) {
                // not a lost connection: the same request would take as long in a new process
                throw new TscApiException(method, "The TypeScript compiler did not answer within " + timeout.toSeconds()
                    + " seconds, so its process was ended. The limit is set in seconds by the system property " + TIMEOUT_PROPERTY + stderrSuffix(), e, false);
            }
            throw new TscApiException(method, "The connection to the TypeScript compiler failed: " + e.getMessage() + stderrSuffix(), e, true);
        } finally {
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            requestCount++;
            requestNanos += System.nanoTime() - start;
        }
    }

    /**
     * Sends several requests in one round trip.
     *
     * @param requests The requests
     * @return The result of each request, in order
     */
    public List<JsonNode> batch(List<Request> requests) {
        if (requests.isEmpty()) {
            return List.of();
        }
        List<Map<String, @Nullable Object>> encoded = new ArrayList<>(requests.size());
        for (Request request : requests) {
            // a request without parameters is sent with null ones
            Map<String, @Nullable Object> entry = new LinkedHashMap<>();
            entry.put("method", request.method());
            entry.put("params", request.params());
            encoded.add(entry);
        }
        List<JsonNode> results = new ArrayList<>(requests.size());
        String continuationToken = null;
        do {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("requests", encoded);
            if (continuationToken != null) {
                params.put("continuationToken", continuationToken);
            }
            JsonNode response = request("batchRequests", params);
            JsonNode responses = response.get("responses");
            if (responses == null || !responses.isArray()) {
                throw new TscApiException("batchRequests", "No responses", null);
            }
            for (JsonNode single : responses.values()) {
                JsonNode error = single.get("error");
                if (error != null && !error.isNull()) {
                    JsonNode failed = single.get("method");
                    throw new TscApiException(failed != null ? failed.coerceStringValue() : "batchRequests", error.coerceStringValue(), null);
                }
                JsonNode result = single.get("result");
                results.add(result != null ? result : JsonNode.nullNode());
            }
            JsonNode token = response.get("continuationToken");
            continuationToken = token != null && token.isString() ? token.getStringValue() : null;
        } while (continuationToken != null && !continuationToken.isEmpty());
        return results;
    }

    /**
     * @return The process of the compiler, which a test may end to see a compilation recover
     */
    public ProcessHandle getProcess() {
        return process.toHandle();
    }

    /**
     * @return The number of round trips made so far
     */
    public long getRequestCount() {
        return requestCount;
    }

    /**
     * @return The time spent waiting for the compiler so far, in nanoseconds
     */
    public long getRequestNanos() {
        return requestNanos;
    }

    @Override
    public void close() {
        try {
            out.close();
        } catch (IOException ignored) {
            // the process is going away anyway
        }
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                destroy(process);
            }
        } catch (InterruptedException e) {
            destroy(process);
            Thread.currentThread().interrupt();
        } finally {
            // what the process started would outlive it, and so would the stream of its output
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            try {
                in.close();
            } catch (IOException ignored) {
                // the process is gone
            }
        }
    }

    // An answer names the request it answers. One that names another means that the client and the server no longer
    // agree on where a message starts, and nothing read after it can be trusted: the connection is taken as lost.
    private static void answers(String method, String responseMethod) throws IOException {
        if (!method.equals(responseMethod)) {
            throw new IOException("The compiler answered " + responseMethod + " to a request of " + method);
        }
    }

    private void writeTuple(int type, String method, byte[] payload) throws IOException {
        out.write(TUPLE_OF_THREE);
        out.write(type);
        writeBin(method.getBytes(StandardCharsets.UTF_8));
        writeBin(payload);
        out.flush();
    }

    private void writeBin(byte[] data) throws IOException {
        int length = data.length;
        if (length < 1 << 8) {
            out.write(BIN8);
            out.write(length);
        } else if (length < 1 << 16) {
            out.write(BIN16);
            out.write(length >>> 8);
            out.write(length);
        } else {
            out.write(BIN32);
            out.write(length >>> 24);
            out.write(length >>> 16);
            out.write(length >>> 8);
            out.write(length);
        }
        out.write(data);
    }

    private int readTupleStart() throws IOException {
        int marker = readByte();
        if (marker != TUPLE_OF_THREE) {
            throw new IOException(String.format("Expected a tuple of three (0x93), received 0x%02x", marker));
        }
        int type = readByte();
        return type == UINT8 ? readByte() : type;
    }

    private byte[] readBin() throws IOException {
        int marker = readByte();
        int length = switch (marker) {
            case BIN8 -> readByte();
            case BIN16 -> readByte() << 8 | readByte();
            case BIN32 -> readByte() << 24 | readByte() << 16 | readByte() << 8 | readByte();
            default -> throw new IOException(String.format("Expected binary data, received 0x%02x", marker));
        };
        if (length < 0) {
            // a length of 2 GiB or more, which no array holds
            throw new IOException("The compiler sent binary data of " + Integer.toUnsignedString(length) + " bytes");
        }
        byte[] data = in.readNBytes(length);
        if (data.length != length) {
            throw new EOFException("The compiler closed the stream in the middle of a message");
        }
        return data;
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b < 0) {
            throw new EOFException("The compiler closed the stream");
        }
        return b;
    }

    // Keeps the last of what the compiler wrote to its standard error, which a failure is reported with. The stream
    // is decoded as one, so that a character is not split where a read ends.
    private void drainStderr() {
        try (Reader err = new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[1024];
            int read;
            while ((read = err.read(buffer)) > 0) {
                synchronized (stderr) {
                    stderr.append(buffer, 0, read);
                    if (stderr.length() > MAX_STDERR) {
                        stderr.delete(0, stderr.length() - MAX_STDERR);
                    }
                }
            }
        } catch (IOException ignored) {
            // the process ended
        }
    }

    private String stderrSuffix() {
        synchronized (stderr) {
            return stderr.isEmpty() ? "" : "\n" + stderr;
        }
    }

    private static Duration configuredTimeout() {
        String configured = System.getProperty(TIMEOUT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return DEFAULT_TIMEOUT;
        }
        try {
            return Duration.ofSeconds(Long.parseLong(configured.strip()));
        } catch (NumberFormatException e) {
            throw new TscApiException(null, "The system property " + TIMEOUT_PROPERTY + " is a number of seconds, not " + configured, e);
        }
    }

    /**
     * Ends the process of a compiler whose request took too long; one daemon thread for every client.
     */
    private static final class Watchdog {
        static final ScheduledExecutorService INSTANCE = create();

        private static ScheduledExecutorService create() {
            ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, "tsc-api-watchdog");
                thread.setDaemon(true);
                return thread;
            });
            // a request that answered in time leaves nothing behind, though its limit is minutes away
            executor.setRemoveOnCancelPolicy(true);
            return executor;
        }
    }

    /**
     * The mapper is looked up on first use, so a missing implementation fails the request that needed it.
     */
    private static final class Mapper {
        static final JsonMapper INSTANCE = JsonMapper.createDefault();
    }

    /**
     * One request of a {@link #batch(List) batch}.
     *
     * @param method The API method
     * @param params The parameters
     */
    public record Request(String method, @Nullable Object params) {
    }
}
