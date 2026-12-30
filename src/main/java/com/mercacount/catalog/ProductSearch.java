package com.mercacount.catalog;

import com.mercacount.dto.CatalogDtos.SearchResult;
import org.springframework.data.domain.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.ToDoubleFunction;
import java.util.regex.Pattern;

/** Parse once, enforce constraints before ranking and paginate across stores. */
public final class ProductSearch {
    private static final String AMOUNT = "(\\d{1,7}(?:[.,]\\d{1,2})?)(?![.,]?\\d)(?:\\s*(?:euros?\\b|€)|\\b)";
    private static final String NOT_SIZE = "(?!\\s*(?:kg|kilos?|kilogramos?|g|gr|gramos?|ml|cl|l|litros?|uds?|unidades?)\\b)";
    private static final Pattern RANGE = Pattern.compile("\\b(?:de )?(?:entre|de) " + AMOUNT + " (?:y|a) " + AMOUNT + NOT_SIZE);
    private static final Pattern PRICE = Pattern.compile(
            "(?:\\bde )?(\\b(?:menos de|hasta|maximo|por debajo de|mas de|desde|minimo|al menos|por encima de|a partir de)|>=|<=|>|<|≥|≤)\\s*"
                    + AMOUNT + NOT_SIZE);
    private static final Pattern SIZE = Pattern.compile("\\b(\\d{1,6}(?:[.,]\\d+)?)\\s*(kg|kilos?|kilogramos?|g|gr|gramos?|ml|cl|l|litros?|uds?|unidades?)\\b");
    private static final Pattern CHEAP = Pattern.compile("\\b(?:mas )?(?:barat[oa]s?|economic[oa]s?)\\b");
    private static final Pattern STORE = Pattern.compile("\\b(lidl|mercadona|carrefour|dia)\\b");
    private static final Pattern WORDS = Pattern.compile("[^a-z0-9]+");
    private static final Set<String> STOP = Set.of("de","del","al","la","el","los","las","para","un","una","en","con","y");
    private static final Map<String,String> ALIAS = Map.ofEntries(
            Map.entry("wc","higienico"), Map.entry("yogurt","yogur"), Map.entry("yogures","yogur"),
            Map.entry("aove","aceite oliva virgen extra"), Map.entry("semi","semidesnatada"),
            Map.entry("descaf","descafeinado"), Map.entry("soda","refresco"));
    private static final Map<Pattern,Pattern> NEEDS = new LinkedHashMap<>();
    static {
        need("desayun[oa]s?", "cereales|avena|tostadas|cafe|leche|mermelada|pan tostado");
        need("(hacer|preparar|ingredientes para) pizza", "mozzarella|oregano|tomate triturado|masa.*pizza|base.*pizza");
        need("picar|aperitivos?", "aceitunas|patatas fritas|frutos secos|cacahuetes|nachos");
        need("limpiar (el )?suelo", "fregasuelos|limpiasuelos|limpiador.*suelo");
        need("(comida|alimento|pienso) (para |de )?(gatos?|felin[oa]s?)",
                "(pienso|comida|alimento|pate).*(gatos?|felin[oa]s?)");
        need("(refresco|bebida) (de )?cola", "coca cola|freeway cola|pepsi");
    }
    private static void need(String query, String products) {
        NEEDS.put(Pattern.compile("\\b(?:" + query + ")\\b"), Pattern.compile("\\b(?:" + products + ")\\b"));
    }

    private final String store, size, phrase;
    private final int minimum, maximum;
    private final boolean cheap, allowRelated;
    private final List<String> terms;
    private final List<Pattern> needs;
    private final List<Pattern> restrictions;

