package com.mercacount.catalog;

import com.mercacount.exceptions.BadRequestException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
public class BranchDirectory {
    private final Map<String, Branch> mercadona = new LinkedHashMap<>();
    private final LidlStores lidl;

    public record Branch(String code, String postalCode, String locality, String address,
                         String name, double lat, double lon) {}
    public record Option(String code, String postalCode, String locality, String address, String name,
                         Double distanceKm) {}
    public record Directory(String automatic, List<Option> branches) {}

    public BranchDirectory(LidlStores lidl) throws IOException {
        this.lidl = lidl;
        try (var rows = reader("mercadona")) {
            rows.lines().map(s -> s.split("\t")).forEach(r -> mercadona.put(r[0],
                    new Branch(r[0], r[1], r[2], r[3], r[2] + " · " + r[3], Double.parseDouble(r[4]), Double.parseDouble(r[5]))));
        }
    }

    private BufferedReader reader(String name) throws IOException {
        return new BufferedReader(new InputStreamReader(
                new ClassPathResource("branches/" + name + ".tsv").getInputStream(), StandardCharsets.UTF_8));
    }

    public String mercadonaPostal(String code) {
        var branch = mercadona.get(code);
        if (branch == null) throw new BadRequestException("Unknown Mercadona store");
        return branch.postalCode();
    }

    public Directory list(String store, String postal) {
        var center = PostalCenters.get(postal);
        Collection<Branch> source = switch (store) {
            case "mercadona" -> mercadona.values();
            case "lidl" -> lidl.directory().stream().map(s -> new Branch(s.code(), s.postalCode(),
                    s.locality(), s.address(), s.name(), s.lat(), s.lon())).toList();
            default -> throw new BadRequestException("Unknown store");
        };
        var options = source.stream().map(b -> new Option(b.code(), b.postalCode(), b.locality(),
                        b.address(), b.name(), center == null || b.lat() == 0 ? null : Math.round(center.distance(b.lat(), b.lon()) * 10) / 10.0))
                .sorted(Comparator.comparing(Option::distanceKm, Comparator.nullsLast(Double::compareTo))
                        .thenComparing(Option::locality).thenComparing(Option::code)).toList();
        String automatic = "lidl".equals(store) ? lidl.forPostalCode(postal).code()
                : options.stream().filter(b -> b.postalCode().equals(postal)).map(Option::code).findFirst().orElse(null);
        return new Directory(automatic, options);
    }
}
