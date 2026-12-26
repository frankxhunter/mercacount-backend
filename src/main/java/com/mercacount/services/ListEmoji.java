package com.mercacount.services;

import com.mercacount.exceptions.BadRequestException;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import java.util.regex.Pattern;

public final class ListEmoji {
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}]+");
    private static final String DEFAULT = "🛒";
    private static final List<Choice> CHOICES = List.of(
            new Choice("🐾", "mascota mascotas perro perros gato gatos"),
            new Choice("🍼", "bebe bebes panales"),
            new Choice("🍕", "pizza pizzas"),
            new Choice("🎂", "cumple cumpleanos pastel tarta"),
            new Choice("🎄", "navidad navidena nochebuena"),
            new Choice("🎉", "fiesta fiestas celebracion"),
            new Choice("🏕️", "acampada acampadas camping campamento campamentos camper caravana"),
            new Choice("⛰️", "montana montanas senderismo sendero senderos trekking excursion excursiones"),
            new Choice("🔥", "barbacoa parrilla asado"),
            new Choice("🧺", "picnic merienda lavanderia ropa"),
            new Choice("🏖️", "playa vacaciones verano"),
            new Choice("🧳", "equipaje maleta maletas"),
            new Choice("✈️", "viaje viajes escapada"),
            new Choice("☕", "desayuno desayunos cafe"),
            new Choice("🍞", "pan panaderia tostadas"),
            new Choice("🥛", "leche lacteos yogur"),
            new Choice("🍎", "fruta frutas manzana manzanas"),
            new Choice("🥦", "verdura verduras vegetales"),
            new Choice("🥗", "ensalada ensaladas saludable vegano vegana dieta"),
            new Choice("🍝", "pasta espagueti espaguetis"),
            new Choice("🍷", "vino vinos bebidas"),
            new Choice("🧽", "limpieza limpiar detergente hogar"),
            new Choice("💊", "farmacia botiquin medicinas"),
            new Choice("🎁", "regalo regalos"),
            new Choice("🎒", "colegio escuela cole escolar clases mochila mochilas curso"),
            new Choice("🪴", "jardin plantas jardineria huerto maceta macetas"),
            new Choice("👪", "familia familias familiar familiares"),
            new Choice("🏠", "casa piso"),
            new Choice("📝", "pendientes tareas")
    );

    private static final List<String> FALLBACKS = Stream.concat(
            Stream.of(DEFAULT, "🧺", "📝"), CHOICES.stream().map(Choice::emoji))
            .distinct().toList();

    private ListEmoji() {}

    public static String suggest(String name, Set<String> used) {
        String normalized = Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        String[] words = SEPARATORS.split(ACCENTS.matcher(normalized).replaceAll(""));
        var matching = CHOICES.stream()
                .filter(choice -> Arrays.stream(words).anyMatch(choice.words()::contains))
                .map(Choice::emoji);
        return Stream.concat(matching, FALLBACKS.stream())
                .filter(emoji -> !used.contains(emoji))
                .findFirst()
                .orElse(null);
    }

    static String validate(String emoji) {
        if (DEFAULT.equals(emoji) || CHOICES.stream().anyMatch(choice -> choice.emoji().equals(emoji))) {
            return emoji;
        }
        throw new BadRequestException("Unknown list emoji");
    }

    private record Choice(String emoji, List<String> words) {
        Choice(String emoji, String words) {
            this(emoji, List.of(words.split(" ")));
        }
    }
}
