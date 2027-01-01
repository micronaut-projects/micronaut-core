import { AnnotationExpressionContext } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

// A decorator is a value that runs as its module loads, so what it names comes first: the contexts, then the
// annotation, then the class that carries it.

@Singleton
export class AnnotationContext { // <2>
    firstValue(): string {
        return "first value";
    }
}

@Singleton
export class AnnotationMemberContext { // <3>
    secondValue(): string {
        return "second value";
    }
}

@AnnotationExpressionContext(AnnotationContext) // <4>
class CustomAnnotationMembers {

    @AnnotationExpressionContext(AnnotationMemberContext) // <5>
    declare value: string;
}
export const CustomAnnotation = annotation(CustomAnnotationMembers);

@Singleton
@CustomAnnotation("#{firstValue() + secondValue()}") // <1>
export class Example {
}
