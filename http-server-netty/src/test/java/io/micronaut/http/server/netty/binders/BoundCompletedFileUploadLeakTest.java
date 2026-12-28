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
package io.micronaut.http.server.netty.binders;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Part;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A multipart route that fails before it reads a bound {@link CompletedFileUpload} must still
 * release it, and so must a request whose claimed part the binder never receives. A leaked
 * buffer fails the class-level leak check.
 */
class BoundCompletedFileUploadLeakTest {
    static final int REQUESTS = 5;
    static final String FILE = "--bb\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.bin\"\r\n\r\n"
        + "x".repeat(2000) + "\r\n";
    static final String TEXT_FILE = "--bb\r\nContent-Disposition: form-data; name=\"file\"\r\n\r\ntext\r\n";
    static final String BAD_YEAR = "--bb\r\nContent-Disposition: form-data; name=\"year\"\r\n\r\nabc\r\n";
    static final String YEAR = "--bb\r\nContent-Disposition: form-data; name=\"year\"\r\n\r\n2026\r\n";
    static final String END = "--bb--\r\n";

    static ApplicationContext context;
    static EmbeddedServer server;

    @BeforeAll
    static void start() {
        context = ApplicationContext.run(Map.of("spec.name", "BoundCompletedFileUploadLeakTest"));
        server = context.getBean(EmbeddedServer.class).start();
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @Test
    void routeThrowsBeforeReadingUpload() throws IOException {
        send("/bound-upload/throws", FILE + END, "403");
    }

    @Test
    void anotherArgumentFailsToBind() throws IOException {
        send("/bound-upload/year", FILE + BAD_YEAR + END, "400");
    }

    @Test
    void secondPartWithTheClaimedName() throws IOException {
        send("/bound-upload/throws", FILE + FILE + END, "403");
    }

    @Test
    void secondPartWithTheClaimedNameBeforeALaterArgument() throws IOException {
        send("/bound-upload/year", FILE + FILE + YEAR + END, "200");
    }

    @Test
    void claimedPartIsAPlainField() throws IOException {
        send("/bound-upload/throws", TEXT_FILE + END, "400");
    }

    @Test
    void routeReadsUpload() throws IOException {
        send("/bound-upload/bytes", FILE + END, "200");
        send("/bound-upload/stream", FILE + END, "200");
    }

    private static void send(String path, String body, String expected) throws IOException {
        for (int i = 0; i < REQUESTS; i++) {
            assertEquals(expected, request(path, body.getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static String request(String path, byte[] body) throws IOException {
        try (Socket s = new Socket(server.getHost(), server.getPort())) {
            s.setSoTimeout(10_000);
            OutputStream out = s.getOutputStream();
            out.write(("POST " + path + " HTTP/1.1\r\nHost: x\r\nContent-Type: multipart/form-data; boundary=bb\r\n"
                + "Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
            InputStream in = s.getInputStream();
            return new String(in.readNBytes(12), StandardCharsets.US_ASCII).substring(9);
        }
    }

    @Controller("/bound-upload")
    @Requires(property = "spec.name", value = "BoundCompletedFileUploadLeakTest")
    static class Ctrl {
        @Post(value = "/throws", consumes = MediaType.MULTIPART_FORM_DATA)
        String throwsBeforeReading(@Part("file") CompletedFileUpload file) {
            throw new HttpStatusException(HttpStatus.FORBIDDEN, "no");
        }

        @Post(value = "/bytes", consumes = MediaType.MULTIPART_FORM_DATA)
        String bytes(@Part("file") CompletedFileUpload file) throws IOException {
            return "read " + file.getBytes().length;
        }

        @Post(value = "/stream", consumes = MediaType.MULTIPART_FORM_DATA)
        String stream(@Part("file") CompletedFileUpload file) throws IOException {
            try (InputStream in = file.getInputStream()) {
                return "read " + in.readAllBytes().length;
            }
        }

        @Post(value = "/year", consumes = MediaType.MULTIPART_FORM_DATA)
        String year(@Part("file") CompletedFileUpload file, @Part("year") int year) {
            return "ok";
        }
    }
}
