import { Tool } from "java:example";
import { ApplicationContext } from "java:io.micronaut.context";
import { Micronaut } from "java:io.micronaut.runtime";
import { Closing } from "./docs/extending";
import { BookLimits } from "./example/limits";
import { GreetTool } from "./example/tool";

// How the application of this suite starts where the main class of the run time starts it: the tests start contexts
// of their own, and do not come here. With "greet" as its first argument it is a command-line tool: it starts a
// context without a server, asks it for a bean, and ends with the status the bean answers. "greet-class" asks for the
// bean by its class, which reaches Java as the Java type of the class
export default async function main(args: string[]): Promise<number | void> {
    if (args[0] === "greet" || args[0] === "greet-class") {
        const context = ApplicationContext.builder().deduceEnvironment(false).start();
        try {
            return await context.getBean<Tool>(args[0] === "greet" ? Tool : GreetTool).run(args[1]);
        } finally {
            context.close();
        }
    }
    if (args[0] === "classes") {
        // one that extends a Java class, and one that is an interface to Java
        const context = ApplicationContext.builder().deduceEnvironment(false).start();
        try {
            console.log(context.getBean(Closing).announce());
            return context.getBean(BookLimits).getLimit();
        } finally {
            context.close();
        }
    }
    console.log(`main.ts starts the application with ${args.length} argument(s)`);
    Micronaut.build(...args)
        .banner(false)
        .start();
}
