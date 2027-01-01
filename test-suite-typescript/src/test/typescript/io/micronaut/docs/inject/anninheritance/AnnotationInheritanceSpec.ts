import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { BookRepository } from "./BookRepository";

@MicronautTest
@Property({ name: "datasource.url", value: "jdbc://someurl" })
export class AnnotationInheritanceSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testAnnotationInheritance(): void {
        const beanDefinition = this.context.getBeanDefinition(BookRepository);
        const name = beanDefinition.stringValue("jakarta.inject.Named").orElse(null);
        Assertions.assertEquals("bookRepository", name);
        Assertions.assertTrue(beanDefinition.isSingleton());
    }
}
