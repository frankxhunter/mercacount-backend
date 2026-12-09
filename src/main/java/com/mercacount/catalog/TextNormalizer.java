package com.mercacount.catalog;

import java.text.Normalizer;
import java.util.Locale;

public final class TextNormalizer {
    private TextNormalizer() {
    }

    /** Minúsculas, sin acentos y con espacios colapsados: "  Leche  ENTERA " -> "leche entera". */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String s = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return s.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }
}
