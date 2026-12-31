package io.micronaut.python.compiler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * What of a Python source the optimistic mode of incremental compilation takes for the part other
 * sources depend on: an edit outside it does not recompile the dependents.
 */
class IncrementalCompilationFingerprintTest {

    private static final String BASE = """
        class Base:
            def __init__(self, raw: str):
                self.alias = raw
                super().__init__()
                local = raw.strip()

            def describe(self) -> str:
                return self.alias
        """;

    @Test
    void anAttributeTheInitializerAssignsIsPartOfTheClass() {
        // the processor models self.alias as a property of the class
        assertNotEquals(fingerprint(BASE), fingerprint(BASE.replace("self.alias = raw", "self.renamed = raw")));
        assertNotEquals(fingerprint(BASE), fingerprint(BASE.replace("self.alias = raw", "self.alias: str = raw")));
    }

    @Test
    void anAttributeAssignedAParenthesisedParameterIsPartOfTheClass() {
        // the parser drops the parentheses: the processor sees the parameter as a name and models the property
        String parenthesised = BASE.replace("self.alias = raw", "self.alias = (raw)");
        assertNotEquals(fingerprint(parenthesised), fingerprint(parenthesised.replace("self.alias = (raw)", "self.other = (raw)")));
        String nested = BASE.replace("self.alias = raw", "(self).alias = ( (raw) )  # kept");
        assertNotEquals(fingerprint(nested), fingerprint(nested.replace("(self).alias", "(self).other")));
        // the parentheses enclose the whole target: (self.alias) = raw
        String target = BASE.replace("self.alias = raw", "(self.alias) = raw");
        assertNotEquals(fingerprint(target), fingerprint(target.replace("(self.alias)", "(self.other)")));
        String nestedTarget = BASE.replace("self.alias = raw", "( (self).alias ) = (raw)");
        assertNotEquals(fingerprint(nestedTarget), fingerprint(nestedTarget.replace("(self).alias", "(self).other")));
        String spread = BASE.replace("self.alias = raw", "self.alias = (\n            raw\n        )");
        assertNotEquals(fingerprint(spread), fingerprint(spread.replace("self.alias = (", "self.other = (")));
        assertNotEquals(fingerprint(spread), fingerprint(spread.replace("            raw\n", "            other\n")));
        // a target spread over lines, in parentheses or after a backslash
        String spreadTarget = BASE.replace("self.alias = raw", "(\n            self.alias\n        ) = raw");
        assertNotEquals(fingerprint(spreadTarget), fingerprint(spreadTarget.replace("self.alias\n", "self.other\n")));
        String openSelf = BASE.replace("self.alias = raw", "(self\n            .alias) = raw");
        assertNotEquals(fingerprint(openSelf), fingerprint(openSelf.replace(".alias)", ".other)")));
        String backslash = BASE.replace("self.alias = raw", "self.alias \\\n            = raw");
        assertNotEquals(fingerprint(backslash), fingerprint(backslash.replace("self.alias \\", "self.other \\")));
        String backslashValue = BASE.replace("self.alias = raw", "self.alias = \\\n            raw");
        assertNotEquals(fingerprint(backslashValue), fingerprint(backslashValue.replace("self.alias = \\", "self.other = \\")));
    }

    @Test
    void aCallOnSelfSpreadOverLinesIsNot() {
        String call = BASE.replace("        local = raw.strip()", "        self.configure(\n            raw)\n        local = raw.strip()");
        assertEquals(fingerprint(call), fingerprint(call.replace("            raw)", "            raw.strip())")));
    }

    @Test
    void theArgumentsPassedToTheBaseInitializerArePartOfTheClass() {
        assertNotEquals(fingerprint(BASE), fingerprint(BASE.replace("super().__init__()", "super().__init__(raw)")));
    }

    @Test
    void anAttributeMovedUnderAConditionIsNoLongerPartOfTheClass() {
        // the processor models only the direct assignments of the initializer
        assertNotEquals(fingerprint(BASE), fingerprint(BASE.replace("        self.alias = raw", "        if raw:\n            self.alias = raw")));
    }

    @Test
    void theArgumentsPassedToAnExplicitSuperInitializerArePartOfTheClass() {
        String explicit = BASE.replace("super().__init__()", "super(Base, self).__init__()");
        assertNotEquals(fingerprint(explicit), fingerprint(explicit.replace("super(Base, self).__init__()", "super(Base, self).__init__(raw)")));
    }

    @Test
    void theRestOfABodyIsNot() {
        assertEquals(fingerprint(BASE), fingerprint(BASE.replace("raw.strip()", "raw.upper()")));
        assertEquals(fingerprint(BASE), fingerprint(BASE.replace("return self.alias", "return self.alias.upper()")));
        // an attribute set to anything but a parameter is no property of the class: a body edit, which dev mode patches in place
        assertEquals(fingerprint(BASE), fingerprint(BASE.replace("        local = raw.strip()", "        self.extra = 'x'\n        local = raw.strip()")));
        assertEquals(fingerprint(BASE), fingerprint(BASE.replace("        local = raw.strip()", "        self.pages: int = 0\n        local = raw.strip()")));
    }

    @Test
    void anAssignmentOnSelfOutsideTheInitializerIsNot() {
        String source = """
            class Counter:
                def increment(self):
                    self.count = 1

                    def __init__(self):
                        self.nested = 1
            """;
        assertEquals(fingerprint(source), fingerprint(source.replace("self.count = 1", "self.total = 1")));
        assertEquals(fingerprint(source), fingerprint(source.replace("self.nested = 1", "self.other = 1")));
    }

    @Test
    void theInitializerOfAClassDefinedInAFunctionIsNot() {
        String source = """
            def build():
                class Local:
                    def __init__(self):
                        self.value = 1
                return Local()
            """;
        assertEquals(fingerprint(source), fingerprint(source.replace("self.value = 1", "self.other = 1")));
    }

    @Test
    void streamingSha256HexMatchesStandardDigestAcrossMultipleBuffers(@TempDir Path dir) throws Exception {
        byte[] content = "0123456789abcdef".repeat(1_200).getBytes(StandardCharsets.UTF_8);
        Path file = dir.resolve("sample.jar");
        Files.write(file, content);

        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        assertEquals(expected, IncrementalFileDigests.sha256Hex(file));
    }

    private static String fingerprint(String source) {
        return IncrementalCompilation.pythonSharedFingerprint(source);
    }
}
