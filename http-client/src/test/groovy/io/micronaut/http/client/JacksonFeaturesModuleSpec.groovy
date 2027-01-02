package io.micronaut.http.client

import com.fasterxml.jackson.annotation.JsonInclude
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.client.annotation.Client
import io.micronaut.jackson.annotation.JacksonFeatures
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Issue
import spock.lang.Specification
import tools.jackson.databind.cfg.MapperBuilder
import tools.jackson.databind.module.SimpleModule

@Issue('https://github.com/micronaut-projects/micronaut-core/issues/7395')
class JacksonFeaturesModuleSpec extends Specification {

    void "clients of the same service that only differ in their modules don't share a mapper, #first.simpleName called first"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'JacksonFeaturesModuleSpec'])

        when:
        Map<Class<?>, String> bodies = [first, second].collectEntries { Class<? extends TemplateClient> type ->
            [type, server.applicationContext.getBean(type).send('n', [], new Message(text: 't', tags: []))]
        }

        then:
        bodies[NonNullClient] == '{"author":"n","content":[],"message":{"tags":[],"text":"t"}}'
        bodies[NonEmptyClient] == '{"author":"n","message":{"text":"t"}}'

        cleanup:
        server.close()

        where:
        first          | second
        NonNullClient  | NonEmptyClient
        NonEmptyClient | NonNullClient
    }

    static class NonNullModule extends SimpleModule {
        @Override
        void setupModule(SetupContext context) {
            super.setupModule(context)
            ((MapperBuilder) context.owner).changeDefaultPropertyInclusion {
                it.withValueInclusion(JsonInclude.Include.NON_NULL).withContentInclusion(JsonInclude.Include.NON_NULL)
            }
        }
    }

    static class OtherModule extends SimpleModule {
    }

    static interface TemplateClient {
        @Post(consumes = 'text/plain')
        String send(String author, List<String> content, Message message)
    }

    @Requires(property = 'spec.name', value = 'JacksonFeaturesModuleSpec')
    @JacksonFeatures(additionalModules = NonNullModule)
    @Client('/jackson-features-module')
    static interface NonNullClient extends TemplateClient {
    }

    @Requires(property = 'spec.name', value = 'JacksonFeaturesModuleSpec')
    @JacksonFeatures(additionalModules = OtherModule)
    @Client('/jackson-features-module')
    static interface NonEmptyClient extends TemplateClient {
    }

    @Requires(property = 'spec.name', value = 'JacksonFeaturesModuleSpec')
    @Controller('/jackson-features-module')
    static class EchoController {
        @Post(produces = 'text/plain')
        String echo(@Body String body) {
            body
        }
    }

    @Introspected
    static class Message {
        String text
        List<String> tags
    }
}
