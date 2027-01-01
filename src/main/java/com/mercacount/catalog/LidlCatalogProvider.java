package com.mercacount.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Catálogo físico de Lidl Plus. El buscador limita cada respuesta a 40 referencias. */
@Component
public class LidlCatalogProvider implements CatalogProvider {
    private static final Logger log = LoggerFactory.getLogger(LidlCatalogProvider.class);
    private static final String BASE = "https://product-catalog.lidlplus.com/api/app/v1/ES/store/";
    private static final Pattern UNIT = Pattern.compile("(?i)(1|100)\\s*(kg|l|ml|g)\\s*=\\s*(\\d+(?:[.,]\\d+)?)");
    private static final Duration MAX_AGE = Duration.ofHours(48);
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();

    private final LidlStores stores;

    public LidlCatalogProvider(LidlStores stores) { this.stores = stores; }

    public String storeId() { return "lidl"; }
    public Optional<String> resolveWarehouse(String postalCode) { return Optional.of(stores.forPostalCode(postalCode).warehouse()); }

    private static final String TERMS = """
            agua|leche|arroz|huevos|pan|aceite|leche entera|leche semidesnatada|leche desnatada|agua mineral
            garbanzos|patatas|tomate|harina|pollo|pasta|café|queso|yogur|azúcar|sal|lentejas|papel higiénico
            mantequilla|nata|batido|kéfir|requesón|cuajada|flan|natillas|mozzarella|gouda|rallado|curado|fresco
            yogur natural|yogur griego|sin lactosa|lácteo|proteína|soja|avena|almendra|bebida vegetal|postre
            pan de molde|integral|baguette|barra|panecillo|brioche|tostado|croissant|magdalena|bizcocho|bollería
            cereales|muesli|copos|galletas|galleta|cacao|chocolate|barrita|bombones|caramelos|chicle|golosinas
            mermelada|miel|sirope|levadura|repostería|hojaldre|masa|tortilla|tortitas|pizza|lasaña|croquetas
            espaguetis|macarrones|fideos|tallarines|ravioli|canalones|noodles|cuscús|quinoa|alubias|judías
            mayonesa|ketchup|mostaza|salsa|pesto|vinagre|especias|pimienta|orégano|pimentón|caldo|sopa|crema
            atún|bonito|anchoas|sardinas|mejillones|calamares|caballa|berberechos|aceitunas|pepinillos|maíz
            espárragos|alcachofas|pimientos|ensaladilla|paté|gazpacho|salmorejo|sin gluten|ecológico|vegano
            manzana|plátano|banana|pera|melón|sandía|naranja|mandarina|limón|lima|kiwi|uva|piña|mango|aguacate
            coco|fresa|arándano|frambuesa|fruta|melocotón|nectarina|ciruela|caqui|granada|dátiles|pasas
            cebolla|ajos|zanahoria|lechuga|ensalada|pepino|calabacín|calabaza|puerro|brócoli|berenjena|pimiento
            espinacas|acelgas|repollo|coliflor|champiñones|setas|verduras|guisantes|perejil|albahaca|jengibre
            pechuga|muslos|pavo|ternera|vacuno|cerdo|cordero|carne|picada|hamburguesa|lomo|costilla|filete
            salchichas|bacon|beicon|jamón|serrano|ibérico|chorizo|fuet|salchichón|mortadela|fiambre|salami
            salmón|merluza|bacalao|gambas|langostinos|pulpo|pescado|marisco|dorada|lubina|trucha|surimi|sepia
            helado|sorbete|congelado|hielo|frutos secos|nueces|cacahuete|pistacho|anacardos|avellanas|pipas
            palomitas|patatas fritas|aperitivo|chips|nachos|snack|zumo|néctar|refresco|cola|limonada|tónica
            energética|isotónica|infusión|té verde|cápsulas|descafeinado|molido|cerveza|sin alcohol|vino
            tinto|blanco|rosado|cava|sidra|sangría|whisky|ginebra|vodka|ron|licor|vermut|espumoso
            detergente|lavavajillas|suavizante|limpiador|lejía|desinfectante|quitamanchas|baño|limpia|fregasuelos
            papel|pañuelos|servilletas|rollo|bolsas|basura|aluminio|film|bayeta|estropajo|guantes|ambientador
            champú|gel|ducha|jabón|desodorante|dental|dientes|cabello|acondicionador|afeitar|maquinilla|facial
            corporal|toallitas|algodón|compresas|tampones|protector|pañales|bebé|infantil|potito|gato|perro
            agua con gas|agua sin gas|leche sin lactosa|leche fresca|arroz redondo|arroz largo|arroz integral|arroz basmati
            pan integral|pan blanco|pan rústico|pan tostado|aceite de oliva|aceite de girasol|harina de trigo|harina de maíz
            fideos|espelta|centeno|trigo|sémola|pan rallado|lenteja|alubia|garbanzo|espagueti|macarrón|tallarín|puré
            ajo|patata|cebollas|zanahorias|acelga|espinaca|rúcula|endivia|rábano|col|boniato|apio|coliflor|calabacines
            judía|champiñón|perejil|albahaca|cilantro|remolacha|frutas|manzanas|arándanos|arándano|limones|pomelo
            salchicha|anchoa|sardina|mejillón|calamar|gamba|langostino|huevo|nuez|semillas|sésamo|chía|avellana
            congelada|papas|guisante|empanada|pizza congelada|pan pizza|ensaladas|verdura congelada|ensaladilla rusa
            jamón cocido|jamón serrano|jamón ibérico|pechuga de pollo|pechuga de pavo|pollo entero|carne picada|solomillo
            queso fresco|queso rallado|queso curado|queso crema|yogur griego|yogur natural|yogur líquido|yogur de frutas
            papel de cocina|papel higiénico|pasta de dientes|jabón de manos|gel de ducha|detergente líquido|lavadora
            patatas fritas|tortitas de arroz|tomate frito|tomate triturado|tomate natural|atún claro|atún en aceite
            café natural|café molido|café soluble|café con leche|chocolate negro|chocolate blanco|chocolate con leche
            cerveza sin alcohol|cerveza rubia|cerveza tostada|vino tinto|vino blanco|vino rosado|zumo de naranja
            milbona|naturis|solevita|cien|formil|w5|realvalle|sondey|vitasia|freeway|crownfield|bellarom|deluxe
            """;

