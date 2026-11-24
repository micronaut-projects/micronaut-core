/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.spec.AlgorithmParameterSpec;
import java.util.concurrent.RejectedExecutionException;

/**
 * {@code crypto.subtle} of the Web Crypto API, as far as it is written: digests, HMAC, AES in the GCM and CBC
 * modes, and the derivation of keys with PBKDF2 and HKDF. The JavaScript checks what it is given as the standard
 * says and keeps the keys; the computing is done by the providers of the JDK, through {@link #call(Value...)}.
 * Keys of RSA and of elliptic curves, the CTR and KW modes of AES and the wrapping of keys are not written: asking
 * for one is a {@code NotSupportedError} that names it.
 */
@Internal
final class JsCrypto {

    /**
     * A function that defines {@code crypto.subtle}, {@code CryptoKey} and the classes of the two. It takes what
     * computes: a function that is called with the name of an operation and its arguments, bytes as buffers.
     */
    static final String SOURCE = """
        (function (java) {
            const crypto = globalThis.crypto;
            if (crypto === undefined || crypto.subtle !== undefined) {
                return;
            }
            const failure = (name, message) => new DOMException(message, name);
            const compute = (...args) => {
                try {
                    return java(...args);
                } catch (e) {
                    throw failure("OperationError", String(e?.message ?? e));
                }
            };
            // what is made to take long is computed off the event loop, which is told the bytes when they are there
            const computeLater = (...args) => new Promise((resolve, reject) => {
                compute(...args, resolve, (message) => reject(failure("OperationError", String(message))));
            });
            // an unsigned long of WebIDL whose range is enforced: the integer part of a number, which is in the range
            const unsignedLong = (value, what) => {
                const integer = Math.trunc(Number(value));
                if (!(integer >= 0 && integer <= 4294967295)) {
                    throw new TypeError(what + " are a number from 0 to 4294967295");
                }
                return integer + 0;
            };
            // the bits of the longest array of bytes that Java is asked for
            const MOST_BITS = 2147483640;
            const unsupported = (what) => failure("NotSupportedError", what + " is not supported: crypto.subtle of Micronaut has the digests SHA-1, SHA-256, "
                + "SHA-384 and SHA-512, HMAC, AES-GCM, AES-CBC, PBKDF2 and HKDF, with keys in the raw and jwk formats");
            // a copy of the bytes, in a buffer of their own, which is what Java reads
            const buffer = (data, what) => {
                if (data instanceof ArrayBuffer) {
                    return data.slice(0);
                }
                if (ArrayBuffer.isView(data)) {
                    return data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength);
                }
                throw new TypeError(what + " is an ArrayBuffer or a view of one");
            };
            const result = (bytes) => Uint8Array.from(bytes).buffer;
            const HASHES = { "SHA-1": 512, "SHA-256": 512, "SHA-384": 1024, "SHA-512": 1024 };
            const DIGEST_BITS = { "SHA-1": 160, "SHA-256": 256, "SHA-384": 384, "SHA-512": 512 };
            const NAMES = ["SHA-1", "SHA-256", "SHA-384", "SHA-512", "HMAC", "AES-GCM", "AES-CBC", "AES-CTR", "AES-KW", "PBKDF2", "HKDF", "RSASSA-PKCS1-v1_5", "RSA-PSS",
                "RSA-OAEP", "ECDSA", "ECDH", "Ed25519", "X25519"];
            const named = (algorithm) => {
                const given = typeof algorithm === "string" ? { name: algorithm } : algorithm;
                if (given === null || typeof given !== "object" || typeof given.name !== "string") {
                    throw new TypeError("An algorithm is a name or an object with a name");
                }
                const known = NAMES.find((name) => name.toLowerCase() === given.name.toLowerCase());
                if (known === undefined) {
                    throw unsupported("The algorithm " + given.name);
                }
                return { ...given, name: known };
            };
            const hashOf = (algorithm, what) => {
                if (algorithm.hash === undefined) {
                    throw new TypeError(what + " names a hash");
                }
                const hash = named(algorithm.hash).name;
                if (HASHES[hash] === undefined) {
                    throw unsupported("The hash " + hash);
                }
                return hash;
            };
            const SECRET = { "HMAC": ["sign", "verify"], "AES-GCM": ["encrypt", "decrypt", "wrapKey", "unwrapKey"], "AES-CBC": ["encrypt", "decrypt", "wrapKey", "unwrapKey"],
                "PBKDF2": ["deriveBits", "deriveKey"], "HKDF": ["deriveBits", "deriveKey"] };
            const usagesOf = (name, usages, mayBeEmpty) => {
                const given = [...usages];
                const allowed = SECRET[name];
                for (const usage of given) {
                    if (!allowed.includes(usage)) {
                        throw failure("SyntaxError", "A key of " + name + " is not used to " + usage);
                    }
                }
                if (given.length === 0 && !mayBeEmpty) {
                    throw failure("SyntaxError", "A key is used for something: its usages are empty");
                }
                return [...new Set(given)];
            };

            const TOKEN = {};
            let material;
            class CryptoKey {
                #type;
                #extractable;
                #algorithm;
                #usages;
                #bytes;

                static {
                    material = (key) => {
                        if (!(#bytes in Object(key))) {
                            throw new TypeError("A key is a CryptoKey");
                        }
                        return key.#bytes;
                    };
                }

                constructor(token, type, extractable, algorithm, usages, bytes) {
                    if (token !== TOKEN) {
                        throw new TypeError("Illegal constructor");
                    }
                    this.#type = type;
                    this.#extractable = extractable;
                    this.#algorithm = Object.freeze(algorithm);
                    this.#usages = Object.freeze(usages);
                    this.#bytes = bytes;
                }

                get type() {
                    return this.#type;
                }

                get extractable() {
                    return this.#extractable;
                }

                get algorithm() {
                    return this.#algorithm;
                }

                get usages() {
                    return [...this.#usages];
                }

                get [Symbol.toStringTag]() {
                    return "CryptoKey";
                }
            }

            const secret = (algorithm, extractable, usages, bytes) => new CryptoKey(TOKEN, "secret", Boolean(extractable), algorithm, usages, bytes);
            // the key of an operation: one of the algorithm, that may be used for it
            const keyFor = (key, name, usage) => {
                const bytes = material(key);
                if (key.algorithm.name !== name) {
                    throw failure("InvalidAccessError", "The key is one of " + key.algorithm.name + ", and not of " + name);
                }
                if (!key.usages.includes(usage)) {
                    throw failure("InvalidAccessError", "The key is not used to " + usage);
                }
                return bytes;
            };
            const random = (length) => crypto.getRandomValues(new Uint8Array(length)).buffer;
            const aesLength = (length) => {
                if (length !== 128 && length !== 192 && length !== 256) {
                    throw failure("OperationError", "A key of AES has 128, 192 or 256 bits, not " + length);
                }
                return length;
            };

            const BASE64_URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
            const toBase64Url = (bytes) => {
                let text = "";
                for (let i = 0; i < bytes.length; i += 3) {
                    const triple = (bytes[i] << 16) | ((bytes[i + 1] ?? 0) << 8) | (bytes[i + 2] ?? 0);
                    text += BASE64_URL[(triple >> 18) & 63] + BASE64_URL[(triple >> 12) & 63] + (i + 1 < bytes.length ? BASE64_URL[(triple >> 6) & 63] : "")
                        + (i + 2 < bytes.length ? BASE64_URL[triple & 63] : "");
                }
                return text;
            };
            const fromBase64Url = (text) => {
                if (typeof text !== "string" || /[^A-Za-z0-9_-]/.test(text) || text.length % 4 === 1) {
                    throw failure("DataError", "The k of a key in the jwk format is Base64 of the URL alphabet, without padding");
                }
                const bytes = new Uint8Array(Math.floor(text.length * 3 / 4));
                let bits = 0;
                let count = 0;
                let at = 0;
                for (const character of text) {
                    bits = (bits << 6) | BASE64_URL.indexOf(character);
                    count += 6;
                    if (count >= 8) {
                        count -= 8;
                        bytes[at++] = (bits >> count) & 0xff;
                    }
                }
                return bytes.buffer;
            };
            const jwkAlgorithm = (algorithm, bits) => algorithm.name === "HMAC" ? "HS" + algorithm.hash.name.slice(4)
                : "A" + bits + (algorithm.name === "AES-GCM" ? "GCM" : "CBC");

            const importSecret = (format, keyData, algorithm, extractable, usages) => {
                const name = algorithm.name;
                if (SECRET[name] === undefined) {
                    throw unsupported("A key of " + name);
                }
                const derives = name === "PBKDF2" || name === "HKDF";
                let bytes;
                if (format === "raw") {
                    bytes = buffer(keyData, "A key in the raw format");
                } else if (format === "jwk" && !derives) {
                    if (keyData === null || typeof keyData !== "object" || ArrayBuffer.isView(keyData) || keyData instanceof ArrayBuffer) {
                        throw new TypeError("A key in the jwk format is an object");
                    }
                    if (keyData.kty !== "oct") {
                        throw failure("DataError", "A secret key in the jwk format has the kty oct");
                    }
                    bytes = fromBase64Url(keyData.k);
                    if (keyData.ext === false && extractable) {
                        throw failure("DataError", "The key in the jwk format says that it is not to be extracted");
                    }
                    if (Array.isArray(keyData.key_ops) && [...usages].some((usage) => !keyData.key_ops.includes(usage))) {
                        throw failure("DataError", "The key in the jwk format is not for the usages asked for");
                    }
                } else {
                    throw unsupported("A key of " + name + " in the " + format + " format");
                }
                const allowed = usagesOf(name, usages, false);
                if (derives) {
                    if (extractable) {
                        throw failure("SyntaxError", "A key that keys are derived from is not extracted");
                    }
                    return secret({ name }, false, allowed, bytes);
                }
                if (name === "HMAC") {
                    const hash = hashOf(algorithm, "A key of HMAC");
                    if (bytes.byteLength === 0) {
                        throw failure("DataError", "A key of HMAC is not empty");
                    }
                    let length = bytes.byteLength * 8;
                    if (algorithm.length !== undefined) {
                        if (algorithm.length > length || algorithm.length <= length - 8) {
                            throw failure("DataError", "The key has " + length + " bits, and not the " + algorithm.length + " asked for");
                        }
                        length = algorithm.length;
                    }
                    if (format === "jwk" && keyData.alg !== undefined && keyData.alg !== "HS" + hash.slice(4)) {
                        throw failure("DataError", "The key in the jwk format is one of " + keyData.alg);
                    }
                    return secret({ name, hash: { name: hash }, length }, extractable, allowed, bytes);
                }
                const length = bytes.byteLength * 8;
                if (length !== 128 && length !== 192 && length !== 256) {
                    throw failure("DataError", "A key of AES has 128, 192 or 256 bits, not " + length);
                }
                if (format === "jwk" && keyData.alg !== undefined && keyData.alg !== jwkAlgorithm(algorithm, length)) {
                    throw failure("DataError", "The key in the jwk format is one of " + keyData.alg);
                }
                return secret({ name, length }, extractable, allowed, bytes);
            };

            // the bits a key of an algorithm is made of, where it is derived
            const derivedLength = (algorithm) => {
                if (algorithm.name === "HMAC") {
                    return algorithm.length ?? HASHES[hashOf(algorithm, "A key of HMAC")];
                }
                if (algorithm.name === "AES-GCM" || algorithm.name === "AES-CBC") {
                    return aesLength(algorithm.length);
                }
                throw unsupported("Deriving a key of " + algorithm.name);
            };

            // the bits, or a promise of them where they are computed off the event loop
            const derive = (algorithm, bytes, length) => {
                if (!Number.isInteger(length) || length % 8 !== 0) {
                    throw failure("OperationError", "The bits that are derived are a multiple of 8");
                }
                if (length < 0 || length > MOST_BITS) {
                    throw failure("OperationError", "The bits that are derived are none at the least and " + MOST_BITS + " at the most, not " + length);
                }
                if (algorithm.name === "PBKDF2") {
                    const hash = hashOf(algorithm, "PBKDF2");
                    const iterations = unsignedLong(algorithm.iterations, "The iterations of PBKDF2");
                    if (iterations === 0) {
                        throw failure("OperationError", "PBKDF2 iterates at least once");
                    }
                    return computeLater("pbkdf2", hash, bytes, buffer(algorithm.salt, "The salt of PBKDF2"), iterations, length).then(result);
                }
                if (algorithm.name === "HKDF") {
                    const hash = hashOf(algorithm, "HKDF");
                    if (length > 255 * DIGEST_BITS[hash]) {
                        throw failure("OperationError", "HKDF derives at most 255 times the length of its hash");
                    }
                    return result(compute("hkdf", hash, bytes, buffer(algorithm.salt, "The salt of HKDF"), buffer(algorithm.info, "The info of HKDF"), length));
                }
                throw unsupported("Deriving bits with " + algorithm.name);
            };

            const cipher = (encrypt, algorithm, key, data) => {
                const name = algorithm.name;
                if (name !== "AES-GCM" && name !== "AES-CBC") {
                    throw unsupported((encrypt ? "Encrypting" : "Decrypting") + " with " + name);
                }
                const bytes = keyFor(key, name, encrypt ? "encrypt" : "decrypt");
                const input = buffer(data, "What is " + (encrypt ? "encrypted" : "decrypted"));
                const iv = buffer(algorithm.iv, "The iv of " + name);
                let output;
                if (name === "AES-GCM") {
                    const tagLength = algorithm.tagLength ?? 128;
                    if (![32, 64, 96, 104, 112, 120, 128].includes(tagLength)) {
                        throw failure("OperationError", "The tag of AES-GCM has 32, 64, 96, 104, 112, 120 or 128 bits, not " + tagLength);
                    }
                    if (tagLength < 96) {
                        throw unsupported("A tag of AES-GCM of " + tagLength + " bits, which the JDK does not compute,");
                    }
                    if (iv.byteLength === 0) {
                        throw failure("OperationError", "The iv of AES-GCM is not empty");
                    }
                    if (!encrypt && input.byteLength < tagLength / 8) {
                        throw failure("OperationError", "What is decrypted is shorter than its tag");
                    }
                    const additional = algorithm.additionalData === undefined ? null : buffer(algorithm.additionalData, "The additionalData of AES-GCM");
                    output = compute("aesGcm", encrypt, bytes, iv, additional, tagLength, input);
                } else {
                    if (iv.byteLength !== 16) {
                        throw failure("OperationError", "The iv of AES-CBC has 16 bytes, not " + iv.byteLength);
                    }
                    output = compute("aesCbc", encrypt, bytes, iv, input);
                }
                if (output === null) {
                    throw failure("OperationError", encrypt ? "The data could not be encrypted" : "The data could not be decrypted: the key, the iv or the data is not what it was encrypted with");
                }
                return result(output);
            };

            // each operation runs as the promise is made, and what it throws rejects the promise
            const later = (operation) => new Promise((resolve) => resolve(operation()));

            class SubtleCrypto {
                constructor(token) {
                    if (token !== TOKEN) {
                        throw new TypeError("Illegal constructor");
                    }
                }

                digest(algorithm, data) {
                    return later(() => {
                        const hash = named(algorithm).name;
                        if (HASHES[hash] === undefined) {
                            throw unsupported("The digest " + hash);
                        }
                        return result(compute("digest", hash, buffer(data, "What is digested")));
                    });
                }

                generateKey(algorithm, extractable, usages) {
                    return later(() => {
                        const given = named(algorithm);
                        if (given.name === "HMAC") {
                            const hash = hashOf(given, "A key of HMAC");
                            const length = given.length ?? HASHES[hash];
                            if (!(length > 0)) {
                                throw failure("OperationError", "A key of HMAC is not empty");
                            }
                            const bytes = new Uint8Array(random(Math.ceil(length / 8)));
                            if (length % 8 !== 0) {
                                // a key whose bits are no whole bytes has the last bits clear
                                bytes[bytes.length - 1] &= 0xff << (8 - length % 8);
                            }
                            return secret({ name: "HMAC", hash: { name: hash }, length }, extractable, usagesOf("HMAC", usages, false), bytes.buffer);
                        }
                        if (given.name === "AES-GCM" || given.name === "AES-CBC") {
                            const length = aesLength(given.length);
                            return secret({ name: given.name, length }, extractable, usagesOf(given.name, usages, false), random(length / 8));
                        }
                        throw unsupported("Generating a key of " + given.name);
                    });
                }

                importKey(format, keyData, algorithm, extractable, usages) {
                    return later(() => importSecret(format, keyData, named(algorithm), Boolean(extractable), usages));
                }

                exportKey(format, key) {
                    return later(() => {
                        const bytes = material(key);
                        if (!key.extractable) {
                            throw failure("InvalidAccessError", "The key is not to be extracted");
                        }
                        if (format === "raw") {
                            return bytes.slice(0);
                        }
                        if (format === "jwk") {
                            return { kty: "oct", k: toBase64Url(new Uint8Array(bytes)), alg: jwkAlgorithm(key.algorithm, bytes.byteLength * 8), ext: true, key_ops: key.usages };
                        }
                        throw unsupported("A key in the " + format + " format");
                    });
                }

                sign(algorithm, key, data) {
                    return later(() => {
                        const given = named(algorithm);
                        if (given.name !== "HMAC") {
                            throw unsupported("Signing with " + given.name);
                        }
                        const bytes = keyFor(key, "HMAC", "sign");
                        return result(compute("hmac", key.algorithm.hash.name, bytes, buffer(data, "What is signed")));
                    });
                }

                verify(algorithm, key, signature, data) {
                    return later(() => {
                        const given = named(algorithm);
                        if (given.name !== "HMAC") {
                            throw unsupported("Verifying with " + given.name);
                        }
                        const bytes = keyFor(key, "HMAC", "verify");
                        return compute("hmacVerify", key.algorithm.hash.name, bytes, buffer(signature, "A signature"), buffer(data, "What was signed"));
                    });
                }

                encrypt(algorithm, key, data) {
                    return later(() => cipher(true, named(algorithm), key, data));
                }

                decrypt(algorithm, key, data) {
                    return later(() => cipher(false, named(algorithm), key, data));
                }

                deriveBits(algorithm, baseKey, length = null) {
                    return later(() => {
                        const given = named(algorithm);
                        if (given.name !== "PBKDF2" && given.name !== "HKDF") {
                            throw unsupported("Deriving bits with " + given.name);
                        }
                        return derive(given, keyFor(baseKey, given.name, "deriveBits"), length);
                    });
                }

                deriveKey(algorithm, baseKey, derivedKeyAlgorithm, extractable, usages) {
                    return later(() => {
                        const given = named(algorithm);
                        const derived = named(derivedKeyAlgorithm);
                        if (given.name !== "PBKDF2" && given.name !== "HKDF") {
                            throw unsupported("Deriving a key with " + given.name);
                        }
                        const bits = derive(given, keyFor(baseKey, given.name, "deriveKey"), Math.ceil(derivedLength(derived) / 8) * 8);
                        return Promise.resolve(bits).then((made) => importSecret("raw", made, derived, Boolean(extractable), usages));
                    });
                }

                wrapKey() {
                    return Promise.reject(unsupported("Wrapping a key"));
                }

                unwrapKey() {
                    return Promise.reject(unsupported("Unwrapping a key"));
                }

                get [Symbol.toStringTag]() {
                    return "SubtleCrypto";
                }
            }

            const define = (name, value) => {
                if (typeof globalThis[name] === "undefined") {
                    Object.defineProperty(globalThis, name, { value, writable: true, configurable: true, enumerable: false });
                }
            };
            Object.defineProperty(crypto, "subtle", { value: new SubtleCrypto(TOKEN), enumerable: true, configurable: true });
            define("CryptoKey", CryptoKey);
            define("SubtleCrypto", SubtleCrypto);
            if (typeof globalThis.Crypto === "undefined") {
                // the class the crypto object is one of, which nothing constructs
                const Crypto = function Crypto() {
                    throw new TypeError("Illegal constructor");
                };
                Object.defineProperty(Crypto.prototype, Symbol.toStringTag, { value: "Crypto", configurable: true });
                if (Object.getPrototypeOf(crypto) === Object.prototype) {
                    Object.setPrototypeOf(crypto, Crypto.prototype);
                }
                define("Crypto", Crypto);
            }
        })
        """;

