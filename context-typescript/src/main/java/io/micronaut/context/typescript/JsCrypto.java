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
import io.micronaut.core.util.ArrayUtils;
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

/**
 * {@code crypto.subtle} of the Web Crypto API, as far as it is written: digests, HMAC, AES in the GCM and CBC
 * modes, and the derivation of keys with PBKDF2 and HKDF. The JavaScript, which is the script
 * {@link JsScript#CRYPTO}, checks what it is given as the standard says and keeps the keys; the computing is done by the providers of the JDK, through {@link #call(Value...)}.
 * Keys of RSA and of elliptic curves, the CTR and KW modes of AES and the wrapping of keys are not written: asking
 * for one is a {@code NotSupportedError} that names it.
 */
@Internal
final class JsCrypto {

    private static final int GCM_TAG_BITS_ARGUMENT = 5;
    private static final int PBKDF2_RESOLVE_ARGUMENT = 6;
    private static final int PBKDF2_REJECT_ARGUMENT = 7;
    // how often the derivation of a key asks whether its thread was interrupted: every 4,096 iterations
    private static final long INTERRUPTION_CHECKS = 4095;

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
                case "aesCbc" -> cipher("AES/CBC/PKCS5Padding", arguments[1].asBoolean(), bytes(arguments[2]), new IvParameterSpec(bytes(arguments[3])), null, bytes(arguments[4])); // NOSONAR the caller gives the IV, as the Web Crypto API requires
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
    // meantime, settles the promise of the caller with the result, which it has begun until then. That promise is
    // the caller's own, made in the context it runs in.
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    private static @Nullable Object pbkdf2Later(String hash, byte[] password, byte[] salt, long iterations, int length, Value resolve, Value reject) throws GeneralSecurityException {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            resolve.executeVoid((Object) pbkdf2(hash, password, salt, iterations, length));
            return null;
        }
        loop.blocking(() -> pbkdf2(hash, password, salt, iterations, length), (derived, failure) -> {
            if (failure == null) {
                resolve.executeVoid((Object) derived);
            } else {
                reject.executeVoid("The JDK cannot compute pbkdf2: " + failure.getMessage());
            }
        });
        return null;
    }

    // PBKDF2 of RFC 8018. The JDK has it for a password of characters, and the Web Crypto API derives from bytes.
    // The thread that derives stops where it is interrupted, as an executor that is shut down at once interrupts a
    // thread that runs: a count of iterations that the standard allows may take hours.
    private static byte[] pbkdf2(String hash, byte[] password, byte[] salt, long iterations, int length) throws GeneralSecurityException {
        Mac mac = mac(hash, password);
        byte[] derived = new byte[length];
        int size = mac.getMacLength();
        byte[] last = new byte[size];
        byte[] sum = new byte[size];
        for (int block = 1, offset = 0; offset < length; block++, offset += size) {
            mac.update(salt);
            mac.update(new byte[] {(byte) (block >>> 24), (byte) (block >>> 16), (byte) (block >>> 8), (byte) block});
            mac.doFinal(last, 0);
            System.arraycopy(last, 0, sum, 0, size);
            for (long i = 1; i < iterations; i++) {
                if ((i & INTERRUPTION_CHECKS) == 0 && Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("Interrupted while deriving a key with PBKDF2");
                }
                // the next block of the chain is written over the last one
                mac.update(last);
                mac.doFinal(last, 0);
                for (int j = 0; j < size; j++) {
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
        byte[] last = ArrayUtils.EMPTY_BYTE_ARRAY;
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
