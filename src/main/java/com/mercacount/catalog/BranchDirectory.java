package com.mercacount.catalog;

import com.mercacount.exceptions.BadRequestException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
public class BranchDirectory {
    private final Map<String, Map<String, Branch>> directories = new HashMap<>();
    private final LidlStores lidl;

    public record Branch(String code, String postalCode, String locality, String address,
                         String name, double lat, double lon) {}
    public record Option(String code, String postalCode, String locality, String address, String name,
                         Double distanceKm) {}
    public record Directory(String automatic, List<Option> branches) {}

    public BranchDirectory(LidlStores lidl) throws IOException {
        this.lidl = lidl;
        for (String store : List.of("mercadona", "dia", "carrefour")) {
            directories.put(store, readDirectory(store));
        }
    }

    private Map<String, Branch> readDirectory(String store) throws IOException {
        var branches = new LinkedHashMap<String, Branch>();
        try (var rows = reader(store)) {
            rows.lines().map(s -> s.split("\t")).forEach(r -> branches.put(r[0],
                    new Branch(r[0], r[1], r[2], r[3], r[2] + " · " + r[3], Double.parseDouble(r[4]), Double.parseDouble(r[5]))));
        }
        return branches;
    }

    private BufferedReader reader(String name) throws IOException {
        return new BufferedReader(new InputStreamReader(
                new ClassPathResource("branches/" + name + ".tsv").getInputStream(), StandardCharsets.UTF_8));
    }

    public String mercadonaPostal(String code) {
        return postal("mercadona", code, "Mercadona");
    }

    public String diaPostal(String code) {
        return postal("dia", code, "Dia");
    }

    public String carrefourPostal(String code) {
        return postal("carrefour", code, "Carrefour");
    }

    private String postal(String store, String code, String label) {
        var branch = directories.get(store).get(code);
        if (branch == null) throw new BadRequestException("Unknown " + label + " store");
        return branch.postalCode();
    }

    public Directory list(String store, String postal) {
        var center = PostalCenters.get(postal);
        Collection<Branch> source = switch (store) {
            case "mercadona", "dia", "carrefour" -> directories.get(store).values();
            case "lidl" -> lidl.directory().stream().map(s -> new Branch(s.code(), s.postalCode(),
                    s.locality(), s.address(), s.name(), s.lat(), s.lon())).toList();
            default -> throw new BadRequestException("Unknown store");
        };
        var order = Comparator.comparingDouble((Branch b) -> center == null ? 0 : center.distance(b.lat(), b.lon()))
                .thenComparing(Branch::locality).thenComparing(Branch::code);
        var options = source.stream().sorted(order).map(b -> new Option(b.code(), b.postalCode(), b.locality(),
                        b.address(), b.name(), center == null || b.lat() == 0 ? null : Math.round(center.distance(b.lat(), b.lon()) * 10) / 10.0)).toList();
        String automatic = "lidl".equals(store) ? lidl.forPostalCode(postal).code()
                : options.stream().filter(b -> b.postalCode().equals(postal)).findFirst()
                        .or(() -> options.stream().filter(b -> b.distanceKm() != null).findFirst())
                        .map(Option::code).orElse(null);
        return new Directory(automatic, options);
    }
}