    private String verifiedStore(String warehouseCode) {
        String code = "ES".equals(warehouseCode) ? LidlStores.DEFAULT_CODE : warehouseCode;
        if (!code.matches("ES[0-9]{4}") || stores.directory().stream().noneMatch(s -> code.equals(s.code())))
            throw new IllegalStateException("Unverified Lidl store");
        return code;
    }

    public void fetchCatalog(String warehouseCode, Consumer<List<ProductData>> batchConsumer) {
        String store = verifiedStore(warehouseCode);
        var terms = new LinkedHashSet<>(Arrays.asList(TERMS.strip().split("[|\\n]")));
        var seen = new HashSet<String>();
        var brands = new LinkedHashSet<String>();
        int verified = 0;
        int failures = 0;
        try (var pool = Executors.newFixedThreadPool(5)) {
            var pending = new ArrayList<Future<ProductData>>();
            for (int pass = 0; pass < 2; pass++) {
                for (String term : pass == 0 ? terms : brands) {
                    if (term.length() < 3) continue;
                    JsonNode rows;
                    try {
                        rows = search(store, term);
                    } catch (IOException e) {
                        if (++failures >= 5) throw e;
                        log.warn("Lidl search failed for {}", term, e);
                        continue;
                    }
                    for (var item : rows) {
                        ProductData product = parseProduct(item, Instant.now());
                        if (product == null || !seen.add(product.externalId())) continue;
                        if (pass == 0) {
                            String brand = item.path("brand").asText("").strip().toLowerCase(Locale.ROOT);
                            if (brand.length() >= 3 && !terms.contains(brand)) brands.add(brand);
                        }
                        pending.add(pool.submit(() -> hasPhoto(product.imageUrl()) ? product : null));
                    }
                    if (pending.size() >= 100) verified += flush(pending, batchConsumer);
                    Thread.sleep(150);
                }
            }
            verified += flush(pending, batchConsumer);
            if (failures > 0 || verified == 0 || verified * 2 < seen.size()) throw new IOException("Incomplete Lidl catalog");
            log.info("Lidl {}: {} verified products out of {} references", store, verified, seen.size());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (IOException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private int flush(List<Future<ProductData>> pending, Consumer<List<ProductData>> consumer)
            throws ExecutionException, InterruptedException {
        var batch = new ArrayList<ProductData>();
        for (var result : pending) {
            var p = result.get();
            if (p != null) batch.add(p);
        }
        pending.clear();
        if (!batch.isEmpty()) consumer.accept(batch);
        return batch.size();
    }

    /** Recupera referencias que quedaron fuera del límite de 40 resultados por consulta. */
    public List<ProductData> lookup(String warehouseCode, String term) {
        try {
            return lookupOrThrow(warehouseCode, term);
        } catch (IllegalStateException e) {
            log.warn("Lidl live search unavailable for {}", warehouseCode, e);
            return List.of();
        }
    }

    public List<ProductData> lookupOrThrow(String warehouseCode, String term) {
        if (term.length() < 3 || term.length() > 100) return List.of();
        String store = verifiedStore(warehouseCode);
        String normalized = TextNormalizer.normalize(term);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var pending = new ArrayList<Future<ProductData>>();
            for (var item : search(store, term)) {
                var product = parseProduct(item, Instant.now());
                if (product != null && TextNormalizer.normalize(product.name()).contains(normalized))
                    pending.add(pool.submit(() -> hasPhoto(product.imageUrl()) ? product : null));
            }
            var matches = new ArrayList<ProductData>();
            flush(pending, matches::addAll);
            return matches;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (IOException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode search(String store, String term) throws IOException, InterruptedException {
        var url = BASE + store + "/search?q=" + URLEncoder.encode(term, StandardCharsets.UTF_8).replace("+", "%20");
        var request = HttpRequest.newBuilder(URI.create(url)).header("Accept-Language", "es")
                .timeout(Duration.ofSeconds(12)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 204) return mapper.createArrayNode();
        if (response.statusCode() == 429) throw new IllegalStateException("Lidl rate limit");
        if (response.statusCode() != 200) throw new IOException("Lidl HTTP " + response.statusCode());
        var root = mapper.readTree(response.body());
        if (root.hasNonNull("storeKey") && !store.equals(root.path("storeKey").asText()))
            throw new IOException("Wrong Lidl store");
        var results = root.path("results");
        if (!results.isArray()) throw new IOException("Invalid Lidl response");
        return results;
    }

    private boolean hasPhoto(String image) throws InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(image)).timeout(Duration.ofSeconds(8))
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode() == 200 && response.headers().firstValue("Content-Type")
                    .orElse("").startsWith("image/");
        } catch (IOException e) {
            return false;
        }
    }

    static ProductData parseProduct(JsonNode item, Instant now) {
        String id = item.path("id").asText("");
        String title = item.path("title").asText("").strip();
        String brand = item.path("brand").asText("").strip();
        String image = item.path("imageUrl").asText("").replace("Resize%3d(144)", "Resize%3d(384)");
        String stock = item.path("stockAvailability").path("stockIndicator").asText();
        if (!id.matches("[0-9]{1,20}_ES") || title.isBlank()
                || !Set.of("Available", "LowStock").contains(stock)
                || !image.startsWith("https://mam.cdn.schwarz/m/") || image.length() > 512
                || item.path("aiGeneratedImage").asBoolean()
                || !"€".equals(item.path("symbol").asText()) || !item.path("price").isNumber()) return null;
        int cents = item.get("price").decimalValue().movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        if (cents <= 0) return null;
        // price es el precio ordinario. La oferta Plus se publica por separado.
        Instant expires = now.plus(MAX_AGE);
        var offer = item.path("lidlPlusOffer");
        if (offer.isObject()) {
            try {
                var start = Instant.parse(offer.path("startValidityDateUtc").asText());
                var end = Instant.parse(offer.path("endValidityDateUtc").asText());
                if (!end.isAfter(start)) return null;
                Instant change = now.isBefore(start) ? start : end;
                if (change.isAfter(now) && change.isBefore(expires)) expires = change;
            } catch (java.time.format.DateTimeParseException invalid) {
                return null;
            }
        }
        var pack = new StringJoiner(" · ");
        Integer reference = null;
        String unit = null;
        for (var label : item.path("subtitles")) {
            String text = label.asText("").strip();
            var match = UNIT.matcher(text);
            if (match.matches()) {
                reference = new java.math.BigDecimal(match.group(3).replace(',', '.')).movePointRight(2)
                        .setScale(0, RoundingMode.HALF_UP).intValueExact();
                unit = match.group(1).equals("100") ? "100 " + match.group(2) : match.group(2);
            } else if (!text.isEmpty()) pack.add(text);
        }
        if (!title.toLowerCase(Locale.ROOT).contains(brand.toLowerCase(Locale.ROOT))) title += " " + brand;
        return new ProductData("lidl-" + id, title, pack.toString(), item.path("productLine").asText("Lidl"),
                cents, reference, unit, image, expires);
    }
}
