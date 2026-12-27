package com.mercacount.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.ArrayList;

@Component
public class LidlStores {
    // ES es el almacén de referencia ya existente, para zonas sin coordenadas.
    public static final String DEFAULT_CODE = "ES0573";
    private static final Store DEFAULT = new Store(DEFAULT_CODE, "Cuenca", "16002");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private final ObjectMapper mapper = new ObjectMapper();
    private List<Store> entries = List.of();
    private Instant expires = Instant.EPOCH;

    public record Store(String code, String name, String postalCode, String locality, String address, double lat, double lon) {
        public Store(String code, String name, String postalCode) {
            this(code, name, postalCode, "", "", 0, 0);
        }
        public String label(String postal, String chosen) {
            return name + (chosen != null || postalCode.equals(postal) ? "" : " (referencia)");
        }
        public String warehouse() { return warehouseCode(code); }
    }

    public static String warehouseCode(String code) {
        return DEFAULT_CODE.equals(code) ? "ES" : code;
    }

    static Store match(List<Store> stores, String postalCode) {
        var center = PostalCenters.get(postalCode);
        var order = Comparator.comparingDouble((Store s) ->
                center == null ? 0 : center.distance(s.lat(), s.lon())).thenComparing(Store::code);
        var exact = stores.stream().filter(s -> s.postalCode().equals(postalCode)).min(order);
        if (exact.isPresent()) return exact.get();
        if (center != null) {
            var nearest = stores.stream().filter(s -> s.lat() != 0).min(order);
            if (nearest.isPresent()) return nearest.get();
        }
        if (center == null) return DEFAULT;
        throw new com.mercacount.exceptions.CatalogUnavailableException("Lidl store directory unavailable");
    }

    public Store forPostalCode(String postalCode) {
        if (postalCode == null || postalCode.isBlank()) return DEFAULT;
        return match(directory(), postalCode);
    }

    public Store selected(String code, String postal) {
        if (code == null) return forPostalCode(postal);
        return directory().stream().filter(s -> s.code().equals(code)).findFirst()
                .orElse(new Store(code, code, ""));
    }

    public synchronized List<Store> directory() {
        if (Instant.now().isAfter(expires)) {
            try {
                var request = HttpRequest.newBuilder(URI.create("https://stores.lidlplus.com/api/v4/ES"))
                        .timeout(Duration.ofSeconds(7)).build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
                var stores = new ArrayList<Store>();
                for (JsonNode node : mapper.readTree(response.body())) {
                    String code = node.path("storeKey").asText("");
                    if (code.matches("ES[0-9]{4}") && node.path("isLidlPlus").asBoolean()) {
                        stores.add(new Store(code, node.path("name").asText(code), node.path("postalCode").asText(""),
                                node.path("locality").asText(""), node.path("address").asText(""),
                                node.path("location").path("latitude").asDouble(),
                                node.path("location").path("longitude").asDouble()));
                    }
                }
                if (stores.isEmpty()) throw new IOException("Empty store directory");
                entries = List.copyOf(stores);
                expires = Instant.now().plus(Duration.ofDays(1));
            } catch (IOException e) {
                expires = Instant.now().plusSeconds(300);
                LoggerFactory.getLogger(getClass()).warn("Lidl store directory unavailable", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return entries;
    }
}
