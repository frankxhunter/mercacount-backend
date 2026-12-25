package com.mercacount.catalog;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class TextNormalizer {
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SPACE = Pattern.compile("\\s+");

    private TextNormalizer() {
    }

    /** Minúsculas, sin acentos y con espacios colapsados: "  Leche  ENTERA " -> "leche entera". */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String s = MARKS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("");
        return SPACE.matcher(s.toLowerCase(Locale.ROOT).trim()).replaceAll(" ");
    }
}
