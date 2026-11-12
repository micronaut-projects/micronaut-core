import { PageObject } from "java:example.react";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { View } from "java:io.micronaut.views";

// What the page component is given. An interface with only properties is data, and a Java object among them is
// handed over as it is.
export interface PageProps {
    name: string;
    obj: PageObject;
}

// A controller written in TypeScript whose result is rendered by a React component on the server.
@Controller("/pages")
export class PageController {
    @Get("/hello/{name}")
    @View("App")
    hello(name: string): PageProps {
        return { name, obj: new PageObject(`a property for ${name}`) };
    }
}
