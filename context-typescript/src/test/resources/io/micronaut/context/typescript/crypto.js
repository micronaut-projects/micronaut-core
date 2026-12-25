const hex = (buffer) => Array.from(new Uint8Array(buffer), (byte) => byte.toString(16).padStart(2, "0")).join("");
const bytes = (text) => Uint8Array.from(text.match(/../g) ?? [], (pair) => Number.parseInt(pair, 16));
const utf8 = (text) => new TextEncoder().encode(text);
const failure = (promise) => promise.then(() => "resolved", (e) => e.name);
const subtle = crypto.subtle;

export class WebCrypto {
    async digests() {
        const abc = utf8("abc");
        return JSON.stringify({
            sha1: hex(await subtle.digest("SHA-1", abc)),
            sha256: hex(await subtle.digest("SHA-256", abc)),
            sha384: hex(await subtle.digest({ name: "sha-384" }, abc)),
            sha512: hex(await subtle.digest("SHA-512", abc.buffer)),
            empty: hex(await subtle.digest("SHA-256", new Uint8Array(0))),
            // a view of part of a buffer is digested, and not the buffer
            view: hex(await subtle.digest("SHA-256", new Uint8Array(utf8("xabcx").buffer, 1, 3))),
            result: (await subtle.digest("SHA-256", abc)) instanceof ArrayBuffer,
            unknown: await failure(subtle.digest("MD5", abc)),
            text: await failure(subtle.digest("SHA-256", "abc")),
            classes: [subtle instanceof SubtleCrypto, String(subtle), crypto instanceof Crypto, typeof crypto.getRandomValues]
        });
    }

