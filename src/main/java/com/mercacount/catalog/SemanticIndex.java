package com.mercacount.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.function.ToDoubleFunction;

/** Immutable snapshots shared across stores. Only eligible candidates are scored. */
@Component
@lombok.extern.slf4j.Slf4j
public class SemanticIndex {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final URI endpoint;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build();
    private volatile Map<String,float[]> vectors = Map.of();
    private boolean offline;

    public SemanticIndex(JdbcTemplate db, ObjectMapper json,
                         @Value("${catalog.embed-url:http://127.0.0.1:8765/embed}") String url) {
        this.db = db;
        this.json = json;
        endpoint = url.isBlank() ? null : URI.create(url);
    }

    @Scheduled(initialDelay = 5000, fixedDelay = 60000)
    @org.springframework.scheduling.annotation.Async
    public synchronized void refresh() {
        if (endpoint == null) return;
        try {
            var names = db.queryForList("select distinct name from products where active and (valid_until is null or valid_until > now())", String.class);
            Map<String,float[]> next = new HashMap<>();
            var missing = new ArrayList<String>();
            for (String name : names) {
                if (vectors.containsKey(name)) next.put(name,vectors.get(name));
                else missing.add(name);
            }
            for (int i = 0; i < missing.size(); i += 16) {
                var batch = missing.subList(i, Math.min(i + 16,missing.size()));
                var result = embed(batch.stream().map(TextNormalizer::normalize).toList(),5000);
                for (int j = 0; j < batch.size(); j++) next.put(batch.get(j),result[j]);
            }
            vectors = Map.copyOf(next);
            offline = false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            if (!offline) log.warn("Semantic indexing unavailable, retrying in one minute ({})", ex.getClass().getSimpleName());
            offline = true;
        }
    }

    /** Both names come from the catalog. No network request per list item. */
    public ToDoubleFunction<String> neighbors(String name) {
        var index = vectors;
        float[] source = index.get(name);
        if (source == null) return ignored -> 0;
        return candidate -> {
            float[] target = index.get(candidate);
            if (target == null) return 0;
            double dot = 0;
            for (int i = 0; i < source.length; i++) dot += source[i] * target[i];
            return dot;
        };
    }

    public ToDoubleFunction<String> scorer(String query) {
        var index = vectors;
        if (!index.isEmpty() && query.length() >= 4 && query.length() <= 150) {
            try {
                float[] q = embed(List.of(query),350)[0];
                return name -> {
                    float[] v = index.get(name);
                    if (v == null) return 0;
                    double dot = 0;
                    for (int i = 0; i < q.length; i++) dot += q[i] * v[i];
                    return dot;
                };
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Exception ex) {
                log.debug("Using lexical search only ({})",ex.getClass().getSimpleName());
            }
        }
        return name -> 0;
    }

    private float[][] embed(List<String> batch, int timeout) throws Exception {
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(timeout))
                .header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(batch))).build();
        var response = client.send(request,HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IllegalStateException();
        var result = json.readValue(response.body(),float[][].class);
        if (result.length != batch.size() || Arrays.stream(result).anyMatch(v -> v.length != 384))
            throw new IllegalArgumentException("Invalid MiniLM output");
        return result;
    }
}
