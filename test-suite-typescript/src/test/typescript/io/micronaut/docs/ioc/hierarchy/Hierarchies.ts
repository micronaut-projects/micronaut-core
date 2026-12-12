// tag::class[]
import { TypeHierarchyImport } from "java:io.micronaut.core.annotation";
import { ArrayList, HashMap } from "java:java.util";

@TypeHierarchyImport({ classes: [ArrayList, HashMap] }) // <2>
export class Hierarchies {
}
// end::class[]
