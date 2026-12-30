package com.mercacount.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Surtido online de Dia. Cada consulta usa una sesión anónima efímera. */
@Component
public class DiaSearch {
    private static final String SEARCH = "https://www.dia.es/api/v1/search-back/search/reduced?page_size=100";
    private final ObjectMapper json = new ObjectMapper();

    public static final class NoDelivery extends IllegalStateException {
        public NoDelivery() { super("Dia does not deliver to this postal code"); }
    }

    public List<ProductData> lookup(String query, String postalCode) {
        var args = new ArrayList<>(List.of("curl", "--disable"));
        if (!"ES".equals(postalCode)) {
            if (!postalCode.matches("[0-9]{5}")) throw new IllegalArgumentException("Invalid postal code");
            // --cookie "" mantiene la sesión en memoria solo entre estas dos peticiones.
            args.addAll(List.of("--silent", "--fail", "--connect-timeout", "2", "--max-time", "3",
                    "--cookie", "", "--request", "PUT", "--header", "Content-Type: application/json",
                    "--data", "null", "--output", "/dev/null",
                    "https://www.dia.es/api/v1/common-aggregator/save-shipping-address?new_postal_code=" + postalCode,
                    "--next"));
        }
        args.addAll(List.of("--silent", "--fail", "--cookie", "", "--connect-timeout", "2",
                "--max-time", "5", "--get", "--data-urlencode", "q@-", SEARCH));
        // El sitio acepta curl (incluido en Temurin Jammy) y rechaza el cliente HTTP del JDK.
        try {
            var process = new ProcessBuilder(args)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (var stream = process.getInputStream()) {
                try (var input = process.getOutputStream()) {
                    input.write(query.getBytes(StandardCharsets.UTF_8));
                }
                byte[] body = stream.readNBytes(1_000_001);
                if (body.length > 1_000_000) throw new IllegalStateException("Dia response too large");
                if (process.waitFor() != 0) throw new IllegalStateException("Dia search unavailable");
                return parse(json.readTree(body), Instant.now(), postalCode);
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Dia search interrupted", e);
        } catch (IOException e) {
            throw new IllegalStateException("Dia search unavailable", e);
        }
    }

    static List<ProductData> parse(JsonNode root, Instant now, String postalCode) {
        // Si no hay reparto Dia puede responder con el catálogo de Madrid.
        if (!"ES".equals(postalCode)) {
            String actual = root.path("cart").path("postal_code").asText("");
            if (actual.isBlank()) throw new IllegalStateException("Missing Dia postal code");
            if (!actual.equals(postalCode)) throw new NoDelivery();
        }
        var items = root.path("search_items");
        if (!items.isArray()) throw new IllegalStateException("Invalid Dia response");
        var products = new ArrayList<ProductData>();
        for (var item : items) {
            String id = item.path("sku_id").asText("");
            String name = item.path("display_name").asText("").trim();
            var prices = item.path("prices");
            if (!id.matches("[0-9]{1,26}") || name.isEmpty() || name.length() > 255
                    || item.path("units_in_stock").asInt() <= 0 || !"EUR".equals(prices.path("currency").asText())) continue;

            // El precio por medida también incluye el descuento del Club Dia.
            boolean club = prices.path("is_club_price").asBoolean();
            int price = cents(prices.path(club ? "strikethrough_price" : "price"));
            if (price <= 0) continue;
            int reference = club ? 0 : cents(prices.path("price_per_unit"));
            String unit = switch (prices.path("measure_unit").asText()) {
                case "KILO" -> "kg";
                case "LITRO" -> "l";
                case "DOCENA" -> "docena";
                case "UNIDAD" -> "ud";
                case "METRO" -> "m";
                default -> null;
            };
            boolean hasReference = reference > 0 && unit != null;
            String image = item.path("image").asText("");
            products.add(new ProductData("dia-" + id, name, null, item.path("l2_category_description").asText(null),
                    price, hasReference ? reference : null, hasReference ? unit : null,
                    image.startsWith("/product_images/") && image.length() <= 490 ? "https://www.dia.es" + image : null,
                    now.plus(Duration.ofDays(1))));
        }
        return products;
    }

    private static int cents(JsonNode amount) {
        if (!amount.isNumber()) return 0;
        try {
            return amount.decimalValue().movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (ArithmeticException e) {
            return 0;
        }
    }
}
