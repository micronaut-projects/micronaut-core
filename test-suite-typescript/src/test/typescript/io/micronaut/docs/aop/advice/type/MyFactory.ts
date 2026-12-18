import { Factory, Prototype } from "java:io.micronaut.context.annotation";
import { MyBean } from "../MyBean";
import { Timed } from "../Timed";

// tag::class[]
@Timed
@Factory
export class MyFactory {

    @Prototype
    myBean(): MyBean {
        return new MyBean();
    }
}
// end::class[]