    private static final int GCM_TAG_BITS_ARGUMENT = 5;
    private static final int PBKDF2_RESOLVE_ARGUMENT = 6;
    private static final int PBKDF2_REJECT_ARGUMENT = 7;

    private JsCrypto() {
    }

    /**
     * Computes for {@code crypto.subtle}. The first argument names the operation, and the bytes of the others are
     * buffers of JavaScript.
     *
     * @param arguments The operation and its arguments
     * @return The bytes computed, a boolean for a signature that is verified, or null where a cipher refuses what
     *     it was given, as a text that was encrypted with another key
     */
    static @Nullable Object call(Value... arguments) {
        String operation = arguments[0].asString();
        try {
            return switch (operation) {
                case "digest" -> MessageDigest.getInstance(arguments[1].asString()).digest(bytes(arguments[2]));
                case "hmac" -> mac(arguments[1].asString(), bytes(arguments[2])).doFinal(bytes(arguments[3]));
                case "hmacVerify" -> MessageDigest.isEqual(mac(arguments[1].asString(), bytes(arguments[2])).doFinal(bytes(arguments[4])), bytes(arguments[3]));
                case "aesGcm" -> cipher("AES/GCM/NoPadding", arguments[1].asBoolean(), bytes(arguments[2]),
                    new GCMParameterSpec(arguments[GCM_TAG_BITS_ARGUMENT].asInt(), bytes(arguments[3])), arguments[4].isNull() ? null : bytes(arguments[4]), bytes(arguments[6]));
                case "aesCbc" -> cipher("AES/CBC/PKCS5Padding", arguments[1].asBoolean(), bytes(arguments[2]), new IvParameterSpec(bytes(arguments[3])), null, bytes(arguments[4]));
                case "pbkdf2" -> pbkdf2Later(arguments[1].asString(), bytes(arguments[2]), bytes(arguments[3]), arguments[4].asLong(), arguments[5].asInt() / Byte.SIZE,
                    arguments[PBKDF2_RESOLVE_ARGUMENT], arguments[PBKDF2_REJECT_ARGUMENT]);
                case "hkdf" -> hkdf(arguments[1].asString(), bytes(arguments[2]), bytes(arguments[3]), bytes(arguments[4]), arguments[5].asInt() / Byte.SIZE);
                default -> throw new IllegalArgumentException("Not an operation of crypto.subtle: " + operation);
            };
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The JDK cannot compute " + operation + ": " + e.getMessage(), e);
        }
    }

