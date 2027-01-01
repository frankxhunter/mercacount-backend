package com.mercacount.catalog.mercadona;

import com.fasterxml.jackson.databind.JsonNode;
import com.mercacount.exceptions.CatalogUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;
import java.util.Optional;

/**
 * Cliente de la API NO oficial de tienda.mercadona.es (consultas anónimas).
 * Devuelve JsonNode a propósito: si cambia un campo, solo se toca el mapper.
 */
@Component
class MercadonaClient {

    private static final int MAX_ATTEMPTS = 3;

    private final RestClient http;
    private final String language;

    MercadonaClient(RestClient.Builder builder,
                    @Value("${mercadona.base-url}") String baseUrl,
                    @Value("${mercadona.language}") String language) {
        this.language = language;
        this.http = builder
                .baseUrl(baseUrl)
                .defaultHeader("User-Agent", "MercaCount/0.1")
                .build();
    }

    JsonNode categories(String warehouse) {
        return get("/categories/", warehouse);
    }

    JsonNode category(int id, String warehouse) {
        return get("/categories/" + id + "/", warehouse);
    }

    /**
     * Almacén que sirve un código postal. Mercadona lo devuelve en la cabecera x-customer-wh;
     * si no la manda, no reparte allí. (El nombre del campo del cuerpo no está verificado: ver README.)
     */
    Optional<String> warehouseForPostalCode(String postalCode) {
        try {
            ResponseEntity<Void> response = http.post()
                    .uri("/postal-codes/actions/change-pc/")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("new_postal_code", postalCode))
                    .retrieve()
                    .toBodilessEntity();
            String wh = response.getHeaders().getFirst("x-customer-wh");
            return Optional.ofNullable(wh).map(String::trim).filter(s -> !s.isEmpty());
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().value() == 429) {
                throw new CatalogUnavailableException("Mercadona is rate limiting requests", e);
            }
            return Optional.empty(); // 4xx: código postal no válido o sin reparto
        } catch (RestClientException e) {
            throw new CatalogUnavailableException("Mercadona API not available", e);
        }
    }

    private JsonNode get(String path, String warehouse) {
        RestClientException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                var response = http.get()
                        .uri(path + "?lang={lang}&wh={wh}", language, warehouse)
                        .retrieve()
                        .toEntity(JsonNode.class);
                String actual = response.getHeaders().getFirst("x-customer-wh");
                if (actual != null && !warehouse.equals(actual.trim()))
                    throw new CatalogUnavailableException("Mercadona returned another warehouse");
                if (response.getBody() == null) throw new CatalogUnavailableException("Empty Mercadona response");
                return response.getBody();
            } catch (HttpClientErrorException e) {
                throw e; // 4xx: reintentar no sirve
            } catch (RestClientException e) {
                last = e;
                sleep(1000L * attempt);
            }
        }
        throw new CatalogUnavailableException("Mercadona API not available", last);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
