/*
 * Copyright 2017-2027 original authors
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
package io.micronaut.docs.server.mediatypes

//tag::imports[]
import groovy.transform.CompileStatic
import io.micronaut.context.annotation.Requires
import io.micronaut.core.type.Argument
import io.micronaut.core.type.Headers
import io.micronaut.core.type.MutableHeaders
import io.micronaut.http.HttpHeaders
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Produces
import io.micronaut.http.body.MessageBodyHandler
import io.micronaut.http.codec.CodecException
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import tools.jackson.core.JacksonException
import tools.jackson.dataformat.yaml.YAMLMapper
//end::imports[]

@Requires(property = "spec.name", value = "CustomMediaTypeSpec")
//tag::clazz[]
@CompileStatic
@Singleton
@Consumes(MediaType.APPLICATION_YAML) // <1>
@Produces(MediaType.APPLICATION_YAML) // <2>
class YamlMessageHandler<T> implements MessageBodyHandler<T> { // <3>

    private final YAMLMapper yamlMapper = YAMLMapper.builder().findAndAddModules().build() // <4>

    @Override
    T read(Argument<T> type,
           @Nullable MediaType mediaType,
           Headers httpHeaders,
           InputStream inputStream) throws CodecException {
        try {
            return yamlMapper.readValue(inputStream, yamlMapper.constructType(type.asType()))
        } catch (JacksonException e) {
            throw new CodecException("Error reading YAML: " + e.message, e) // <5>
        }
    }

    @Override
    void writeTo(Argument<T> type,
                 MediaType mediaType,
                 T object,
                 MutableHeaders outgoingHeaders,
                 OutputStream outputStream) throws CodecException {
        outgoingHeaders.setIfMissing(HttpHeaders.CONTENT_TYPE, mediaType) // <6>
        try {
            yamlMapper.writerFor(yamlMapper.constructType(type.asType())).writeValue(outputStream, object)
        } catch (JacksonException e) {
            throw new CodecException("Error writing YAML: " + e.message, e)
        }
    }
}
//end::clazz[]
