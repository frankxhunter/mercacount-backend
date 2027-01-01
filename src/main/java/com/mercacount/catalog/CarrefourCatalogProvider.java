package com.mercacount.catalog;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Catálogo online de referencia de Carrefour España, publicado por ORDO. */
@Component
public class CarrefourCatalogProvider implements CatalogProvider {
    private static final String SOURCE = "https://app.ordomarket.es/";
    private static final byte[] PREFIX = "window.ORDO_DATA=".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern ID = Pattern.compile("/([a-zA-Z0-9_-]{1,30})/p$");
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    @Override public String storeId() { return "carrefour"; }
    @Override public Optional<String> resolveWarehouse(String postalCode) { return Optional.of("ES"); }

    private byte[] download(String file) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(SOURCE + file)).timeout(Duration.ofSeconds(45)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("ORDO " + file + ": HTTP " + response.statusCode());
        return response.body();
    }

    @Override
    public void fetchCatalog(String warehouseCode, Consumer<List<ProductData>> batchConsumer) {
        try {
            var meta = json.readTree(download("data-version.json"));
            byte[] data = download("data.js");
            var prices = json.readTree(download("prices.json"));
            if (!meta.equals(json.readTree(download("data-version.json"))))
                throw new IOException("ORDO version changed during download");
            var products = parse(meta, data, prices, Instant.now());
            for (int i = 0; i < products.size(); i += 250)
                batchConsumer.accept(products.subList(i, Math.min(i + 250, products.size())));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // Los precios diarios se indexan por posición global, incluidas las otras cadenas.
    // Verificamos el catálogo completo antes de entregar el primer lote.
    List<ProductData> parse(JsonNode meta, byte[] data, JsonNode prices, Instant now) throws IOException {
        Instant generated;
        try {
            generated = Instant.parse(prices.path("gen").asText());
        } catch (java.time.format.DateTimeParseException e) {
            throw new IOException("Missing or invalid ORDO price timestamp", e);
        }
        Instant expires = generated.plus(Duration.ofHours(48));
        if (!expires.isAfter(now) || generated.isAfter(now.plusSeconds(300)))
            throw new IOException("Invalid ORDO price age");
        if (meta.path("version").asText().isBlank() || !meta.path("version").equals(prices.path("base"))
                || !prices.path("d").isArray() || !Arrays.equals(PREFIX, Arrays.copyOf(data, PREFIX.length)))
            throw new IOException("Incompatible ORDO data");
        var changes = new HashMap<Integer, JsonNode>();
        for (var delta : prices.path("d")) changes.put(delta.required(0).asInt(), delta);

        var products = new ArrayList<ProductData>();
        var ids = new HashSet<String>();
        // Leemos solo JSON, nunca ejecutamos scripts ni cargamos el árbol de las demás cadenas.
        try (var parser = json.createParser(data, PREFIX.length, data.length - PREFIX.length)) {
            if (parser.nextToken() != JsonToken.START_OBJECT || !"stores".equals(parser.nextFieldName()))
                throw new IOException("Invalid ORDO catalog");
            parser.nextToken();
            JsonNode stores = json.readTree(parser);
            int chain = 0;
            while (chain < stores.size() && !storeId().equals(stores.path(chain).path("k").asText())) chain++;
            if (chain == stores.size() || !"p".equals(parser.nextFieldName()) || parser.nextToken() != JsonToken.START_ARRAY)
                throw new IOException("Missing Carrefour catalog");
            String images = stores.path(chain).path("img").asText();
            int index = 0;
            while (parser.nextToken() == JsonToken.START_ARRAY) {
                JsonNode row = json.readTree(parser);
                var delta = changes.get(index++);
                if (row.path(0).asInt(-1) != chain) continue;
                var id = ID.matcher(row.path(6).asText());
                String name = row.path(1).asText("").trim();
                int cents = cents(delta == null ? row.path(2) : delta.path(1));
                if (!id.find() || !ids.add(id.group(1)) || name.isEmpty() || cents <= 0)
                    throw new IOException("Invalid Carrefour product at " + index);
                int reference = cents(delta == null ? row.path(9) : delta.path(2));
                String path = row.path(4).asText();
                String image = images.startsWith("https://static.carrefour.es/") && path.startsWith("/")
                        ? images + path : null;
                products.add(new ProductData(id.group(1), name, null, row.path(3).asText(null), cents,
                        reference > 0 ? reference : null, reference > 0 ? (row.path(10).asInt() == 1 ? "l" : "kg") : null,
                        image, expires));
            }
            if (parser.currentToken() != JsonToken.END_ARRAY || index != meta.path("products").asInt()
                    || products.isEmpty() || products.size() != meta.path("stores").path(storeId()).asInt())
                throw new IOException("Incomplete Carrefour catalog");
        }
        return products;
    }

    private static int cents(JsonNode price) {
        return price.decimalValue().movePointRight(2).intValueExact();
    }
}
