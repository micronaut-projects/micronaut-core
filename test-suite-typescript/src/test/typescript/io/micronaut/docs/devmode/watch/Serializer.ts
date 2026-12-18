/**
 * A serializer, the bean type {@link SerializerRegistry} and {@link SerializerLookup} derive state from.
 */
// An abstract class where Java has an interface: an interface of TypeScript is no value
export abstract class Serializer {

    /**
     * @param value The value
     * @return Whether the serializer writes the value
     */
    abstract supports(value: any): boolean;

    /**
     * @param value The value
     * @return The value written
     */
    abstract serialize(value: any): string;
}