    public ProductSearch(String query) {
        String q = TextNormalizer.normalize(query).replaceAll("\\bun (kilo|litro)\\b","1 $1")
                .replaceAll("\\b(?:una )?docena\\b","12 ud");
        int low = 0, high = Integer.MAX_VALUE;
        boolean filtered = false;
        var range = RANGE.matcher(q);
        while (range.find()) {
            low = Math.max(low, cents(range.group(1)));
            high = Math.min(high, cents(range.group(2)));
        }
        var price = PRICE.matcher(range.replaceAll(" "));
        while (price.find()) {
            filtered = true;
            int value = cents(price.group(2));
            switch (price.group(1)) {
                case "mas de", "por encima de", ">" -> low = Math.max(low, value + 1);
                case "desde", "minimo", "al menos", "a partir de", ">=", "≥" -> low = Math.max(low, value);
                case "menos de", "por debajo de", "<" -> high = Math.min(high, value - 1);
                default -> high = Math.min(high, value);
            }
        }
        // Zero marks an unknown price in the catalog.
        minimum = filtered || high < Integer.MAX_VALUE ? Math.max(1, low) : 0;
        maximum = high;
        q = price.replaceAll(" ");
        var shop = STORE.matcher(q);
        store = shop.find() ? shop.group() : null;
        q = shop.replaceAll(" ");
        cheap = CHEAP.matcher(q).find();
        q = CHEAP.matcher(q).replaceAll(" ");
        var format = SIZE.matcher(q);
        size = format.find() ? measure(format.group(1), format.group(2)) : null;
        phrase = WORDS.matcher(format.replaceAll(" ")).replaceAll(" ").strip();
        terms = Arrays.stream(phrase.split(" ")).filter(w -> !w.isEmpty() && !STOP.contains(w))
                .flatMap(w -> Arrays.stream(ALIAS.getOrDefault(w,w).split(" "))).distinct().toList();
        restrictions = Pattern.compile("\\bsin (?:azucar(?:es)? anadidos|[a-z0-9]+)").matcher(phrase)
                .results().map(m -> Pattern.compile("\\b" + m.group() + "\\b")).toList();
        needs = NEEDS.entrySet().stream().filter(e -> e.getKey().matcher(phrase).find()).map(Map.Entry::getValue).toList();
        allowRelated = restrictions.isEmpty() && phrase.length() >= 4 &&
                !phrase.matches(".*\\b(sin|entera|desnatada|semidesnatada|zero|light|vegano|vegana|gluten|lactosa|azucar|integral|descafeinado|semi)\\b.*");
    }

    private static int cents(String amount) {
        return new BigDecimal(amount.replace(',', '.')).movePointRight(2).intValueExact();
    }

    public String diaTerm() {
        return store == null || "dia".equals(store) ? phrase : "";
    }

    public String lookupTerm() {
        if ("mercadona".equals(store) || !needs.isEmpty()) return "";
        return nearbyTerm("lidl");
    }

    public String nearbyTerm(String chain) {
        if (store != null && !store.equals(chain)) return "";
        return terms.stream().filter(t -> !t.equals("sin")).max(Comparator.comparingInt(String::length)).orElse("");
    }

    public String semanticQuery() {
        return allowRelated ? phrase : "";
    }

    private static String measure(String amount, String unit) {
        boolean liquid = unit.endsWith("l") || unit.startsWith("litro");
        int factor = unit.startsWith("k") || unit.startsWith("l") ? 1000 : unit.equals("cl") ? 10 : 1;
        return new BigDecimal(amount.replace(',','.')).multiply(BigDecimal.valueOf(factor)).stripTrailingZeros()
                + (liquid ? "ml" : unit.startsWith("u") ? "ud" : "g");
    }

    private boolean fits(SearchResult p) {
        if (store != null && !store.equals(p.store())) return false;
        int price = p.unitPriceCents();
        if (price < minimum || price > maximum || (cheap && price <= 0)) return false;
        if (size == null) return true;
        var m = SIZE.matcher(TextNormalizer.normalize(p.name() + " " + p.packaging()).replace("×"," ").replaceAll("(?<=\\d)x"," "));
        while (m.find()) if (measure(m.group(1),m.group(2)).equals(size)) return true;
        return false;
    }

