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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code crypto.subtle}, against the published test vectors of each algorithm: the digests of "abc", the HMAC of
 * RFC 7515, test case 2 of the GCM specification, the CBC example of NIST SP 800-38A, PBKDF2 of RFC 6070 and its
 * SHA-256 counterpart, and test case 1 of RFC 5869.
 */
class JsCryptoTest extends AbstractJsApiTest {

    private static final String EXPECTED = "crypto.txt";

    private JsBean bean;

    @BeforeEach
    void module() {
        bean = bean("crypto.js", "WebCrypto");
    }

    @Test
    void digestsAreThoseOfThePublishedVectors() throws Exception {
        assertReturns(bean, EXPECTED, "digests");
    }

    @Test
    void hmacSignsAndVerifiesWithKeysThatAreImportedGeneratedAndExported() throws Exception {
        assertReturns(bean, EXPECTED, "hmac");
    }

    @Test
    void aesEncryptsAndDecryptsAndRefusesWhatWasTamperedWith() throws Exception {
        assertReturns(bean, EXPECTED, "aesGcm");
        assertReturns(bean, EXPECTED, "aesCbc");
    }

    @Test
    void bitsAndKeysAreDerivedFromAPasswordAndFromKeyMaterial() throws Exception {
        assertReturns(bean, EXPECTED, "derivation");
    }

    @Test
    void whatIsNotWrittenIsRefusedWithItsName() throws Exception {
        String refused = bean.callAsync("unsupported", STRING).get(30, TimeUnit.SECONDS);

        assertEquals(expected(EXPECTED).get("unsupported"), refused);
        for (String named : new String[] {"Generating a key of RSASSA-PKCS1-v1_5", "Generating a key of ECDSA", "A key of ECDSA", "A key of HMAC in the pkcs8 format",
            "Encrypting with AES-CTR", "Wrapping a key", "The algorithm SHA-3"}) {
            assertTrue(refused.contains("NotSupportedError: " + named + " is not supported"), named);
        }
    }
}
