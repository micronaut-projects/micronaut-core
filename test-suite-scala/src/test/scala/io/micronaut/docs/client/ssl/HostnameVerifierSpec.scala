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
package io.micronaut.docs.client.ssl

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.ssl.ClientSslConfiguration
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

import java.net.URL
import javax.net.ssl.HostnameVerifier
import scala.jdk.CollectionConverters.*
import scala.util.Using

class HostnameVerifierSpec:

  @Test
  def hostnameVerifier(): Unit =
    val properties = Map[String, Object](
      "spec.name" -> "HostnameVerifierSpec",
      "micronaut.server.ssl.enabled" -> java.lang.Boolean.TRUE,
      "micronaut.server.ssl.build-self-signed" -> java.lang.Boolean.TRUE,
      "micronaut.server.ssl.port" -> Integer.valueOf(-1)
    ).asJava
    Using.resource(ApplicationContext.run(classOf[EmbeddedServer], properties)) { server =>
      val url = server.getURL
      Using.resource(client(url, (host, _) => host == "localhost")) { client =>
        assertEquals("ok", client.toBlocking.retrieve("/verified"))
      }
      Using.resource(client(url, (_, _) => false)) { client =>
        assertThrows(classOf[Exception], () => client.toBlocking.retrieve("/verified"))
      }
    }

  private def client(url: URL, verifier: HostnameVerifier): HttpClient =
    // tag::hostnameVerifier[]
    val configuration = DefaultHttpClientConfiguration()
    val ssl = ClientSslConfiguration()
    ssl.setInsecureTrustAllCertificates(true) // only for the self-signed test certificate
    ssl.setEndpointIdentification(false)
    ssl.setHostnameVerifier(verifier) // <1>
    configuration.setSslConfiguration(ssl)
    val client = HttpClient.create(url, configuration)
    // end::hostnameVerifier[]
    client

@Requires(property = "spec.name", value = "HostnameVerifierSpec")
@Controller
class VerifiedController:

  @Get("/verified")
  def get(): String = "ok"
