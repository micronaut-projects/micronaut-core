import { Tool } from "java:example";
import { ApplicationContext } from "java:io.micronaut.context";
import { Micronaut } from "java:io.micronaut.runtime";

// How the application of this suite starts where the main class of the run time starts it: the tests start contexts
// of their own, and do not come here. With "greet" as its first argument it is a command-line tool: it starts a
// context without a server, asks it for a bean, and ends with the status the bean answers
export default async function main(args: string[]): Promise<number | void> {
    if (args[0] === "greet") {
        const context = ApplicationContext.builder().deduceEnvironment(false).start();
        try {
            return await context.getBean(Tool).run(args[1]);
        } finally {
            context.close();
        }
    }
    console.log(`main.ts starts the application with ${args.length} argument(s)`);
    Micronaut.build(...args)
        .banner(false)
        .start();
}