    private record Hit(SearchResult product, double score, int price) {}

    public Page<SearchResult> rank(List<SearchResult> products, Pageable page, ToDoubleFunction<String> similarity,
                                   Map<Long, Double> affinity) {
        List<Hit> hits = new ArrayList<>();
        if (terms.isEmpty() && store == null && size == null && !cheap && minimum == 0 && maximum == Integer.MAX_VALUE)
            return Page.empty(page);
        Set<String> priceUnits = new HashSet<>();
        for (var p : products) {
            if (!fits(p)) continue;
            String name = WORDS.matcher(TextNormalizer.normalize(p.name())).replaceAll(" ").strip();
            if (!restrictions.isEmpty() && restrictions.stream().anyMatch(r -> !r.matcher(name).find())) continue;
            String[] words = name.split(" ");
            int match = 3;
            for (String term : terms) {
                int best = 0;
                for (String word : words) {
                    if (word.equals(term) || word.equals(term+"s") || term.equals(word+"s")) { best = 3; break; }
                    if (word.startsWith(term)) best = Math.max(best, 2);
                    else if (term.length() >= 4 && !term.startsWith("sin") && near(term,word)) best = Math.max(best, 1);
                }
                match = Math.min(match,best);
                if (match == 0) break;
            }
            double semantic = allowRelated ? similarity.applyAsDouble(p.name()) : 0;
            if (match == 0) {
                if (!allowRelated) continue;
                if (needs.stream().anyMatch(pattern -> pattern.matcher(name).find())) semantic = Math.max(.85,semantic);
                if (p.category() != null && TextNormalizer.normalize(p.category()).equals(phrase))
                    semantic = Math.max(.80,semantic);
                if (semantic < .68) continue;
            }
            double score = match * 100 + semantic * 20 + (name.startsWith(phrase) ? 15 : 0)
                    + (name.equals(phrase) ? 10 : 0) + (p.favorite() ? 35 : 0)
                    + Math.clamp(affinity.getOrDefault(p.id(),0.0), 0, 1) * 10
                    + Math.min(15, p.purchases()) - name.length() * .02;
            boolean reference = p.referencePriceCents() != null && p.referencePriceCents() > 0 && p.referenceFormat() != null;
            if (cheap && match > 0) priceUnits.add(reference ? TextNormalizer.normalize(p.referenceFormat()) : "");
            int price = reference ? p.referencePriceCents() : p.unitPriceCents();
            hits.add(new Hit(match == 0 ? p.asRelated() : p, score, price));
        }
        boolean comparable = priceUnits.size() == 1 && !priceUnits.contains("");
        hits.sort(Comparator.comparing((Hit h) -> h.product.related())
                .thenComparingInt(h -> !cheap ? 0 : comparable && !h.product.related() ? h.price : h.product.unitPriceCents())
                .thenComparing(Comparator.comparingDouble(Hit::score).reversed())
                .thenComparing(h -> h.product.id()));
        int start = (int)Math.min(page.getOffset(), hits.size());
        return new PageImpl<>(hits.stream().skip(start).limit(page.getPageSize()).map(Hit::product).toList(),page,hits.size());
    }

    // One insertion, deletion, substitution or adjacent transposition.
    static boolean near(String a, String b) {
        if (a.length() > b.length()) return near(b,a);
        if (b.length() - a.length() > 1) return false;
        int i = 0;
        while (i < a.length() && a.charAt(i) == b.charAt(i)) i++;
        if (i == a.length()) return true;
        if (a.length() != b.length()) return a.regionMatches(i,b,i+1,a.length()-i);
        return a.regionMatches(i+1,b,i+1,a.length()-i-1) ||
                i+1 < a.length() && a.charAt(i) == b.charAt(i+1) && a.charAt(i+1) == b.charAt(i)
                && a.regionMatches(i+2,b,i+2,a.length()-i-2);
    }
}
