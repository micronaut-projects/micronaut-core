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
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.messaging.annotation.MessageBody
import io.micronaut.messaging.annotation.MessageHeader
import io.micronaut.messaging.annotation.MessageListener
import io.micronaut.messaging.annotation.MessageMapping

/**
 * A message listener written in TypeScript. A messaging module finds the bean by its annotation and calls its
 * executable methods, as this specification does.
 */
class MessageListenerSpec extends AbstractTypeScriptTypeElementSpec {

    void "a message listener is a bean with executable methods, its headers and its bound arguments"() {
        given:
        ApplicationContext context = buildContext('''
import { MessageBody, MessageHeader, MessageListener, MessageMapping } from "java:io.micronaut.messaging.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";

@MessageListener
@MessageHeader({ name: "Foo", value: "Bar" })
@MessageHeader({ name: "Baz", value: "Stuff" })
@OneObject
export class TestListener {
    private last = "";

    @MessageMapping("test")
    receive(@MessageBody body: string, @MessageHeader("CONTENT_TYPE") contentType: string): void {
        this.last = `${body} as ${contentType}`;
    }

    @MessageMapping("later")
    async receiveLater(@MessageBody body: string): Promise<string> {
        await Promise.resolve();
        return body.toUpperCase();
    }

    received(): string {
        return this.last;
    }
}
''')
        def definition = getBeanDefinition(context, "app.TestListener")
        def method = definition.getRequiredMethod("receive", String, String)
        def typeHeaders = definition.getAnnotationValuesByType(MessageHeader)
        def headers = method.arguments[1].annotationMetadata.getAnnotationValuesByType(MessageHeader)
        def bean = getBean(context, "app.TestListener")

        expect: "the annotations, as a Java listener has them"
        definition.hasStereotype(MessageListener)
        typeHeaders.size() == 2
        typeHeaders[0].annotationName == MessageHeader.name
        typeHeaders[0].stringValue().get() == "Bar"
        typeHeaders[0].stringValue("name").get() == "Foo"
        method.stringValue(MessageMapping).get() == "test"
        method.arguments*.name == ["body", "contentType"]
        method.arguments[0].annotationMetadata.hasAnnotation(MessageBody)
        method.arguments[0].annotationMetadata.getAnnotationNameByStereotype(Bindable).get() == MessageBody.name
        method.arguments[1].annotationMetadata.hasAnnotation(MessageHeader)
        method.arguments[1].annotationMetadata.getAnnotationTypeByStereotype(Bindable).get() == MessageHeader
        headers.size() == 1
        headers[0].annotationName == MessageHeader.name
        headers[0].stringValue().get() == "CONTENT_TYPE"

        when: "what a messaging module does with it"
        method.invoke(bean, "hello", "text/plain")

        then:
        bean.received() == "hello as text/plain"
        definition.getRequiredMethod("receiveLater", String).invoke(bean, "later").toCompletableFuture().get() == "LATER"

        cleanup:
        context?.close()
    }
}
