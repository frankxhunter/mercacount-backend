package com.mercacount.catalog;

import com.mercacount.dto.CatalogDtos.ProductResponse;

import java.util.*;
import java.util.function.ToDoubleFunction;
import java.util.regex.Pattern;

public final class PriceMatcher {
    public enum Policy { standard, exact, cheapest }
    public record Offer(ProductResponse product, PackSize size, int quantity, long totalCents, int perUnitCents) {}
    public record Match(String status, Offer selected, List<Offer> alternatives) {}
    public record Entry(ProductResponse product, PackSize size, String name, String generic,
                        Set<String> tokens, Set<String> restrictions) {
        public Offer offer(int quantity) {
            return new Offer(product, size, quantity, (long) product.unitPriceCents() * quantity,
                    size == null ? 0 : size.pricePerUnit(product.unitPriceCents()));
        }
    }

    private static final Pattern PRIVATE = Pattern.compile("\\b(carrefour(?: classic[oas]*| extra)?|dia(?: arrozona| lactea| al diante| vegecampo| al punto)?|hacendado|bosque verde|deliplus|compy|milbona|naturis|"
            + "campo largo|golden sun|oli ?sone|nixe|solevita|combino|baresa|roncero|maribel|cien|formil|freeway|fin carre|"
            + "alesto|crownfield|bellarom|realvalle|chef select|dulano|vitasia|freshona|saskia|pilos|kania|"
            + "belbake|tastino|ocean sea|sondey|vemondo|w5|la cestera|argus|floralys|trattoria alfredo)\\b");
    private static final Pattern RESTRICTIONS = Pattern.compile("\\b(sin (?:lactosa|gluten|azucar(?:es)?|sal|alcohol|cafeina|grasa)|"
            + "entera|desnatada|semidesnatada|integral|ecologic[oa]s?|vegano|vegana|zero|descafeinado|virgen extra|virgen|light|0%)");
    private static final Set<String> IGNORED = Set.of("para","sin","con","del","por","una","extra","fresco","natural","integral","sabor");
    private record Ranked(Offer offer, String status, double score) {}

    private static final Pattern CONTAINER = Pattern.compile("\\b(?:briks?|bricks?|botellas?|pack|latas?|bolsas?|tarros?)\\b");
    private static String genericName(String name) {
        String unbranded = PRIVATE.matcher(name).replaceAll(" ");
        return CONTAINER.matcher(unbranded).replaceAll(" ").replaceAll("[´’]+", "")
                .replaceAll("\\s+", " ").strip();
    }

    public static String lookupTerm(String productName) {
        String generic = genericName(PackSize.withoutSize(TextNormalizer.normalize(productName)));
        return Arrays.stream(generic.split("[^a-z0-9]+")).filter(t -> t.length() > 1)
                .limit(4).collect(java.util.stream.Collectors.joining(" "));
    }

    public static Entry describe(ProductResponse product) {
        String name = TextNormalizer.normalize(product.name()).replace('-', ' ');
        PackSize size = PackSize.parse(product);
        if (size != null && ("dia".equals(product.store()) || "carrefour".equals(product.store())))
            name = PackSize.withoutSize(name);
        String generic = genericName(name)
                .replaceFirst("^huevos (grandes|medianos) ", "huevos ")
                .replaceFirst("^sin lactosa (entera|desnatada|semidesnatada)$", "leche $1 sin lactosa")
                .replaceFirst("^garbanzos$", "garbanzo")
                .replaceFirst("^cafe mezcla molido$", "cafe molido mezcla");
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : generic.split("[^a-z0-9]+")) {
            if (token.length() >= 3 && !IGNORED.contains(token))
                tokens.add(token.length() > 4 ? token.replaceFirst("s$", "") : token);
        }
        Set<String> restrictions = new HashSet<>();
        var matcher = RESTRICTIONS.matcher(name + " " + TextNormalizer.normalize(product.packaging()));
        while (matcher.find()) restrictions.add(matcher.group());
        return new Entry(product, size, name, generic, tokens, restrictions);
    }

    public static Offer convert(Entry from, int quantity, Entry to) {
        if (quantity <= 0 || from.size == null || to.size == null || !from.size.unit().equals(to.size.unit())
                || from.product.store().equals(to.product.store()) || from.product.unitPriceCents() <= 0
                || to.product.unitPriceCents() <= 0 || !from.restrictions.equals(to.restrictions)) return null;
        try {
            int packs = to.size.packsFor(from.size, quantity);
            if ((long) packs * to.product.unitPriceCents() > Integer.MAX_VALUE) return null;
            return to.offer(packs);
        } catch (ArithmeticException impossibleSize) {
            return null;
        }
    }

    public static Match match(Entry from, int quantity, Collection<Entry> catalog, Policy policy,
                              ToDoubleFunction<String> similarity, Long chosen, Long reviewed) {
        List<Ranked> results = new ArrayList<>();
        for (Entry to : catalog) {
            if (from.size == null || to.size == null || !from.size.unit().equals(to.size.unit())
                    || from.product.store().equals(to.product.store()) || !from.restrictions.equals(to.restrictions)) continue;
            boolean requested = to.product.id().equals(chosen);
            boolean trusted = to.product.id().equals(reviewed);
            boolean same = from.name.equals(to.name);
            boolean equivalent = same || (!from.tokens.isEmpty() && from.generic.equals(to.generic));
            int overlap = 0;
            for (String token : from.tokens) if (to.tokens.contains(token)) overlap++;
            if (overlap == 0 && !requested && !trusted && !equivalent) continue;
            double semantic = equivalent ? 0 : similarity.applyAsDouble(to.product.name());
            if (!requested && !trusted && !equivalent) {
                if (!from.tokens.iterator().next().equals(to.tokens.iterator().next())
                        && (overlap < 2 || semantic < .75)) continue;
                double ratio = to.size.amount().doubleValue() / from.size.amount().doubleValue();
                if (ratio < .10 || ratio > 10) continue;
            }
            Offer offer = convert(from, quantity, to);
            if (offer == null) continue;
            double lexical = 2.0 * overlap / Math.max(1, from.tokens.size() + to.tokens.size());
            boolean reliable = same || (policy != Policy.exact && (equivalent || trusted));
            if (!requested && !reliable && overlap == 1 && from.tokens.size() > 1 && to.tokens.size() > 1
                    && semantic < .78) continue;
            if (!requested && !reliable && (policy == Policy.exact || (lexical < .47 && semantic < .77))) continue;
            String status = requested ? "confirmed" : same ? "same" : reliable ? "equivalent" : "review";
            double score = requested ? 100 : reliable ? 10 : lexical + semantic * .4;
            if (policy != Policy.cheapest || !reliable) {
                if (same) score += 2;
                if (from.size.equals(to.size)) score += .3;
                if (trusted) score += .5;
            }
            results.add(new Ranked(offer, status, score));
        }
        results.sort(Comparator.comparingDouble(Ranked::score).reversed()
                .thenComparingLong(r -> r.offer.totalCents).thenComparing(r -> r.offer.product.id()));
        Ranked best = results.isEmpty() ? null : results.getFirst();
        String status = best == null ? "missing" : best.status;
        if (chosen != null && !"confirmed".equals(status)) {
            status = chosen == 0 ? "excluded" : best == null ? "missing" : "review";
        }
        boolean include = Set.of("same","equivalent","confirmed").contains(status);
        return new Match(status, include ? best.offer : null, results.stream().limit(4).map(Ranked::offer).toList());
    }

    private PriceMatcher() {}
}
