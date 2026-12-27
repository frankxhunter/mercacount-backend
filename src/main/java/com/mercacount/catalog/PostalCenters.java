package com.mercacount.catalog;

import org.springframework.core.io.ClassPathResource;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

final class PostalCenters {
    private static final Map<String, Point> CENTERS = load();

    private PostalCenters() {}

    static Point get(String postal) {
        return postal == null ? null : CENTERS.get(postal);
    }

    record Point(double lat, double lon) {
        double distance(double latitude, double longitude) {
            if (latitude == 0) return Double.POSITIVE_INFINITY;
            double x = (longitude - lon) * Math.cos(Math.toRadians((latitude + lat) / 2));
            return Math.hypot(x, latitude - lat) * 111.195;
        }
    }

    private static Map<String, Point> load() {
        var centers = new HashMap<String, Point>();
        var resource = new ClassPathResource("branches/postal.tsv");
        try (var rows = new BufferedReader(new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            rows.lines().map(s -> s.split("\t")).forEach(r ->
                    centers.put(r[0], new Point(Double.parseDouble(r[1]), Double.parseDouble(r[2]))));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Map.copyOf(centers);
    }
}
