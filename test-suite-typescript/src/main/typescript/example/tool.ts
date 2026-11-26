import { Singleton } from "java:jakarta.inject";
import type { Tool } from "java:example";
import type { int } from "micronaut";
import { Greeter } from "./greeter";

// What the suite runs as a command-line tool: main.ts starts a context without a server and asks it for this bean
@Singleton
export class GreetTool implements Tool {
    constructor(private readonly greeter: Greeter) {
    }

    async run(name: string): Promise<int> {
        console.log(await this.greeter.greetLater(name));
        return name.length;
    }
}
