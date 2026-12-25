import { PageObject } from "java:example.react";
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { View } from "java:io.micronaut.views";

// What the page component is given. An interface with only properties is data, and a Java object among them is
// handed over as it is.
export interface PageProps {
    name: string;
    obj: PageObject;
}

// What the same component reads where the object is one of a TypeScript class: the page is handed the Java copy of
// it, which has the properties and the method.
@Introspected
export class Farewell {
    bar: string | null = null;

    constructor(readonly foo: string) {
    }

    @Executable
    sayGoodbye(name: string): string {
        return `Goodbye ${name}, from TypeScript!`;
    }
}

export interface TypedPageProps {
    name: string;
    obj: Farewell;
}

// A controller written in TypeScript whose result is rendered by a React component on the server.
@Controller("/pages")
export class PageController {
    @Get("/hello/{name}")
    @View("App")
    hello(name: string): PageProps {
        return { name, obj: new PageObject(`a property for ${name}`) };
    }

    @Get("/typed/{name}")
    @View("App")
    typed(name: string): TypedPageProps {
        return { name, obj: new Farewell(`a typed property for ${name}`) };
    }
}
