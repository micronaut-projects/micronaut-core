// tag::class[]
import { TypeHierarchyImport } from "java:io.micronaut.core.annotation";
import { Number as JavaNumber } from "java:java.lang";
import { ArrayList, List } from "java:java.util";
import { Callable } from "java:java.util.concurrent";

@TypeHierarchyImport // <1>
export class Payload<T extends JavaNumber> extends ArrayList<T> implements Callable<List<T>> {

    call(): List<T> {
        return this;
    }
}
// end::class[]
