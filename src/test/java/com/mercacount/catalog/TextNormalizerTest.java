package com.mercacount.catalog;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TextNormalizerTest {

    @Test
    void removesAccentsCaseAndExtraSpaces() {
        assertEquals("leche entera", TextNormalizer.normalize("  Léche   ENTERA "));
        assertEquals("jamon serrano", TextNormalizer.normalize("Jamón Serrano"));
    }

    @Test
    void nullBecomesEmpty() {
        assertEquals("", TextNormalizer.normalize(null));
    }
}
