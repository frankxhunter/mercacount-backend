package com.mercacount.catalog.mercadona;

import com.fasterxml.jackson.databind.JsonNode;
import com.mercacount.catalog.ProductData;

import java.math.BigDecimal;

/** Único sitio que conoce el JSON de Mercadona. Si cambia la API, se arregla aquí. */
final class MercadonaProductMapper {

    private MercadonaProductMapper() {
    }

    /** Devuelve null si el producto no tiene id, nombre o precio utilizable. */
    static ProductData fromJson(JsonNode n, String category) {
        String id = text(n, "id");
        String name = text(n, "display_name");
        JsonNode pi = n.path("price_instructions");
        Integer unitPrice = cents(pi.path("unit_price"));
        if (id == null || name == null || unitPrice == null || unitPrice <= 0) {
            return null;
        }
        // En venta al peso, unit_price es la estimación por pieza, nunca el precio por kilo.
        if (pi.path("approx_size").asBoolean() && "kg".equalsIgnoreCase(text(pi, "size_format"))) {
            Integer bulk = cents(pi.path("bulk_price"));
            var size = pi.path("unit_size");
            if (bulk == null || bulk <= 0 || !size.isNumber() || size.decimalValue().signum() <= 0
                    || size.decimalValue().multiply(BigDecimal.valueOf(bulk))
                       .subtract(BigDecimal.valueOf(unitPrice)).abs().compareTo(BigDecimal.ONE) > 0) return null;
        }
        return new ProductData(
                id,
                name,
                packaging(n, pi),
                category != null ? category : firstCategoryName(n),
                unitPrice,
                cents(pi.path("reference_price")),
                text(pi, "reference_format"),
                text(n, "thumbnail"));
    }

    private static String packaging(JsonNode n, JsonNode pi) {
        String pack = text(n, "packaging");
        String unit = text(pi, "size_format");
        if (pi.path("approx_size").asBoolean()) return pack == null ? "Peso aprox." : pack + " aprox.";
        if (unit == null || !pi.path("unit_size").isNumber()
                || pi.path("unit_size").asDouble() <= 0) return pack;
        String size = pi.path("unit_size").decimalValue().stripTrailingZeros().toPlainString();
        int count = pi.path("total_units").asInt();
        String amount = (count > 1 ? count + " x " : "") + size + " " + unit;
        return pack == null ? amount : pack + " " + amount;
    }

    private static String firstCategoryName(JsonNode n) {
        return text(n.path("categories").path(0), "name");
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return (v.isMissingNode() || v.isNull() || v.asText().isBlank()) ? null : v.asText().trim();
    }

    /** "1.25" o "1,25" -> 125. Null si no es un importe válido. */
    private static Integer cents(JsonNode v) {
        if (v.isMissingNode() || v.isNull() || v.asText().isBlank()) {
            return null;
        }
        try {
            BigDecimal euros = new BigDecimal(v.asText().trim().replace(',', '.'));
            if (euros.signum() < 0) {
                return null;
            }
            return euros.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }
}
