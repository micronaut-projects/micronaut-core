/**
 * A codec, the bean type {@link CodecRegistry} watches.
 */
// An abstract class where Java has an interface: an interface of TypeScript is no value
export abstract class Codec {

    /**
     * @return The media type the codec handles
     */
    abstract mediaType(): string;
}
