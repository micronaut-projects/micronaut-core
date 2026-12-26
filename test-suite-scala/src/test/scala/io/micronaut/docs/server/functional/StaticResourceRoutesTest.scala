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
package io.micronaut.docs.server.functional

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "StaticResourceRoutesTest")
@Property(name = "site.directory", value = "src/test/resources/functional-static/site")
class StaticResourceRoutesTest(@Client("/") client: HttpClient):

  private def get(uri: String): HttpResponse[String] =
    client.toBlocking.exchange(HttpRequest.GET[Any](uri), classOf[String])

  private def contentType(response: HttpResponse[?]): String =
    response.getContentType.orElseThrow().getName

  @Test
  def theRoutesServeStaticResources(): Unit =
    val css = get("/assets/css/site.css")
    assertEquals("body { color: teal; }\n", css.body())
    assertEquals("text/css", contentType(css))
    assertEquals("true", css.getHeaders.get("X-Assets"))
    assertEquals("public, max-age=31536000, immutable", css.getHeaders.get("Cache-Control"))

    val hello = get("/site/hello.txt")
    assertEquals("Hello from the file system\n", hello.body())
    assertEquals("text/plain", contentType(hello))

    // the index file at the prefix of the group, with the content type of the file, not of the group
    val manual = get("/manual")
    assertEquals("<h1>Manual</h1>\n", manual.body())
    assertEquals("text/html", contentType(manual))
    assertEquals("true", manual.getHeaders.get("X-Manual"))

    // a hidden file, served by the route that serves them
    assertEquals("Contact: mailto:security@example.com\n", get("/public/.well-known/security.txt").body())

    // pre-compressed siblings and the cache: no sibling, the file itself, which varies with the encoding
    val bundle = get("/bundle/hello.txt")
    assertEquals("Hello from the file system\n", bundle.body())
    assertEquals("Accept-Encoding", bundle.getHeaders.get("Vary"))
    assertEquals(HttpStatus.OK, get("/bundle/hello.txt").getStatus)

  @Test
  def aMissingFileAndPathsThatTryToLeaveTheDirectoryAreNotFound(): Unit =
    for path <- List(
        "/assets/missing.css",
        "/assets/../secret.txt",
        "/assets/%2e%2e/secret.txt",
        "/assets/..%2fsecret.txt",
        "/site/..%2f..%2fsecret.txt",
        "/site/.well-known/security.txt"
      )
    do
      val notFound = assertThrows(classOf[HttpClientResponseException], () => get(path))
      assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus, path)
