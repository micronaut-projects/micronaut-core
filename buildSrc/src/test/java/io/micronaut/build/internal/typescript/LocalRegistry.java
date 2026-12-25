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
package io.micronaut.build.internal.typescript;

import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;

/**
 * A registry of npm on this machine: it serves tarballs under the paths the public registry serves them, and keeps
 * the paths it was asked for, with their queries. It also writes the lock that pins what it serves.
 */
final class LocalRegistry implements AutoCloseable {

    private final HttpServer server;
    private final Map<String, byte[]> tarballs = new ConcurrentHashMap<>();
    private final Map<String, String> redirects = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> entries = new ArrayList<>();

    LocalRegistry() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String request = exchange.getRequestURI().toString();
            requests.add(request);
            byte[] body = tarballs.get(path);
            String location = redirects.get(request);
            if (location != null) {
                exchange.getResponseHeaders().set("Location", location);
                exchange.sendResponseHeaders(302, -1);
            } else if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
            exchange.close();
        });
        server.start();
    }

    String address() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    List<String> requests() {
        return requests;
    }

    /**
     * Publishes a package and pins it in the lock.
     *
     * @param path Where the lock installs it: {@code node_modules/chai}
     * @param version Its version
     * @param tarball Its tarball
     * @param fields More fields of its entry in the lock, as JSON: {@code "os": ["darwin"]}
     * @return The path the registry serves it under
     */
    String publish(String path, String version, byte[] tarball, String... fields) {
        String served = pin(path, version, integrity(tarball), fields);
        tarballs.put(served, tarball);
        return served;
    }

    /**
     * Pins a package in the lock that the registry does not serve.
     */
    String pin(String path, String version, String integrity, String... fields) {
        String name = path.substring(path.lastIndexOf("node_modules/") + "node_modules/".length());
        String served = "/" + name + "/-/" + name.substring(name.lastIndexOf('/') + 1) + "-" + version + ".tgz";
        List<String> all = new ArrayList<>(List.of(
            "\"version\": \"" + version + "\"",
            "\"resolved\": \"" + NpmLock.REGISTRY + served.substring(1) + "\"",
            "\"integrity\": \"" + integrity + "\""
        ));
        all.addAll(Arrays.asList(fields));
        entries.removeIf(entry -> entry.startsWith("\"" + path + "\":"));
        entries.add("\"" + path + "\": {" + String.join(", ", all) + "}");
        return served;
    }

    /**
     * Pins a package in the lock at an address of another registry, or of another scheme.
     */
    void pinAt(String path, String version, String resolved, String integrity) {
        entries.removeIf(entry -> entry.startsWith("\"" + path + "\":"));
        entries.add("\"" + path + "\": {\"version\": \"" + version + "\", \"resolved\": \"" + resolved + "\", \"integrity\": \"" + integrity + "\"}");
    }

    /**
     * Serves other bytes for a package than the ones the lock pins.
     */
    void serve(String served, byte[] tarball) {
        tarballs.put(served, tarball);
    }

    /**
     * Answers a request for a path with the address of another place.
     */
    void redirect(String served, String location) {
        redirects.put(served, location);
    }

    void unpin(String path) {
        entries.removeIf(entry -> entry.startsWith("\"" + path + "\":"));
    }

    void writeLock(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"name\": \"test\", \"lockfileVersion\": 3, \"packages\": {\"\": {\"name\": \"test\"}, "
            + String.join(", ", entries) + "}}");
    }

    @Override
    public void close() {
        server.stop(0);
    }

    static String integrity(byte[] tarball) {
        try {
            return "sha512-" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(tarball));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a tarball as npm publishes one.
     *
     * @param files The paths of the files with their contents. A path that ends in {@code *} is of an executable.
     * @return The tarball, compressed
     */
    static byte[] tarball(Map<String, String> files) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            for (Map.Entry<String, String> file : files.entrySet()) {
                boolean executable = file.getKey().endsWith("*");
                String name = executable ? file.getKey().substring(0, file.getKey().length() - 1) : file.getKey();
                byte[] content = file.getValue().getBytes(StandardCharsets.UTF_8);
                out.write(header(name, executable ? 0755 : 0644, content.length));
                out.write(content);
                out.write(new byte[(512 - content.length % 512) % 512]);
            }
            out.write(new byte[1024]);
        }
        return bytes.toByteArray();
    }

    // A header of the ustar format
    private static byte[] header(String name, int mode, int size) {
        byte[] header = new byte[512];
        put(header, 0, name);
        put(header, 100, String.format("%07o", mode));
        put(header, 108, "0000000");
        put(header, 116, "0000000");
        put(header, 124, String.format("%011o", size));
        put(header, 136, "00000000000");
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = '0';
        put(header, 257, "ustar");
        put(header, 263, "00");
        int sum = 0;
        for (byte b : header) {
            sum += b & 0xff;
        }
        put(header, 148, String.format("%06o", sum));
        header[154] = 0;
        return header;
    }

    private static void put(byte[] header, int offset, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, header, offset, bytes.length);
    }
}
