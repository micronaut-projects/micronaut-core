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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanInstantiationException

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * A debugger attaches to the JavaScript of an application where the configuration says so.
 */
class DebuggerSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Greeter {
    greet(name: string): string {
        return `Hello ${name}`;
    }
}
'''

    void "the inspector listens where the configuration names a port, and the application runs without a debugger"() {
        given:
        int port = new ServerSocket(0).withCloseable { it.localPort }
        ApplicationContext context = buildContext(SOURCE, ["micronaut.typescript.inspect": port])

        expect: "the JavaScript does not wait for a debugger"
        getBean(context, "app.Greeter").greet("Fred") == "Hello Fred"

        when: "a debugger asks what it can attach to"
        HttpResponse<String> listed = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/json/list")).build(), HttpResponse.BodyHandlers.ofString())

        then:
        listed.statusCode() == 200
        listed.body().contains("webSocketDebuggerUrl")

        when:
        context.close()
        new Socket("127.0.0.1", port).close()

        then: "the port is closed with the application"
        thrown(ConnectException)
    }

    void "no debugger can attach by default"() {
        given:
        ApplicationContext context = buildContext(SOURCE)

        expect:
        getBean(context, "app.Greeter").greet("Fred") == "Hello Fred"
        Thread.allStackTraces.keySet().every { !it.name.toLowerCase().contains("inspector") }

        cleanup:
        context.close()
    }
}
