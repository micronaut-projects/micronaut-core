package io.micronaut.core.naming;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameUtilsEnvironmentNameTest {

    @Test
    void isEnvironmentNameSupportsSupplementaryUppercaseCodePoints() {
        // U+10400 DESERET CAPITAL LETTER LONG I (\uD801\uDC00) is Category Lu
        assertTrue(NameUtils.isEnvironmentName("\uD801\uDC00_FOO"));
        assertTrue(NameUtils.isEnvironmentName("FOO_\uD801\uDC00_1"));
        // U+10428 DESERET SMALL LETTER LONG I (\uD801\uDC28) is Category Ll
        assertFalse(NameUtils.isEnvironmentName("\uD801\uDC28_FOO"));
        assertFalse(NameUtils.isEnvironmentName(""));
        assertFalse(NameUtils.isEnvironmentName("foo_bar"));
        assertTrue(NameUtils.isEnvironmentName("FOO_BAR_123"));
    }
}