    async hmac() {
        const key = await subtle.importKey("raw", utf8("key"), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
        const data = utf8("The quick brown fox jumps over the lazy dog");
        const signature = await subtle.sign("HMAC", key, data);
        const generated = await subtle.generateKey({ name: "HMAC", hash: "SHA-512" }, true, ["sign", "verify"]);
        const own = await subtle.sign({ name: "HMAC" }, generated, data);
        const exported = await subtle.exportKey("raw", generated);
        const again = await subtle.importKey("raw", exported, { name: "HMAC", hash: "SHA-512" }, true, ["verify"]);
        const jwk = await subtle.exportKey("jwk", generated);
        const fromJwk = await subtle.importKey("jwk", jwk, { name: "HMAC", hash: "SHA-512" }, true, ["sign"]);
        // the key of RFC 7515, appendix A.1, in the jwk format
        const rfc = await subtle.importKey("jwk", {
            kty: "oct", k: "AyM1SysPpbyDfgZld3umj1qzKObwVMkoqQ-EstJQLr_T-1qS0gZH75aKtMN3Yj0iPS4hcgUuTwjAzZr1Z9CAow"
        }, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
        const signed = await subtle.sign("HMAC", rfc, utf8("eyJ0eXAiOiJKV1QiLA0KICJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJqb2UiLA0KICJleHAiOjEzMDA4MTkzODAsDQogImh0dHA6Ly9leGFtcGxlLmNvbS9pc19yb290Ijp0cnVlfQ"));
        return JSON.stringify({
            signature: hex(signature),
            verified: [await subtle.verify("HMAC", key, signature, data), await subtle.verify("HMAC", key, signature, utf8("another text")),
                await subtle.verify("HMAC", key, signature.slice(0, 31), data), await subtle.verify("HMAC", again, own, data)],
            key: [key.type, key.extractable, key.algorithm.name, key.algorithm.hash.name, key.algorithm.length, key.usages, String(key), key instanceof CryptoKey],
            generated: [generated.algorithm.length, exported.byteLength, hex(own).length, hex(await subtle.sign("HMAC", fromJwk, data)) === hex(own)],
            jwk: [jwk.kty, jwk.alg, jwk.ext, jwk.key_ops, typeof jwk.k],
            rfc7515: btoa(String.fromCharCode(...new Uint8Array(signed))).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", ""),
            notExtractable: await failure(subtle.exportKey("raw", key)),
            wrongUsage: await failure(subtle.sign("HMAC", again, data)),
            noUsages: await failure(subtle.generateKey({ name: "HMAC", hash: "SHA-256" }, true, [])),
            badUsage: await failure(subtle.generateKey({ name: "HMAC", hash: "SHA-256" }, true, ["encrypt"])),
            noHash: await failure(subtle.importKey("raw", utf8("key"), "HMAC", false, ["sign"])),
            empty: await failure(subtle.importKey("raw", new Uint8Array(0), { name: "HMAC", hash: "SHA-256" }, false, ["sign"])),
            notAKey: await failure(subtle.sign("HMAC", { type: "secret" }, data)),
            constructed: (() => {
                try {
                    return new CryptoKey();
                } catch (e) {
                    return e.name;
                }
            })()
        });
    }

    async aesGcm() {
        // test case 2 of the GCM specification: a key and a block of zeros
        const zeros = await subtle.importKey("raw", new Uint8Array(16), "AES-GCM", true, ["encrypt", "decrypt"]);
        const iv = new Uint8Array(12);
        const sealed = await subtle.encrypt({ name: "AES-GCM", iv }, zeros, new Uint8Array(16));
        const key = await subtle.generateKey({ name: "AES-GCM", length: 256 }, true, ["encrypt", "decrypt"]);
        const nonce = crypto.getRandomValues(new Uint8Array(12));
        const additionalData = utf8("header");
        const secret = await subtle.encrypt({ name: "AES-GCM", iv: nonce, additionalData }, key, utf8("a secret message"));
        const opened = await subtle.decrypt({ name: "AES-GCM", iv: nonce, additionalData }, key, secret);
        const tampered = new Uint8Array(secret.slice(0));
        tampered[0] ^= 1;
        const other = await subtle.generateKey({ name: "AES-GCM", length: 256 }, true, ["encrypt", "decrypt"]);
        const short = await subtle.encrypt({ name: "AES-GCM", iv: nonce, tagLength: 96 }, key, utf8("abc"));
        const jwk = await subtle.exportKey("jwk", key);
        const imported = await subtle.importKey("jwk", jwk, { name: "AES-GCM" }, false, ["decrypt"]);
        const encryptOnly = await subtle.importKey("raw", new Uint8Array(32), "AES-GCM", false, ["encrypt"]);
        return JSON.stringify({
            sealed: hex(sealed),
            opened: new TextDecoder().decode(opened),
            lengths: [secret.byteLength, short.byteLength, (await subtle.exportKey("raw", key)).byteLength],
            key: [key.type, key.algorithm.name, key.algorithm.length, key.usages, jwk.alg, jwk.kty],
            throughJwk: new TextDecoder().decode(await subtle.decrypt({ name: "AES-GCM", iv: nonce, additionalData }, imported, secret)),
            tampered: await failure(subtle.decrypt({ name: "AES-GCM", iv: nonce, additionalData }, key, tampered)),
            otherKey: await failure(subtle.decrypt({ name: "AES-GCM", iv: nonce, additionalData }, other, secret)),
            noHeader: await failure(subtle.decrypt({ name: "AES-GCM", iv: nonce }, key, secret)),
            wrongUsage: await failure(subtle.decrypt({ name: "AES-GCM", iv: nonce }, encryptOnly, secret)),
            keyLength: await failure(subtle.importKey("raw", new Uint8Array(15), "AES-GCM", false, ["encrypt"])),
            generatedLength: await failure(subtle.generateKey({ name: "AES-GCM", length: 100 }, false, ["encrypt"])),
            tagLength: [await failure(subtle.encrypt({ name: "AES-GCM", iv: nonce, tagLength: 100 }, key, utf8("x"))),
                await failure(subtle.encrypt({ name: "AES-GCM", iv: nonce, tagLength: 32 }, key, utf8("x")))],
            noIv: await failure(subtle.encrypt({ name: "AES-GCM" }, key, utf8("x"))),
            hmacKey: await failure(subtle.encrypt({ name: "AES-GCM", iv: nonce }, await subtle.generateKey({ name: "HMAC", hash: "SHA-256" }, false, ["sign"]), utf8("x")))
        });
    }

    async aesCbc() {
        // the first block of the CBC example of NIST SP 800-38A, F.2.1
        const key = await subtle.importKey("raw", bytes("2b7e151628aed2a6abf7158809cf4f3c"), "AES-CBC", false, ["encrypt", "decrypt"]);
        const iv = bytes("000102030405060708090a0b0c0d0e0f");
        const encrypted = await subtle.encrypt({ name: "AES-CBC", iv }, key, bytes("6bc1bee22e409f96e93d7e117393172a"));
        return JSON.stringify({
            block: hex(encrypted).slice(0, 32),
            length: encrypted.byteLength,
            decrypted: hex(await subtle.decrypt({ name: "AES-CBC", iv }, key, encrypted)),
            badIv: await failure(subtle.encrypt({ name: "AES-CBC", iv: new Uint8Array(12) }, key, new Uint8Array(1))),
            notWhole: await failure(subtle.decrypt({ name: "AES-CBC", iv }, key, new Uint8Array(15)))
        });
    }

    async derivation() {
        const password = await subtle.importKey("raw", utf8("password"), "PBKDF2", false, ["deriveBits", "deriveKey"]);
        const pbkdf2 = (iterations, hash, length) => subtle.deriveBits({ name: "PBKDF2", salt: utf8("salt"), iterations, hash }, password, length);
        // test case 1 of RFC 5869
        const input = await subtle.importKey("raw", new Uint8Array(22).fill(0x0b), "HKDF", false, ["deriveBits"]);
        const hkdf = await subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt: bytes("000102030405060708090a0b0c"), info: bytes("f0f1f2f3f4f5f6f7f8f9") }, input, 336);
        const derived = await subtle.deriveKey({ name: "PBKDF2", salt: utf8("salt"), iterations: 1000, hash: "SHA-256" }, password, { name: "AES-GCM", length: 256 }, true,
            ["encrypt", "decrypt"]);
        const iv = new Uint8Array(12);
        const sealed = await subtle.encrypt({ name: "AES-GCM", iv }, derived, utf8("derived"));
        const signing = await subtle.deriveKey({ name: "PBKDF2", salt: utf8("salt"), iterations: 1, hash: "SHA-256" }, password, { name: "HMAC", hash: "SHA-256" }, true, ["sign"]);
        return JSON.stringify({
            one: hex(await pbkdf2(1, "SHA-256", 256)),
            two: hex(await pbkdf2(2, "SHA-256", 256)),
            sha1: hex(await pbkdf2(2, "SHA-1", 160)),
            long: hex(await pbkdf2(1, "SHA-256", 320)).length,
            hkdf: hex(hkdf),
            derived: [derived.algorithm.name, derived.algorithm.length, hex(await subtle.exportKey("raw", derived)) === hex(await pbkdf2(1000, "SHA-256", 256)),
                new TextDecoder().decode(await subtle.decrypt({ name: "AES-GCM", iv }, derived, sealed))],
            signing: [signing.algorithm.name, signing.algorithm.length, signing.usages],
            extractable: await failure(subtle.importKey("raw", utf8("password"), "PBKDF2", true, ["deriveBits"])),
            bits: await failure(pbkdf2(1, "SHA-256", 12)),
            usage: await failure(subtle.deriveKey({ name: "HKDF", hash: "SHA-256", salt: new Uint8Array(0), info: new Uint8Array(0) }, input, { name: "AES-GCM", length: 128 },
                false, ["encrypt"])),
            iterations: await failure(pbkdf2(0, "SHA-256", 256))
        });
    }

