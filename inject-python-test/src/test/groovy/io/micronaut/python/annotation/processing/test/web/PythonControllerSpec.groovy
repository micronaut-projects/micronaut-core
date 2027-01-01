package io.micronaut.python.annotation.processing.test.web

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Replaces
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.json.JsonMapper
import io.micronaut.python.annotation.processing.test.AbstractPythonTypeElementSpec
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scheduling.executor.ExecutorSelector
import io.micronaut.scheduling.executor.ThreadSelection
import io.micronaut.validation.Validated
import jakarta.inject.Singleton

class PythonControllerSpec extends AbstractPythonTypeElementSpec {

    void "test python controller with import alias"() {
        given:
        def context = buildContext('''
import jakarta.inject as inject
import micronaut.http.annotation as http

@inject.Singleton
class MessageService:
    def say_hello(self, name : str) -> str:
        return f"Hello {name}"

@http.Controller("/hello")
class HelloController:
    def __init__(self, messageService: MessageService):
        self.messageService = messageService

    @http.Get("/{name}")
    def say_hello(self, name : str) -> str:
        return self.messageService.say_hello(name)

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/hello/John") == "Hello John"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton as S
from micronaut.http.annotation import Controller, Get
from micronaut.http import MediaType
@S
class MessageService:
    def say_hello(self, name : str) -> str:
        return f"Hello {name}"

@Controller("/hello")
class HelloController:
    def __init__(self, messageService: MessageService):
        self.messageService = messageService

    @Get(value = "/{name}", produces = MediaType.TEXT_PLAIN)
    def say_hello(self, name : str) -> str:
        return self.messageService.say_hello(name)

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)
        def definition = context.getBeanDefinition(context.classLoader.loadClass('python.HelloController'))

        expect:
        definition.getRequiredMethod("say_hello", String).stringValue(Get, "produces").get() == 'text/plain'
        client.toBlocking().retrieve("/hello/John") == "Hello John"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller binds multipart part parameter"() {
        given:
        def context = buildContext('''
from typing import Annotated
from micronaut.http import MediaType
from micronaut.http.annotation import Controller, Part, Post

@Controller("/form")
class FormController:
    @Post(value = "/name", consumes = MediaType.MULTIPART_FORM_DATA, produces = MediaType.TEXT_PLAIN)
    def name(self, name: Annotated[str, Part]) -> str:
        return name

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)
        def body = MultipartBody.builder().addPart("name", "sherlock").build()

        expect:
        client.toBlocking().retrieve(
            HttpRequest.POST("/form/name", body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            String
        ) == "sherlock"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller can return reactive http response"() {
        given:
        def context = buildContext('''
import java
from typing import Annotated
from jakarta.inject import Singleton
from micronaut.core.async_.annotation import SingleResult
from micronaut.http import HttpResponse, HttpStatus, MediaType, MutableHttpResponse
from micronaut.http.annotation import Controller, Part, Post

Flux = java.type("reactor.core.publisher.Flux")
Publisher = java.type("org.reactivestreams.Publisher")

@Singleton
class RedirectSource:
    def responses(self) -> Publisher:
        return Flux.just("ok")

@Controller("/reactive-login")
class ReactiveController:
    def __init__(self, source: RedirectSource):
        self.source = source

    @SingleResult
    @Post(
        consumes=[MediaType.TEXT_HTML, MediaType.MULTIPART_FORM_DATA],
        produces=MediaType.TEXT_HTML,
    )
    def redirect(self, name: Annotated[str | None, Part] = None) -> Publisher[MutableHttpResponse]:
        return (
            Flux.from_(self.source.responses())
            .map(lambda ignored: HttpResponse.status(HttpStatus.SEE_OTHER).header("Location", f"/target/{name}"))
            .defaultIfEmpty(HttpResponse.status(HttpStatus.UNAUTHORIZED))
        )

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(
            HttpClient,
            embeddedServer.URL,
            new DefaultHttpClientConfiguration(followRedirects: false)
        )
        def body = MultipartBody.builder().addPart("name", "sherlock").build()

        when:
        def response = client.toBlocking().exchange(
            HttpRequest.POST("/reactive-login", body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            String
        )

        then:
        response.status().code == 303
        response.header("Location") == "/target/sherlock"

        cleanup:
        client.close()
        context?.close()
    }

    void "test @Blocking does not move the asynchronous routes of a python controller from the event loop"() {
        given:
        def context = buildContext('''
from micronaut.core.annotation import Blocking
from micronaut.http.annotation import Controller, Get

@Blocking
@Controller("/blocking-async")
class BlockingAsyncController:
    @Get("/coroutine")
    async def coroutine(self) -> str:
        return "coroutine"

    @Get("/generator")
    async def generator(self):
        yield "generator"

    @Get("/sync")
    def sync(self) -> str:
        return "sync"

''', true)
        def definition = context.getBeanDefinition(context.classLoader.loadClass('python.BlockingAsyncController'))
        def selector = context.getBean(ExecutorSelector)

        expect:
        selector.select(definition.getRequiredMethod("coroutine"), selection).empty
        selector.select(definition.getRequiredMethod("generator"), selection).empty
        selector.select(definition.getRequiredMethod("sync"), selection) == selector.select("io")

        cleanup:
        context?.close()

        where:
        selection << [ThreadSelection.MANUAL, ThreadSelection.AUTO]
    }

    void "test python controller returning a http response of a publisher runs where a publisher route runs"() {
        given:
        def context = buildContext('''
import java
from java.lang import Thread
from micronaut.core.annotation import Blocking
from micronaut.http import HttpResponse, MediaType
from micronaut.http.annotation import Controller, Get

Flux = java.type("reactor.core.publisher.Flux")
Publisher = java.type("org.reactivestreams.Publisher")

@Controller("/streamed")
class StreamedController:
    @Get(value="/response", produces=MediaType.TEXT_PLAIN)
    def response(self) -> HttpResponse[Publisher[str]]:
        return HttpResponse.ok(Flux.just(Thread.currentThread().getName()))

    @Get(value="/publisher", produces=MediaType.TEXT_PLAIN)
    def publisher(self) -> Publisher[str]:
        return Flux.just(Thread.currentThread().getName())

    @Blocking
    @Get(value="/blocking", produces=MediaType.TEXT_PLAIN)
    def blocking(self) -> Publisher[str]:
        return Flux.just(Thread.currentThread().getName())

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)
        def definition = context.getBeanDefinition(context.classLoader.loadClass('python.StreamedController'))
        def selector = context.getBean(ExecutorSelector)

        expect: "the response wrapper is looked through, as DefaultExecutorSelector does for a Java route"
        selector.select(definition.getRequiredMethod("response"), ThreadSelection.MANUAL) == Optional.empty()
        selector.select(definition.getRequiredMethod("publisher"), ThreadSelection.MANUAL) == Optional.empty()

        and: "@Blocking does not move it from the event loop, which has the Python loop that drives it"
        selector.select(definition.getRequiredMethod("blocking"), ThreadSelection.MANUAL) == Optional.empty()
        selector.select(definition.getRequiredMethod("blocking"), ThreadSelection.AUTO) == Optional.empty()
        !client.toBlocking().retrieve("/streamed/blocking").startsWith("io-")

        and: "both routes run on the event loop, not on the io executor"
        !client.toBlocking().retrieve("/streamed/response").startsWith("io-")
        !client.toBlocking().retrieve("/streamed/publisher").startsWith("io-")

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller can return unannotated http response host object"() {
        given:
        def context = buildContext('''
from micronaut.http import HttpResponse, HttpStatus, MediaType
from micronaut.http.annotation import Controller, Post

@Controller("/untyped-response")
class UntypedResponseController:
    @Post(consumes=MediaType.APPLICATION_FORM_URLENCODED, produces=MediaType.TEXT_HTML)
    def redirect(self):
        return HttpResponse.status(HttpStatus.SEE_OTHER).header("Location", "/target")

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(
            HttpClient,
            embeddedServer.URL,
            new DefaultHttpClientConfiguration(followRedirects: false)
        )

        when:
        def response = client.toBlocking().exchange(
            HttpRequest.POST("/untyped-response", "").contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE),
            String
        )

        then:
        response.status().code == 303
        response.header("Location") == "/target"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller replaces generic java controller with reactive http response"() {
        given:
        def context = buildContext('''
import java
from typing import Annotated
from micronaut.context.annotation import Replaces
from micronaut.core.async_.annotation import SingleResult
from micronaut.http import HttpResponse, HttpStatus, MediaType, MutableHttpResponse
from micronaut.http.annotation import Controller, Part, Post
from io.micronaut.python.annotation.processing.test.web import GenericLoginController

Flux = java.type("reactor.core.publisher.Flux")
Publisher = java.type("org.reactivestreams.Publisher")

@Replaces(GenericLoginController)
@Controller("/generic-login")
class ReplacementLoginController:
    @SingleResult
    @Post(
        consumes=[MediaType.TEXT_HTML, MediaType.MULTIPART_FORM_DATA],
        produces=MediaType.TEXT_HTML,
    )
    def login(self, name: Annotated[str | None, Part] = None) -> Publisher[MutableHttpResponse]:
        return (
            Flux.just(name)
            .map(lambda n: HttpResponse.status(HttpStatus.SEE_OTHER).header("Location", f"/target/{n}"))
            .defaultIfEmpty(HttpResponse.status(HttpStatus.UNAUTHORIZED))
        )

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(
            HttpClient,
            embeddedServer.URL,
            new DefaultHttpClientConfiguration(followRedirects: false)
        )
        def replacedControllerType = context.classLoader.loadClass("io.micronaut.python.annotation.processing.test.web.GenericLoginController")
        def replacementControllerType = context.classLoader.loadClass("python.ReplacementLoginController")
        def body = MultipartBody.builder().addPart("name", "sherlock").build()

        when:
        def response = client.toBlocking().exchange(
            HttpRequest.POST("/generic-login", body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            String
        )

        then:
        context.getBeanDefinitions(replacedControllerType).isEmpty()
        context.getBeanDefinitions(replacementControllerType).size() == 1
        response.status().code == 303
        response.header("Location") == "/target/sherlock"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller binds path variable to Python enum value"() {
        given:
        def context = buildContext('''
from enum import Enum
from micronaut.http.annotation import Controller, Get


class Player(Enum):
    WHITE = "w"
    BLACK = "b"


@Controller("/game")
class GameController:
    @Get("/{player}")
    def player(self, player: Player) -> str:
        return player.value

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/game/w") == "w"
        client.toBlocking().retrieve("/game/b") == "b"

        cleanup:
        client.close()
        context?.close()
    }

    void "test classless python controller route with execute on"() {
        given:
        def context = buildContext('''
from micronaut.http.annotation import Get
from micronaut.scheduling import TaskExecutors
from micronaut.scheduling.annotation import ExecuteOn

@ExecuteOn(TaskExecutors.BLOCKING)
@Get(value="/classless/{name}", produces="text/plain")
def say_hello(name : str) -> str:
    return f"Hello {name}"

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/classless/John") == "Hello John"

        cleanup:
        client.close()
        context?.close()
    }

    void "test classless python controller route with media type constant"() {
        given:
        def context = buildContext('''
from micronaut.http import MediaType
from micronaut.http.annotation import Get

@Get(value="/classless/media", produces=MediaType.TEXT_PLAIN)
def media() -> str:
    return "media"

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/classless/media") == "media"

        cleanup:
        client.close()
        context?.close()
    }

    void "test classless python controller with localized message source"() {
        given:
        def context = buildContext('''
from typing import Annotated

from jakarta.inject import Inject, Singleton
from java.util import Locale
from micronaut.context import LocalizedMessageSource, MessageSource, StaticMessageSource
from micronaut.context.annotation import Factory
from micronaut.http import MediaType
from micronaut.http.annotation import Get

message_source: Annotated[LocalizedMessageSource, Inject]

@Factory
class MessageSourceFactory:
    @Singleton
    def create_message_source(self) -> MessageSource:
        source = StaticMessageSource()
        source.addMessage("hello.world", "Hello World")
        source.addMessage(Locale("es"), "hello.world", "Hola Mundo")
        return source

@Get(value="/classless/i18n", produces=MediaType.TEXT_PLAIN)
def message() -> str:
    return message_source.getMessage("hello.world").orElse("missing")

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve(HttpRequest.GET("/classless/i18n").header(HttpHeaders.ACCEPT_LANGUAGE, "es")) == "Hola Mundo"
        client.toBlocking().retrieve("/classless/i18n") == "Hello World"

        cleanup:
        client.close()
        context?.close()
    }

    void "test classless python controller generic JSON response"() {
        given:
        def context = buildContext('''
from micronaut.http.annotation import Get
from micronaut.core.annotation import Introspected
from micronaut.http import HttpResponse
from dataclasses import dataclass

@Introspected
@dataclass
class Message:
    message: str = "Who are you?"

@Get("/classless/generic/{name}")
def say_hello(name : str) -> HttpResponse[Message]:
    response = HttpResponse.ok(Message(f"Hello {name}"))
    response.header("Foo", "Bar")
    return response

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        def response = client.toBlocking().exchange("/classless/generic/John", String)
        expect:
        response.header("Foo") == "Bar"
        response.body() == "{\"message\":\"Hello John\"}"

        cleanup:
        client.close()
        context?.close()
    }

    void "test classless raw http response converts model body wrappers"() {
        given:
        def context = buildContext('''
from dataclasses import dataclass, field
from micronaut.core.annotation import Introspected
from micronaut.http.annotation import Get
from micronaut.http import HttpResponse

@Introspected
@dataclass
class Message:
    text: str

@Introspected
@dataclass
class Room:
    name: str
    messages: list[Message] = field(default_factory=list)

@Get("/classless/model")
def model() -> HttpResponse:
    return HttpResponse.ok({"room": Room("lobby", [Message("hello")])})

''', true)

        def controllerClass = context.classLoader.loadClass("python.Script")
        def roomClass = context.classLoader.loadClass("python.Room")
        def messageClass = context.classLoader.loadClass("python.Message")
        def controller = context.getBean(controllerClass)
        def response = controllerClass.getDeclaredMethod("model").invoke(controller)
        def body = response.getBody().get()
        def room = body["room"]

        expect:
        body instanceof Map
        roomClass.isInstance(room)
        room.getName() == "lobby"
        room.getMessages().size() == 1
        messageClass.isInstance(room.getMessages().get(0))
        room.getMessages().get(0).getText() == "hello"

        cleanup:
        context?.close()
    }

    void "test raw http response copies a Python dict body before the call returns"() {
        given:
        def context = buildContext('''
from micronaut.http.annotation import Get
from micronaut.http import HttpResponse

@Get("/classless/containers")
def containers() -> HttpResponse:
    return HttpResponse.ok({"a": [1, {"b": 2}]})

''', true)

        def controllerClass = context.classLoader.loadClass("python.Script")
        def controller = context.getBean(controllerClass)
        def body = controllerClass.getDeclaredMethod("containers").invoke(controller).getBody().get()
        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect: "Java copies, not views of the Python objects the serializer would read after the call"
        body.getClass() == LinkedHashMap
        body["a"].getClass() == ArrayList
        body["a"][1].getClass() == LinkedHashMap
        body == [a: [1, [b: 2]]]
        client.toBlocking().retrieve("/classless/containers") == '{"a":[1,{"b":2}]}'

        cleanup:
        client?.close()
        context?.close()
    }

    void "test server-sent events carrying Python dict data are served as JSON"() {
        given:
        def context = buildContext('''
import java
from micronaut.http import MediaType
from micronaut.http.annotation import Get
from micronaut.http.sse import Event

Flux = java.type("reactor.core.publisher.Flux")
Publisher = java.type("org.reactivestreams.Publisher")

@Get(value="/classless/events", produces=MediaType.TEXT_EVENT_STREAM)
def events() -> Publisher[Event]:
    return Flux.just(Event.of({"n": [1, 2]}).id("1"), Event.of({"n": [3]}).id("2"))

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        when:
        def body = client.toBlocking().retrieve(HttpRequest.GET("/classless/events").accept(MediaType.TEXT_EVENT_STREAM_TYPE), String)

        then:
        body.contains('data: {"n":[1,2]}')
        body.contains('data: {"n":[3]}')
        body.contains('id: 2')

        cleanup:
        client?.close()
        context?.close()
    }

    void "test streamed Python dicts in a response of a publisher or a publisher of responses are copied"() {
        given:
        def context = buildContext('''
import java
from micronaut.http import HttpResponse, MediaType
from micronaut.http.annotation import Controller, Get
from micronaut.http.sse import Event

Flux = java.type("reactor.core.publisher.Flux")
Publisher = java.type("org.reactivestreams.Publisher")
Publishers = java.type("io.micronaut.core.async.publisher.Publishers")

@Controller("/streamed-bodies")
class StreamedBodies:
    @Get("/dicts")
    def dicts(self) -> HttpResponse[Publisher[dict]]:
        return HttpResponse.ok(Flux.just({"a": [1, {"b": 2}]}))

    @Get("/single")
    def single(self) -> HttpResponse[Publisher[dict]]:
        return HttpResponse.ok(Publishers.just({"a": [1, {"b": 2}]}))

    @Get(value="/events", produces=MediaType.TEXT_EVENT_STREAM)
    def events(self) -> HttpResponse[Publisher[Event]]:
        return HttpResponse.ok(Flux.just(Event.of({"n": [1, 2]}).id("1")))

    @Get("/responses")
    def responses(self) -> Publisher[HttpResponse]:
        return Flux.just(HttpResponse.ok({"a": [1]}))

    @Get("/streamed-responses")
    def streamed_responses(self) -> Publisher[HttpResponse]:
        return Flux.just(HttpResponse.ok(Flux.just({"c": [3]})))

''', true)

        def controller = context.getBean(context.classLoader.loadClass("python.StreamedBodies"))
        def dict = reactor.core.publisher.Flux.from(controller.dicts().body()).blockFirst()
        def event = reactor.core.publisher.Flux.from(controller.events().body()).blockFirst()
        def response = reactor.core.publisher.Flux.from(controller.responses()).blockFirst()
        def single = controller.single().body()
        def singleItem = reactor.core.publisher.Flux.from(single).blockFirst()
        def streamedResponses = controller.streamed_responses()
        def streamedResponse = reactor.core.publisher.Flux.from(streamedResponses).blockFirst()
        def streamedBody = streamedResponse.body()
        def streamedItem = reactor.core.publisher.Flux.from(streamedBody).blockFirst()
        // the server writes the value of a single publisher body onto the response it serves
        streamedResponse.body(streamedItem)
        // a second subscription emits a response of its own: its converted body must not be wrapped again
        def resubscribed = reactor.core.publisher.Flux.from(streamedResponses).blockFirst()
        def resubscribedBody = resubscribed.body()
        def resubscribedItem = reactor.core.publisher.Flux.from(resubscribedBody).blockFirst()
        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect: "the items of a publisher body are Java copies, as the elements of a publisher route are"
        dict.getClass() == LinkedHashMap
        dict["a"][1].getClass() == LinkedHashMap
        dict == [a: [1, [b: 2]]]
        event.data.getClass() == LinkedHashMap
        event.data == [n: [1, 2]]

        and: "the body of a streamed response is copied too"
        response.body().getClass() == LinkedHashMap
        response.body() == [a: [1]]

        and: "a single publisher body stays single and its item is copied"
        io.micronaut.core.async.publisher.Publishers.isSingle(single.getClass())
        singleItem.getClass() == LinkedHashMap
        singleItem == [a: [1, [b: 2]]]

        and: "a publisher body of a streamed response has its items copied"
        streamedItem.getClass() == LinkedHashMap
        streamedItem == [c: [3]]

        and: "subscribing again to the published responses emits a fresh response, its converted body not wrapped again"
        // Flux.just holds its response: it is converted once, as the call returns, and copied for each subscription
        !resubscribed.is(streamedResponse)
        streamedResponse.body() == [c: [3]]
        resubscribedBody.is(streamedBody)
        resubscribedItem == [c: [3]]

        and: "they are served"
        client.toBlocking().retrieve("/streamed-bodies/dicts") == '[{"a":[1,{"b":2}]}]'
        client.toBlocking().retrieve("/streamed-bodies/single") == '{"a":[1,{"b":2}]}'
        client.toBlocking().retrieve(HttpRequest.GET("/streamed-bodies/events").accept(MediaType.TEXT_EVENT_STREAM_TYPE), String)
            .contains('data: {"n":[1,2]}')

        cleanup:
        client?.close()
        context?.close()
    }

    void "test a shared Python response with a publisher body is served on every request"() {
        given:
        def context = buildContext('''
import java
from micronaut.http import HttpResponse
from micronaut.http.annotation import Controller, Get

Flux = java.type("reactor.core.publisher.Flux")
Mono = java.type("reactor.core.publisher.Mono")
Publisher = java.type("org.reactivestreams.Publisher")

SHARED_MONO = HttpResponse.ok(Mono.just({"a": [1]}))
SHARED_FLUX = HttpResponse.ok(Flux.just({"b": [2]}, {"c": [3]}))

@Controller("/shared-responses")
class SharedResponses:
    @Get("/mono")
    def mono(self) -> HttpResponse[Mono[dict]]:
        return SHARED_MONO

    @Get("/flux")
    def flux(self) -> HttpResponse[Publisher[dict]]:
        return SHARED_FLUX

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect: "the server changes the response it serves, so each request is served a response of its own"
        client.toBlocking().retrieve("/shared-responses/mono") == '{"a":[1]}'
        client.toBlocking().retrieve("/shared-responses/mono") == '{"a":[1]}'
        client.toBlocking().retrieve("/shared-responses/flux") == '[{"b":[2]},{"c":[3]}]'
        client.toBlocking().retrieve("/shared-responses/flux") == '[{"b":[2]},{"c":[3]}]'

        cleanup:
        client?.close()
        context?.close()
    }

    void "test a published Python response owning a byte body is served with its bytes"() {
        given:
        def context = buildContext("""
import java
from micronaut.http import HttpResponse
from micronaut.http.annotation import Controller, Get

Mono = java.type("reactor.core.publisher.Mono")
MutableByteBodyHttpResponse = java.type("io.micronaut.http.MutableByteBodyHttpResponse")
AvailableByteArrayBody = java.type("io.micronaut.http.body.stream.AvailableByteArrayBody")
ReadBufferFactory = java.type("io.micronaut.core.io.buffer.ReadBufferFactory")
StandardCharsets = java.type("java.nio.charset.StandardCharsets")

@Controller("/byte-responses")
class ByteResponses:
    @Get(value="/mono", produces="text/plain")
    def mono(self) -> Mono[HttpResponse]:
        body = AvailableByteArrayBody.create(ReadBufferFactory.getJdkFactory().copyOf("abc", StandardCharsets.UTF_8))
        return Mono.just(MutableByteBodyHttpResponse.of(HttpResponse.ok(), body))

    @Get(value="/encoded", produces="text/plain")
    def encoded(self) -> Mono[HttpResponse]:
        body = AvailableByteArrayBody.create(ReadBufferFactory.getJdkFactory().copyOf("encoded", StandardCharsets.UTF_8))
        return Mono.just(MutableByteBodyHttpResponse.of(HttpResponse.ok("decoded"), body))

""", true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect: "the bytes the response owns reach the wire"
        client.toBlocking().retrieve("/byte-responses/mono") == "abc"
        client.toBlocking().retrieve("/byte-responses/mono") == "abc"

        and: "beside an object body, the encoded bytes are what is sent"
        client.toBlocking().retrieve("/byte-responses/encoded") == "encoded"
        client.toBlocking().retrieve("/byte-responses/encoded") == "encoded"

        cleanup:
        client?.close()
        context?.close()
    }

    void "test the copy of a Netty response keeps every Set-Cookie header once"() {
        given:
        def response = HttpResponse.ok(reactor.core.publisher.Flux.just("a"))
            .cookie(io.micronaut.http.cookie.Cookie.of("session", "s1"))
            .header(HttpHeaders.SET_COOKIE, "raw=r1; Path=/")

        when:
        def copy = io.micronaut.context.python.PythonHttpConversion.convertHttpResponse(response, org.reactivestreams.Publisher)

        then:
        response instanceof io.micronaut.http.netty.NettyMutableHttpResponse
        !copy.is(response)
        copy.headers.getAll(HttpHeaders.SET_COOKIE) == response.headers.getAll(HttpHeaders.SET_COOKIE)
        copy.headers.getAll(HttpHeaders.SET_COOKIE).size() == 2
        copy.getCookie("session").get().value == "s1"
        copy.getCookie("raw").get().value == "r1"
    }

    void "test typed http response whose body does not convert fails instead of serving the raw body"() {
        given:
        def context = buildContext('''
from dataclasses import dataclass
from typing import cast
from micronaut.core.annotation import Introspected
from micronaut.http.annotation import Get
from micronaut.http import HttpResponse

@Introspected
@dataclass
class Book:
    title: str

@Get("/classless/book")
def book() -> HttpResponse[Book]:
    # cast: the static compiler would otherwise reject the dict where a Book is declared
    return HttpResponse.ok(cast(Book, {"unknown": 1}))

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        when:
        client.toBlocking().exchange("/classless/book", String)

        then:
        def e = thrown(HttpClientResponseException)
        e.status.code == 500

        cleanup:
        client?.close()
        context?.close()
    }

    void "test classless python controller generic JSON entity body response"() {
        given:
        def context = buildContext('''
from typing import Annotated
from micronaut.http.annotation import Body, Post
from micronaut.core.annotation import Introspected
from micronaut.data.annotation import GeneratedValue, Id, MappedEntity
from micronaut.http import HttpResponse
from dataclasses import dataclass

@Introspected
@dataclass
@MappedEntity
class Genre:
    id: Annotated[int | None, Id, GeneratedValue] = None
    name: str | None = None

@Post("/classless/generic/entity")
def save(genre : Annotated[Genre, Body]) -> HttpResponse[Genre]:
    response = HttpResponse.created(genre)
    response.header("Foo", "Bar")
    return response

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)
        def controllerClass = context.classLoader.loadClass("python.Script")
        def genreClass = context.classLoader.loadClass("python.Genre")
        def saveMethod = controllerClass.getDeclaredMethod("save", genreClass)

        def response = client.toBlocking().exchange(HttpRequest.POST("/classless/generic/entity", [name: "DevOps"]), String)
        expect:
        saveMethod.genericReturnType.typeName == "io.micronaut.http.HttpResponse<python.Genre>"
        response.header("Foo") == "Bar"
        response.body() == "{\"name\":\"DevOps\"}"

        cleanup:
        client.close()
        context?.close()
    }

    void "test classless python controller generic JSON entity response from Java value"() {
        given:
        def context = buildContext('''
import java
from typing import Annotated
from micronaut.http.annotation import Body, Post
from micronaut.core.annotation import Introspected
from micronaut.data.annotation import GeneratedValue, Id, MappedEntity
from micronaut.http import HttpResponse
from dataclasses import dataclass

JavaStore = java.type("io.micronaut.python.annotation.processing.test.web.PythonControllerSpec$JavaStore")

@Introspected
@dataclass
@MappedEntity
class Genre:
    id: Annotated[int | None, Id, GeneratedValue] = None
    name: str | None = None

@Post("/classless/generic/java-entity")
def save(genre : Annotated[Genre, Body]) -> HttpResponse[Genre]:
    saved = JavaStore.save(genre)
    response = HttpResponse.created(saved)
    response.header("Foo", "Bar")
    return response

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)
        def controllerClass = context.classLoader.loadClass("python.Script")
        def genreClass = context.classLoader.loadClass("python.Genre")
        def saveMethod = controllerClass.getDeclaredMethod("save", genreClass)

        def response = client.toBlocking().exchange(HttpRequest.POST("/classless/generic/java-entity", [name: "DevOps"]), String)
        expect:
        saveMethod.genericReturnType.typeName == "io.micronaut.http.HttpResponse<python.Genre>"
        response.header("Foo") == "Bar"
        response.body() == "{\"name\":\"DevOps\"}"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller map response"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton as S
from micronaut.http.annotation import Controller, Get

@S
class MessageService:
    def say_hello(self, name : str) -> dict[str, str]:
        return {
            "message": f"Hello {name}"
        }

@Controller("/hello")
class HelloController:
    def __init__(self, messageService: MessageService):
        self.messageService = messageService

    @Get("/{name}")
    def say_hello(self, name : str) -> dict[str, str]:
        return self.messageService.say_hello(name)

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/hello/John") == "{\"message\":\"Hello John\"}"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller JSON response"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton as S
from micronaut.http.annotation import Controller, Get
from micronaut.core.annotation import Introspected
from dataclasses import dataclass

@Introspected
@dataclass
class Message:
    message: str = "Who are you?"

@S
class MessageService:
    def say_hello(self, name : str) -> Message:
        text = f"Hello {name}"
        return Message(text)

@Controller("/hello")
class HelloController:
    def __init__(self, messageService: MessageService):
        self.messageService = messageService

    @Get("/{name}")
    def say_hello(self, name : str) -> Message:
        return self.messageService.say_hello(name)

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/hello/John") == "{\"message\":\"Hello John\"}"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller generic JSON response"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton as S
from micronaut.http.annotation import Controller, Get
from micronaut.core.annotation import Introspected
from micronaut.http import HttpResponse
from dataclasses import dataclass

@Introspected
@dataclass
class Message:
    message: str = "Who are you?"

@S
class MessageService:
    def say_hello(self, name : str) -> Message:
        text = f"Hello {name}"
        return Message(text)

@Controller("/hello")
class HelloController:
    def __init__(self, messageService: MessageService):
        self.messageService = messageService

    @Get("/{name}")
    def say_hello(self, name : str) -> HttpResponse[Message]:
        response = HttpResponse.ok(self.messageService.say_hello(name))
        response.header("Foo", "Bar")
        return response


''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)


        def response = client.toBlocking().exchange("/hello/John", String)
        expect:
        response.header("Foo") == "Bar"
        response.body() == "{\"message\":\"Hello John\"}"

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller serializes nested serdeable list properties"() {
        given:
        def context = buildContext('''
from dataclasses import dataclass
from jakarta.inject import Singleton
from micronaut.http.annotation import Controller, Get
from micronaut.python.compiler import Serdeable


@Serdeable
@dataclass
class Period:
    temperature: int = 0


@Serdeable
@dataclass
class ForecastProperties:
    periods: list[Period] | None = None


@Serdeable
@dataclass
class Forecast:
    properties: ForecastProperties | None = None


@Singleton
class ForecastService:
    def forecast(self) -> Forecast:
        return Forecast(ForecastProperties(periods=[Period(68)]))


@Controller("/forecast")
class ForecastController:
    def __init__(self, forecastService: ForecastService):
        self.forecastService = forecastService

    @Get("/")
    def forecast(self) -> Forecast:
        return self.forecastService.forecast()

''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/forecast") == '{"properties":{"periods":[{"temperature":68}]}}'

        cleanup:
        client.close()
        context?.close()
    }

    void "test python controller returns dataclass from validated service"() {
        given:
        def context = buildContext('''
from dataclasses import dataclass
from typing import Annotated

from jakarta.inject import Singleton
from jakarta.validation.constraints import Pattern
from micronaut.core.annotation import Introspected
from micronaut.http.annotation import Controller, Get
from micronaut.validation import Validated


@Introspected
@dataclass(frozen=True)
class Greeting:
    id: int
    content: str


@Singleton
@Validated
class GreetingService:
    def __init__(self):
        self.counter = 0

    def greeting(self, name: Annotated[str, Pattern(regexp="\\\\D+")]) -> Greeting:
        self.counter += 1
        return Greeting(self.counter, f"Hola, {name}!")


@Controller("/validated-greetings")
class GreetingController:
    def __init__(self, greetingService: GreetingService):
        self.greetingService = greetingService

    @Get("/{name}")
    def greeting(self, name: str) -> Greeting:
        return self.greetingService.greeting(name)
''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        context.getBean(JsonMapper).readValue(client.toBlocking().retrieve("/validated-greetings/John"), Map) == [
            content: "Hola, John!",
            id: 1
        ]

        cleanup:
        client.close()
        context?.close()
    }

    void "test class controller implicitly validates a Valid request body"() {
        given:
        def context = buildContext('''
from dataclasses import dataclass
from typing import Annotated

from jakarta.validation import Valid
from jakarta.validation.constraints import NotBlank, Positive
from micronaut.http.annotation import Body, Controller, Put
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Item:
    name: Annotated[str, NotBlank]
    price: Annotated[float, Positive]


@Controller("/implicit-class")
class ItemController:
    @Put("/items/{item_id}")
    def update_item(self, item_id: int, item: Annotated[Item, Body, Valid]) -> dict:
        return {"item_name": item.name, "item_id": item_id}
''', true)

        def definition = context.getBeanDefinition(context.classLoader.loadClass("python.ItemController"))
        def updateItem = definition.getExecutableMethods().find { it.methodName == "update_item" }

        expect:
        updateItem != null
        updateItem.hasStereotype(Validated)

        cleanup:
        context?.close()
    }

    void "test classless controller implicitly validates a Valid request body"() {
        given:
        def context = buildContext('''
from dataclasses import dataclass
from typing import Annotated

from jakarta.validation import Valid
from jakarta.validation.constraints import NotBlank, Positive
from micronaut.http.annotation import Body, Put
from micronaut.serde.annotation import Serdeable


@Serdeable
@dataclass
class Item:
    name: Annotated[str, NotBlank]
    price: Annotated[float, Positive]


@Put("/implicit-classless/items/{item_id}")
def update_item(item_id: int, item: Annotated[Item, Body, Valid]) -> dict:
    return {"item_name": item.name, "item_id": item_id}
''', true)

        def definition = context.getAllBeanDefinitions().find { it.getBeanType().getName().contains("Script") }
        def updateItem = definition?.getExecutableMethods()?.find { it.methodName == "update_item" }

        expect:
        definition != null
        updateItem != null
        updateItem.hasStereotype(Validated)

        cleanup:
        context?.close()
    }

    void "test python controller generic JSON exchange"() {
        given:
        def context = buildContext('''
from jakarta.inject import Singleton as S
from micronaut.http.annotation import Controller, Post, Body
from micronaut.core.annotation import Introspected
from micronaut.http import HttpResponse, HttpRequest
from dataclasses import dataclass
from typing import Annotated

@Introspected
@dataclass
class Message:
    message: str = "Who are you?"

@Introspected
@dataclass
class Person:
    name: str = None

@S
class MessageService:
    def say_hello(self, name : str) -> Message:
        text = f"Hello {name}"
        return Message(text)

@Controller("/hello")
class HelloController:
    def __init__(self, messageService: MessageService):
        self.messageService = messageService

    @Post("/")
    def say_hello(self, request : HttpRequest[Person]) -> HttpResponse[Message]:
        response = HttpResponse.ok(self.messageService.say_hello(request.getBody().get().getName()))
        response.header("Foo", "Bar")
        return response


''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        def personClass = context.classLoader.loadClass('python.Person')
        def person = personClass.newInstance("John")
        def jsonMapper = context.getBean(JsonMapper)

        def json = jsonMapper.writeValueAsString(person)
        person = jsonMapper.readValue(json, personClass)

        def response = client.toBlocking().exchange(HttpRequest.POST("/hello", person), String)
        expect:
        response.header("Foo") == "Bar"
        response.body() == "{\"message\":\"Hello John\"}"

        cleanup:
        client.close()
        context?.close()
    }

    void "test inherited controller methods"() {
        given:
        def context = buildContext('''
from micronaut.http.annotation import Controller, Get

class BaseController:
    @Get("/base/{name}")
    def base(self, name: str) -> str:
        return f"Base {name}"

class ParentController(BaseController):
    @Get("/parent/{name}")
    def parent(self, name: str) -> str:
        return f"Parent {name}"

@Controller("/inherited")
class InheritedController(ParentController):
    @Get("/child/{name}")
    def child(self, name: str) -> str:
        return f"Child {name}"
''', true)

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/inherited/base/John") == "Base John"
        client.toBlocking().retrieve("/inherited/parent/John") == "Parent John"
        client.toBlocking().retrieve("/inherited/child/John") == "Child John"

        cleanup:
        client.close()
        context?.close()
    }

    void "test controller subclassing a controller inherits its injected constructor and routes"() {
        given: "the subclasses declare no __init__, so they inherit the one of their base, which takes a bean"
        def context = buildContext('''
from jakarta.inject import Singleton
from micronaut.http.annotation import Controller, Get
from micronaut.context.python.scope import ContextPooled

@Singleton
class Greeter:
    def greet(self, name: str) -> str:
        return f"Hello {name}"

@Controller("/greeting")
class GreetingController:
    def __init__(self, greeter: Greeter):
        self.greeter = greeter

    @Get("/{name}")
    def greet(self, name: str) -> str:
        return self.greeter.greet(name) + " from " + type(self).__name__

@Controller("/sub-greeting")
class SubGreetingController(GreetingController):
    @Get("/extra/{name}")
    def extra(self, name: str) -> str:
        return "Extra " + self.greeter.greet(name)

@Controller("/pooled-greeting")
@ContextPooled
class PooledGreetingController(GreetingController):
    pass
''', true, ["micronaut.python.pool.size": 2])

        def embeddedServer = context.getBean(EmbeddedServer)
        embeddedServer.start()
        def client = context.createBean(HttpClient, embeddedServer.URL)

        expect:
        client.toBlocking().retrieve("/greeting/John") == "Hello John from GreetingController"
        client.toBlocking().retrieve("/sub-greeting/John") == "Hello John from SubGreetingController"
        client.toBlocking().retrieve("/sub-greeting/extra/John") == "Extra Hello John"
        (1..4).every { client.toBlocking().retrieve("/pooled-greeting/John") == "Hello John from PooledGreetingController" }

        cleanup:
        client?.close()
        context?.close()
    }

    static final class JavaStore {
        static Object save(Object value) {
            if (!value.getClass().getName().equals('python.Genre')) {
                throw new IllegalArgumentException("Expected generated python.Genre wrapper but got " + value.getClass().getName())
            }
            return value
        }
    }

}
