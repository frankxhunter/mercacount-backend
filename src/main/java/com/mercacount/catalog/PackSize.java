package com.mercacount.catalog;

import com.mercacount.dto.CatalogDtos.ProductResponse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/** Quantities in kg, litres or individual pieces. Never infer weight from price alone. */
public record PackSize(BigDecimal amount, String unit) {
    private static final Pattern SIZE = Pattern.compile(
            "(?<![\\d.,])(?:(\\d+)\\s*[x×]\\s*)?(\\d+(?:[.,]\\d+)?)\\s*(kg|gr?|ml|cl|l|litros?|ud[s]?|unidades|stk)\\b");

    private static final Pattern MULTIPACK = Pattern.compile(
            "\\bpack (?:de )?(\\d+) (?:briks?|bricks?|botellas?|latas?|unidades) de (?=\\d)");

    private static final Pattern UNCERTAIN = Pattern.compile(
            "\\b(?:aprox\\w*|granel|variable|cupon\\w*|tarjeta|club|lidl plus|socios?|segunda unidad|[0-9]+[aª] unidad|[0-9]+\\s*[x×]\\s*[0-9]+(?![.,0-9])\\s*(?:$|gratis|oferta))\\b"
            + "|\\d\\s*[-–/]\\s*\\d|\\d\\s*[x×]\\s*\\d+\\s*[x×]|\\d[.,]\\d+\\s*[x×]");

    private static String normalizePack(String name) {
        return MULTIPACK.matcher(name).replaceAll("$1 x ");
    }

    static String withoutSize(String name) {
        return SIZE.matcher(normalizePack(name)).replaceAll(" ").replaceAll("[.,]+$", "").strip();
    }

    public static PackSize parse(ProductResponse product) {
        String label = normalizePack(TextNormalizer.normalize(product.packaging()));
        if (UNCERTAIN.matcher(TextNormalizer.normalize(product.name())).find() || UNCERTAIN.matcher(label).find()) return null;
        if (label.isBlank() && ("dia".equals(product.store()) || "carrefour".equals(product.store())))
            label = normalizePack(TextNormalizer.normalize(product.name()));
        var m = SIZE.matcher(label);
        if (!m.find() || label.substring(0, m.start()).matches(".*(?:[x×+.,])\\s*$")) return null;
        BigDecimal value = new BigDecimal(m.group(2).replace(',', '.'));
        String unit = switch (m.group(3)) {
            case "kg", "g", "gr" -> "kg";
            case "l", "cl", "ml", "litro", "litros" -> "l";
            default -> "ud";
        };
        value = value.movePointLeft(switch (m.group(3)) {
            case "g", "gr", "ml" -> 3;
            case "cl" -> 2;
            default -> 0;
        });
        String count = m.group(1);
        if (value.signum() <= 0 || m.find()) return null;
        BigDecimal total = count == null ? value : value.multiply(new BigDecimal(count));
        if (total.signum() <= 0 || ("ud".equals(unit) && value.stripTrailingZeros().scale() > 0)
                || total.multiply(BigDecimal.valueOf(Integer.MAX_VALUE)).compareTo(BigDecimal.valueOf(product.unitPriceCents())) < 0)
            return null;
        String reference = TextNormalizer.normalize(product.referenceFormat());
        if (java.util.Set.of("kg", "l", "ud").contains(reference) && !unit.equals(reference)) return null;
        // Some Mercadona packs already report the combined size (e.g. Pack-6 6 x 6 l).
        if (product.referencePriceCents() != null && product.referencePriceCents() > 0
                && unit.equalsIgnoreCase(product.referenceFormat())) {
            if (!consistent(product, total)) {
                if (count == null || !"mercadona".equals(product.store()) || !consistent(product, value)) return null;
                total = value;
            }
        } else if (count != null && "mercadona".equals(product.store()) && !total.equals(value)) {
            return null;
        }
        return new PackSize(total.stripTrailingZeros(), unit);
    }

    private static boolean consistent(ProductResponse p, BigDecimal amount) {
        double expected = amount.doubleValue() * p.referencePriceCents();
        return Math.abs(expected - p.unitPriceCents()) <= 1 + amount.doubleValue() * 0.5;
    }

    public int pricePerUnit(int cents) {
        return BigDecimal.valueOf(cents).divide(amount, 0, RoundingMode.HALF_UP).intValueExact();
    }

    public int packsFor(PackSize source, int quantity) {
        return source.amount.multiply(BigDecimal.valueOf(quantity)).divide(amount, 0, RoundingMode.CEILING).intValueExact();
    }
}
