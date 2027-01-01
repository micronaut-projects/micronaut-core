from micronaut.context.annotation import Requires

# tag::imports[]
import java
from jakarta.inject import Singleton
from java.io import InputStream, OutputStream
from micronaut.core.io.buffer import ByteBuffer, ByteBufferFactory, ReferenceCounted
from micronaut.core.type import Argument, Headers, MutableHeaders
from micronaut.http import HttpHeaders, MediaType
from micronaut.http.annotation import Consumes, Produces
from micronaut.http.body import MessageBodyHandler
from micronaut.json import JsonMapper

CodecException = java.type("io.micronaut.http.codec.CodecException")
FlowStyle = java.type("org.yaml.snakeyaml.DumperOptions$FlowStyle")
LoaderOptions = java.type("org.yaml.snakeyaml.LoaderOptions")
SafeConstructor = java.type("org.yaml.snakeyaml.constructor.SafeConstructor")
String = java.type("java.lang.String")
Yaml = java.type("org.yaml.snakeyaml.Yaml")
YAMLException = java.type("org.yaml.snakeyaml.error.YAMLException")
# end::imports[]


@Requires(property="spec.name", value="CustomMediaTypeTest")
# tag::clazz[]
@Singleton
@Consumes(MediaType.APPLICATION_YAML)  # <1>
@Produces(MediaType.APPLICATION_YAML)  # <2>
class YamlMessageHandler[T](MessageBodyHandler[T]):  # <3>
    def __init__(self, jsonMapper: JsonMapper):
        self.jsonMapper = jsonMapper

    def read(self, type: Argument[T], mediaType: MediaType | None, httpHeaders: Headers,
             body: InputStream | ByteBuffer) -> T | None:
        # implements both Java overloads of read: the one for a stream and the one for a buffer
        source = body.toInputStream() if isinstance(body, ByteBuffer) else body
        try:
            tree = Yaml(SafeConstructor(LoaderOptions())).load(source)  # <4>
            value = self.jsonMapper.readValue(self.jsonMapper.writeValueAsBytes(tree), type)
        except YAMLException as e:
            raise CodecException("Error reading YAML: " + e.getMessage(), e)  # <5>
        if isinstance(body, ReferenceCounted):
            body.release()
        return value

    def writeTo(self, type: Argument[T], mediaType: MediaType, object: T, outgoingHeaders: MutableHeaders,
                target: OutputStream | ByteBufferFactory) -> ByteBuffer | None:
        # implements both Java overloads of writeTo: the one for a stream and the one for a new buffer
        outgoingHeaders.setIfMissing(HttpHeaders.CONTENT_TYPE, mediaType)  # <6>
        json = String(self.jsonMapper.writeValueAsBytes(type, object), "UTF-8")
        tree = Yaml(SafeConstructor(LoaderOptions())).load(json)  # <7>
        content = bytearray(Yaml().dumpAs(tree, None, FlowStyle.BLOCK), "utf-8")
        if isinstance(target, ByteBufferFactory):
            return target.copiedBuffer(content)
        target.write(content)
        return None
# end::clazz[]
