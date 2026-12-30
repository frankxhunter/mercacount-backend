package com.mercacount.models;

import com.mercacount.exceptions.BadRequestException;

import java.util.List;
import java.util.Locale;

public final class StoreSelection {
    private static final List<String> ORIGINAL = List.of("mercadona", "lidl");
    public static final List<String> ALL = List.of("mercadona", "lidl", "carrefour", "dia");

    private StoreSelection() {}

    public static List<String> parse(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if ("both".equals(normalized)) return ORIGINAL;
        var requested = List.of(normalized.split(",", -1));
        var selected = ALL.stream().filter(requested::contains).toList();
        if (selected.size() != requested.size()) throw new BadRequestException("Unknown store");
        return selected;
    }

    public static String canonical(String value) {
        var selected = parse(value);
        return ORIGINAL.equals(selected) ? "both" : String.join(",", selected);
    }

    public static List<String> comparison(String value, List<String> requested) {
        if (requested == null) {
            var selected = parse(value);
            if (selected.size() > 1) return selected;
            return ORIGINAL.containsAll(selected) ? ORIGINAL : ALL;
        }
        var selected = ALL.stream().filter(requested::contains).toList();
        if (selected.size() < 2 || selected.size() != requested.size())
            throw new BadRequestException("Invalid comparison stores");
        return selected;
    }

    public static List<String> localChains(String value) {
        return parse(value).stream().filter(ORIGINAL::contains).toList();
    }
}
