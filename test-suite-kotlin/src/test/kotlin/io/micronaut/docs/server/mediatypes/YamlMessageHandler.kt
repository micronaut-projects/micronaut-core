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
import io.micronaut.json.JsonMapper
import jakarta.inject.Singleton
import org.yaml.snakeyaml.DumperOptions.FlowStyle
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
//end::imports[]

@Requires(property = "spec.name", value = "CustomMediaTypeTest")
//tag::clazz[]
@Singleton
@Consumes(MediaType.APPLICATION_YAML) // <1>
@Produces(MediaType.APPLICATION_YAML) // <2>
class YamlMessageHandler<T : Any>(private val jsonMapper: JsonMapper) : MessageBodyHandler<T> { // <3>

    override fun read(
        type: Argument<T>,
        mediaType: MediaType?,
        httpHeaders: Headers,
        inputStream: InputStream
    ): T? {
        try {
            val tree = Yaml(SafeConstructor(LoaderOptions())).load<Any?>(inputStream) // <4>
            return jsonMapper.readValue(jsonMapper.writeValueAsBytes(tree), type)
        } catch (e: IOException) {
            throw CodecException("Error reading YAML: ${e.message}", e) // <5>
        } catch (e: YAMLException) {
            throw CodecException("Error reading YAML: ${e.message}", e)
        }
    }

    override fun writeTo(
        type: Argument<T>,
        mediaType: MediaType,
        `object`: T,
        outgoingHeaders: MutableHeaders,
        outputStream: OutputStream
    ) {
        outgoingHeaders.setIfMissing(HttpHeaders.CONTENT_TYPE, mediaType) // <6>
        try {
            val json = String(jsonMapper.writeValueAsBytes(type, `object`))
            val tree = Yaml(SafeConstructor(LoaderOptions())).load<Any?>(json) // <7>
            outputStream.write(Yaml().dumpAs(tree, null, FlowStyle.BLOCK).toByteArray())
        } catch (e: IOException) {
            throw CodecException("Error writing YAML: ${e.message}", e)
        } catch (e: YAMLException) {
            throw CodecException("Error writing YAML: ${e.message}", e)
        }
    }
}
//end::clazz[]
