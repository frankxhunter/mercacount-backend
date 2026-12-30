package com.mercacount.controllers;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.repositories.ProductRepository;
import jakarta.annotation.PreDestroy;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** Miniaturas públicas de productos ya guardados. Nunca acepta una URL del usuario. */
@RestController
public class ProductImageController {
    private static final Pattern CARREFOUR = Pattern.compile(
            "https://static[.]carrefour[.]es/hd_350x_/img_pim_food/[a-zA-Z0-9_-]+[.]jpg");
    private static final Pattern DIA = Pattern.compile(
            "https://www[.]dia[.]es/product_images/[0-9]+/[a-zA-Z0-9_-]+[.]jpg");
    private static final int MAX_BYTES = 100_000;
    private final ProductRepository products;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(40));
    private final Cache<String, String> photos = Caffeine.newBuilder()
            .maximumWeight(16_000_000).weigher((String key, String value) -> 512 + value.length())
            .expireAfterWrite(Duration.ofHours(6)).build();
    private final Cache<String, Boolean> failures = Caffeine.newBuilder()
            .maximumSize(1_000).expireAfterWrite(Duration.ofMinutes(5)).build();

    public ProductImageController(ProductRepository products) {
        this.products = products;
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }

    @GetMapping("/api/catalog/images")
    public Map<Long, String> images(@RequestParam List<Long> ids) {
        if (ids.isEmpty() || ids.size() > 20 || ids.stream().anyMatch(id -> id == null || id <= 0))
            throw new BadRequestException("Expected 1 to 20 product IDs");
        var result = new LinkedHashMap<Long, String>();
        var pending = new HashMap<Long, CompletableFuture<String>>();
        for (var product : products.findAllById(new HashSet<>(ids))) {
            var url = product.getImageUrl();
            if (url == null || !(DIA.matcher(url).matches() || CARREFOUR.matcher(url).matches())) continue;
            var photo = photos.getIfPresent(url);
            if (photo != null) result.put(product.getId(), photo);
            else if (failures.getIfPresent(url) == null) {
                try {
                    pending.put(product.getId(), CompletableFuture.supplyAsync(() -> photos.get(url, this::download), workers));
                } catch (RejectedExecutionException ignored) {
                    // Con la cola llena entregamos solo las imágenes disponibles.
                }
            }
        }
        CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new))
                .completeOnTimeout(null, 5, TimeUnit.SECONDS).join();
        pending.forEach((id, task) -> {
            String image = task.getNow(null);
            if (image != null) result.put(id, image);
        });
        return result;
    }

    private String download(String url) {
        try {
            var bytes = DIA.matcher(url).matches() ? dia(url) : carrefour(url);
            if (bytes.length > 3 && bytes.length <= MAX_BYTES && bytes[0] == -1 && bytes[1] == (byte) 0xd8
                    && bytes[2] == -1)
                return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // Si la tienda no ofrece la imagen, la interfaz conserva la inicial.
        }
        failures.put(url, true);
        return null;
    }

    private byte[] carrefour(String url) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(4))
                .header("User-Agent", "MercaCount/1.0 (+https://www.mercacount.app)").build();
        var response = client.send(request, info -> {
            long length = info.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (info.statusCode() != 200 || length < 1 || length > MAX_BYTES)
                return HttpResponse.BodySubscribers.replacing(new byte[0]);
            return HttpResponse.BodySubscribers.ofByteArray();
        });
        return response.body();
    }

    private byte[] dia(String url) throws IOException, InterruptedException {
        var process = new ProcessBuilder("curl", "--disable", "--silent", "--fail", "--connect-timeout", "2",
                "--max-time", "4", "--max-filesize", Integer.toString(MAX_BYTES), url + "?imwidth=176")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var stream = process.getInputStream()) {
            var bytes = stream.readNBytes(MAX_BYTES + 1);
            return bytes.length <= MAX_BYTES && process.waitFor() == 0 ? bytes : new byte[0];
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