    private static byte[] bytes(Value buffer) {
        if (!buffer.hasBufferElements()) {
            return JsEventLoop.toBytes(buffer);
        }
        byte[] bytes = new byte[Math.toIntExact(buffer.getBufferSize())];
        buffer.readBuffer(0, bytes, 0, bytes.length);
        return bytes;
    }

    // HMAC with a hash that is named as the Web Crypto API names it: SHA-256 is HmacSHA256 to the JDK
    private static Mac mac(String hash, byte[] key) throws GeneralSecurityException {
        String algorithm = "Hmac" + hash.replace("-", "");
        Mac mac = Mac.getInstance(algorithm);
        // an empty key is one of a single zero byte to HMAC, which pads a key with zeros, and the JDK takes no empty key
        mac.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, algorithm));
        return mac;
    }

    private static byte @Nullable [] cipher(String transformation, boolean encrypt, byte[] key, AlgorithmParameterSpec parameters, byte @Nullable [] additional, byte[] data)
        throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(transformation);
        cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), parameters);
        if (additional != null) {
            cipher.updateAAD(additional);
        }
        try {
            return cipher.doFinal(data);
        } catch (BadPaddingException | IllegalBlockSizeException e) {
            // the tag does not match, or the padding is none: what a cipher says of data it was not given to decrypt
            return null;
        }
    }

    // PBKDF2 is made to take long, hundreds of milliseconds with the iterations that are advised: the bytes are read
    // on the loop, the key is derived on a thread that may block, and the loop, which serves its requests in the
    // meantime, is told the result
    private static @Nullable Object pbkdf2Later(String hash, byte[] password, byte[] salt, long iterations, int length, Value resolve, Value reject) throws GeneralSecurityException {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            resolve.executeVoid((Object) pbkdf2(hash, password, salt, iterations, length));
            return null;
        }
        // the promise of the loop is not the one that is awaited: the caller made its own, in the context it runs in
        loop.blocking(() -> {
            Runnable settled;
            try {
                byte[] derived = pbkdf2(hash, password, salt, iterations, length);
                settled = () -> resolve.executeVoid((Object) derived);
            } catch (GeneralSecurityException | RuntimeException | OutOfMemoryError e) {
                String message = "The JDK cannot compute pbkdf2: " + e.getMessage();
                settled = () -> reject.executeVoid(message);
            }
            try {
                loop.execute(settled);
            } catch (RejectedExecutionException e) {
                // the loop has ended, and whoever derived with it
            }
            return null;
        });
        return null;
    }

    // PBKDF2 of RFC 8018. The JDK has it for a password of characters, and the Web Crypto API derives from bytes.
    private static byte[] pbkdf2(String hash, byte[] password, byte[] salt, long iterations, int length) throws GeneralSecurityException {
        Mac mac = mac(hash, password);
        byte[] derived = new byte[length];
        int size = mac.getMacLength();
        for (int block = 1, offset = 0; offset < length; block++, offset += size) {
            mac.update(salt);
            mac.update(new byte[] {(byte) (block >>> 24), (byte) (block >>> 16), (byte) (block >>> 8), (byte) block});
            byte[] last = mac.doFinal();
            byte[] sum = last.clone();
            for (long i = 1; i < iterations; i++) {
                last = mac.doFinal(last);
                for (int j = 0; j < sum.length; j++) {
                    sum[j] ^= last[j];
                }
            }
            System.arraycopy(sum, 0, derived, offset, Math.min(size, length - offset));
        }
        return derived;
    }

    // HKDF of RFC 5869: a key is extracted with the salt, and expanded with the info to the length asked for
    private static byte[] hkdf(String hash, byte[] key, byte[] salt, byte[] info, int length) throws GeneralSecurityException {
        Mac expand = mac(hash, mac(hash, salt).doFinal(key));
        byte[] derived = new byte[length];
        byte[] last = new byte[0];
        for (int block = 1, offset = 0; offset < length; block++, offset += last.length) {
            expand.update(last);
            expand.update(info);
            expand.update((byte) block);
            last = expand.doFinal();
            System.arraycopy(last, 0, derived, offset, Math.min(last.length, length - offset));
        }
        return derived;
    }
}