    async derivationLimits() {
        const message = (promise) => promise.then(() => "resolved", (e) => e.name + ": " + e.message);
        const password = await subtle.importKey("raw", utf8("password"), "PBKDF2", false, ["deriveBits", "deriveKey"]);
        const pbkdf2 = (iterations, length) => subtle.deriveBits({ name: "PBKDF2", salt: utf8("salt"), iterations, hash: "SHA-256" }, password, length);
        const input = await subtle.importKey("raw", new Uint8Array(22).fill(0x0b), "HKDF", false, ["deriveBits"]);
        const hkdf = (length) => subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt: new Uint8Array(0), info: new Uint8Array(0) }, input, length);
        return JSON.stringify({
            negative: await message(pbkdf2(1, -8)),
            negativeHkdf: await message(hkdf(-8)),
            tooMany: await message(pbkdf2(1, 2 ** 40)),
            none: hex(await pbkdf2(1, 0)),
            // the iterations are an unsigned long of WebIDL: the integer part of a number, and no number out of its range
            fraction: hex(await pbkdf2(2.9, 256)) === hex(await pbkdf2(2, 256)),
            belowOne: await message(pbkdf2(0.5, 256)),
            negativeIterations: await message(pbkdf2(-1, 256)),
            noIterations: await message(pbkdf2(undefined, 256)),
            endless: await message(pbkdf2(Infinity, 256)),
            tooManyIterations: await message(pbkdf2(2 ** 32, 256))
        });
    }

    // What takes long is computed off the event loop, whose timers go on in the meantime
    async derivationLeavesTheLoop() {
        const password = await subtle.importKey("raw", utf8("password"), "PBKDF2", false, ["deriveBits"]);
        let turns = 0;
        const timer = setInterval(() => turns++, 1);
        const started = performance.now();
        const derived = await subtle.deriveBits({ name: "PBKDF2", salt: utf8("salt"), iterations: 400000, hash: "SHA-512" }, password, 512);
        const took = performance.now() - started;
        clearInterval(timer);
        return JSON.stringify({ bytes: derived.byteLength, turned: turns > 0 || "the loop did not turn in " + took + " ms" });
    }

    async unsupported() {
        const message = (promise) => promise.then(() => "resolved", (e) => e.name + ": " + e.message);
        const key = await subtle.generateKey({ name: "AES-GCM", length: 128 }, true, ["encrypt", "wrapKey"]);
        return JSON.stringify([
            await message(subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"])),
            await message(subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"])),
            await message(subtle.importKey("spki", new Uint8Array(1), { name: "ECDSA", namedCurve: "P-256" }, true, ["verify"])),
            await message(subtle.importKey("pkcs8", new Uint8Array(1), { name: "HMAC", hash: "SHA-256" }, true, ["sign"])),
            await message(subtle.encrypt({ name: "AES-CTR", counter: new Uint8Array(16), length: 64 }, key, new Uint8Array(1))),
            await message(subtle.wrapKey("raw", key, key, "AES-GCM")),
            await message(subtle.digest("SHA-3", new Uint8Array(1)))
        ]);
    }
}
