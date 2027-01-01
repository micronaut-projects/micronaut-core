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

CodecException = java.type("io.micronaut.http.codec.CodecException")
JacksonException = java.type("tools.jackson.core.JacksonException")
YAMLMapper = java.type("tools.jackson.dataformat.yaml.YAMLMapper")
# end::imports[]


@Requires(property="spec.name", value="CustomMediaTypeTest")
# tag::clazz[]
@Singleton
@Consumes(MediaType.APPLICATION_YAML)  # <1>
@Produces(MediaType.APPLICATION_YAML)  # <2>
class YamlMessageHandler[T](MessageBodyHandler[T]):  # <3>
    def __init__(self):
        self.yamlMapper = YAMLMapper.builder().findAndAddModules().build()  # <4>

    def read(self, type: Argument[T], mediaType: MediaType | None, httpHeaders: Headers,
             body: InputStream | ByteBuffer) -> T | None:
        # implements both Java overloads of read: the one for a stream and the one for a buffer
        content = body.toByteArray() if isinstance(body, ByteBuffer) else body.readAllBytes()
        try:
            value = self.yamlMapper.readValue(content, self.yamlMapper.constructType(type.asType()))
        except JacksonException as e:
            raise CodecException("Error reading YAML: " + e.getMessage(), e)  # <5>
        if isinstance(body, ReferenceCounted):
            body.release()
        return value

    def writeTo(self, type: Argument[T], mediaType: MediaType, object: T, outgoingHeaders: MutableHeaders,
                target: OutputStream | ByteBufferFactory) -> ByteBuffer | None:
        # implements both Java overloads of writeTo: the one for a stream and the one for a new buffer
        outgoingHeaders.setIfMissing(HttpHeaders.CONTENT_TYPE, mediaType)  # <6>
        try:
            content = self.yamlMapper.writerFor(self.yamlMapper.constructType(type.asType())).writeValueAsBytes(object)
        except JacksonException as e:
            raise CodecException("Error writing YAML: " + e.getMessage(), e)
        if isinstance(target, ByteBufferFactory):
            return target.copiedBuffer(content)
        target.write(content)
        return None
# end::clazz[]
