package com.mercacount.services;

import com.mercacount.catalog.*;
import com.mercacount.catalog.PriceMatcher.*;
import com.mercacount.dto.CatalogDtos.ProductResponse;
import com.mercacount.dto.CatalogDtos.ComparisonPrice;
import com.mercacount.dto.CatalogDtos.SearchResult;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.CatalogUnavailableException;
import com.mercacount.models.*;
import com.mercacount.repositories.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ComparisonService {
    private final ShoppingListService lists;
    private final ListMemberRepository members;
    private final ItemRepository items;
    private final ProductRepository products;
    private final CatalogService catalog;
    private final SemanticIndex semantics;
    private final LidlStores branches;
    private final JdbcTemplate db;

    public record Options(@NotNull Policy policy, @NotNull Map<Long, @NotNull @PositiveOrZero Long> choices,
                          @Size(min = 2, max = 4) List<@NotNull String> stores,
                          Map<Long, @NotNull @Size(max = 3) Map<String, @NotNull @PositiveOrZero Long>> storeChoices) {
        public Options(Policy policy, Map<Long, Long> choices, List<String> stores) { this(policy, choices, stores, null); }
        public Options(Policy policy, Map<Long, Long> choices) { this(policy, choices, null); }
    }
    // Provisional hasta disponer de dos muestras de caja independientes.
    private static final int MARGIN_CENTS = 5;
    public record Line(Long itemId, Offer original, Match match, boolean remembered, Map<String, Match> matches,
                       boolean otherZone, boolean withinMargin) {}
    public record Total(long cents, int count) {
        Total add(Offer offer) { return new Total(cents + offer.totalCents(), count + 1); }
    }
    public record Report(String revision, String name, String lidlStore, int memberCount, int compared,
                         long originalCents, long mercadonaCents, long lidlCents, long optimizedCents, List<Line> lines,
                         List<String> stores, Map<String, Total> totals, boolean diaPartial, List<String> unavailableStores,
                         Map<String,String> advisoryStores, int marginCents, List<String> optimizedStores,
                         List<String> rankedStores) {}
    public enum Action { mercadona, lidl, carrefour, dia, optimized, replace }
    public record Apply(@NotNull @Valid Options options, @NotNull UUID revision, @NotNull Action action,
                        @NotNull Set<@NotNull Long> selected) {}
    public record Result(Long listId, int count) {}
    public record Preference(@NotNull Long itemId, @NotNull Long sourceId, @PositiveOrZero Long targetId,
                             @Size(min = 2, max = 4) List<@NotNull String> stores, String destination) {
        public Preference(Long itemId, Long sourceId, Long targetId) { this(itemId, sourceId, targetId, null, null); }
    }
    private record Context(ShoppingList list, List<Item> active, Map<String,Long> warehouses,
                           Map<Long,Entry> catalog, List<ListMember> members, Map<Long,Long> localized) {
        long source(Item item) { return localized.getOrDefault(item.getId(), item.getProduct().getId()); }
    }

    // Only reprice an identical SKU and format. Keep intentionally nearby items separate.
    private Map<Long,Long> localSources(List<Item> active, Map<String,Long> warehouses) {
        var localized = new HashMap<Long,Long>();
        for (var destination : warehouses.entrySet()) {
            var moved = active.stream().filter(i -> i.getNearbyCode() == null
                    && destination.getKey().equals(i.getProduct().getWarehouse().getStore())
                    && !destination.getValue().equals(i.getProduct().getWarehouse().getId())).toList();
            if (moved.isEmpty()) continue;
            var ids = moved.stream().map(i -> i.getProduct().getExternalId()).distinct().toList();
            var local = new HashMap<String,Product>();
            for (var product : products.findByWarehouseIdAndExternalIdIn(destination.getValue(), ids))
                local.put(product.getExternalId(), product);
            for (var item : moved) {
                var old = item.getProduct();
                var current = local.get(old.getExternalId());
                if (current != null && current.isActive() && current.getUnitPriceCents() > 0
                        && current.getName().equals(old.getName()) && Objects.equals(current.getPackaging(), old.getPackaging()))
                    localized.put(item.getId(), current.getId());
            }
        }
        return localized;
    }

    public Map<String, Long> warehouses(User user, Long listId) {
        return warehouses(user, listId, null);
    }

    // Resolve lazy catalog synchronization before opening the list transaction.
    public Map<String, Long> warehouses(User user, Long listId, List<String> requested) {
        return resolve(user, listId, requested, new ArrayList<>());
    }

    private Map<String, Long> resolve(User user, Long listId, List<String> requested, List<String> unavailable) {
        var list = lists.requireMembership(listId, user);
        var zone = ShoppingZone.resolve(user, list);
        var result = new LinkedHashMap<String, Long>();
        for (String store : StoreSelection.comparison(list.getDefaultStore(), requested)) {
            try {
                result.put(store, catalog.warehouseFor(zone, store).getId());
            } catch (CatalogUnavailableException e) {
                unavailable.add(store);
            }
        }
        if (!unavailable.isEmpty()) {
            var origins = db.queryForList("""
                    select distinct w.store from items i join products p on p.id=i.product_id
                    join warehouses w on w.id=p.warehouse_id where i.list_id=? and i.state='active'
                    """, String.class, listId);
            if (result.size() < 2 || !Collections.disjoint(origins, unavailable))
                throw new CatalogUnavailableException("Comparison catalogs unavailable: " + String.join(",", unavailable));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Map<Long, ComparisonPrice> searchPrices(User user, Long listId, Long itemId, List<SearchResult> results) {
        var list = lists.requireMembership(listId, user);
        var item = items.findByIdAndListId(itemId, listId).filter(i -> Item.STATE_ACTIVE.equals(i.getState()))
                .orElseThrow(() -> new BadRequestException("Comparison changed"));
        var prices = new HashMap<Long, ComparisonPrice>();
        var zone = ShoppingZone.resolve(user, list);
        var origin = item.getProduct().getWarehouse();
        var warehouse = catalog.warehouseFor(zone, origin.getStore());
        var local = localSources(List.of(item), Map.of(origin.getStore(), warehouse.getId()));
        var product = local.containsKey(itemId) ? products.findById(local.get(itemId)).orElseThrow() : item.getProduct();
        if (!product.isActive() || !warehouse.getId().equals(product.getWarehouse().getId())) return prices;
        var source = PriceMatcher.describe(ProductResponse.from(product));
        for (var p : results) {
            var target = new ProductResponse(p.id(), p.externalId(), p.name(), p.packaging(), p.category(),
                    p.unitPriceCents(), p.referencePriceCents(), p.referenceFormat(), p.imageUrl(), p.store(),
                    p.warehouseCode(), p.consultedAt(), p.validUntil());
            var offer = PriceMatcher.convert(source, item.getQuantity(), PriceMatcher.describe(target));
            if (offer != null) prices.put(p.id(), new ComparisonPrice(offer.size(), offer.quantity(),
                    offer.totalCents(), offer.perUnitCents()));
        }
        return prices;
    }

    public Report preview(User user, Long id, Options options) {
        var unavailable = new ArrayList<String>();
        var warehouses = resolve(user, id, options.stores, unavailable);
        boolean partial = false;
        if (warehouses.containsKey("dia")) {
            var zone = ShoppingZone.resolve(user, lists.requireMembership(id, user));
            var terms = db.queryForList("""
                    select distinct p.name from items i join products p on p.id=i.product_id
                    where i.list_id=? and i.state='active' and p.warehouse_id<>?
                    order by p.name
                    """, String.class, id, warehouses.get("dia"));
            partial = !catalog.prepareDia(zone, terms);
        }
        return calculate(user, context(user, id, warehouses), options, partial, unavailable);
    }

    private Context context(User user, Long id, Map<String,Long> warehouses) {
        ShoppingList list = lists.requireMembership(id, user);
        var active = items.findAllByListIdOrderByCreatedAtDescIdDesc(id).stream()
                .filter(i -> Item.STATE_ACTIVE.equals(i.getState())).toList();
        var entries = new LinkedHashMap<Long,Entry>();
        var localized = localSources(active, warehouses);
        if (!active.isEmpty()) {
            var origins = active.stream().map(i -> i.getProduct().getWarehouse().getStore()).distinct().toList();
            if (!warehouses.keySet().containsAll(origins)) throw new BadRequestException("Missing original store");
            var targets = warehouses.entrySet().stream()
                    .filter(e -> origins.size() > 1 || !origins.contains(e.getKey())).map(Map.Entry::getValue).toList();
            var sources = active.stream().map(i -> localized.getOrDefault(i.getId(), i.getProduct().getId())).distinct().toList();
            for (var p : products.comparisonProducts(warehouses.values(), targets, sources))
                entries.put(p.id(), PriceMatcher.describe(p));
        }
        return new Context(list, active, warehouses, entries, members.findAllByList(id), localized);
    }

    @Transactional(readOnly = true)
    public Report compare(User user, Long id, Map<String, Long> warehouses, Options options) {
        return calculate(user, context(user, id, warehouses), options, false, List.of());
    }

    private record Pair(long source, long warehouse) {}

    private Report calculate(User user, Context ctx, Options options, boolean partial, List<String> unavailable) {
        Map<Pair,Long> personal = new HashMap<>(), reviewed = new HashMap<>();
        db.query("""
                select e.source_id, e.target_warehouse_id, coalesce(e.target_id,0), false from product_preferences e
                join items i on e.source_id=i.product_id where i.list_id=? and e.user_id=?
                union all
                select e.source_id, e.target_warehouse_id, e.target_id, true from reviewed_equivalences e
                join items i on e.source_id=i.product_id where i.list_id=?
                """, rs -> {
            (rs.getBoolean(4) ? reviewed : personal).put(new Pair(rs.getLong(1), rs.getLong(2)), rs.getLong(3));
        }, ctx.list.getId(), user.getId(), ctx.list.getId());

        var stores = StoreSelection.ALL.stream().filter(ctx.warehouses::containsKey).toList();
        var zone = ShoppingZone.resolve(user, ctx.list);
        var advisory = new LinkedHashMap<String,String>();
        if (stores.contains("carrefour")) advisory.put("carrefour", "national");
        if (stores.contains("dia") && zone.postalCode() == null && zone.diaStoreCode() == null)
            advisory.put("dia", "reference");
        String label = null;
        if (stores.contains("lidl")) {
            var branch = branches.selected(zone.lidlStoreCode(), zone.postalCode());
            label = branch.label(zone.postalCode(), zone.lidlStoreCode());
            if (zone.lidlStoreCode() == null && !branch.postalCode().equals(zone.postalCode()))
                advisory.put("lidl", "reference");
        }
        for (String paused : db.queryForList("select store from paused_price_sources order by store", String.class))
            if (stores.contains(paused)) advisory.put(paused, "paused");
        var optimizedStores = new LinkedHashSet<String>();
        var catalogs = ctx.catalog.values().stream().collect(java.util.stream.Collectors.groupingBy(e -> e.product().store()));
        var totals = new LinkedHashMap<String,Total>();
        stores.forEach(s -> totals.put(s, new Total(0,0)));
        long original = 0, mercadona = 0, lidl = 0, optimized = 0;
        int compared = 0;
        var lines = new ArrayList<Line>();
        var revision = new StringBuilder().append(ctx.list.getId()).append(ctx.list.getName()).append(ctx.list.getDefaultStore()).append(ctx.list.getZone())
                .append(ctx.members.stream().map(m -> m.getUser().getId()).sorted().toList());
        revision.append(advisory).append(label).append(MARGIN_CENTS);
        for (String store : stores) revision.append(store).append(ctx.warehouses.get(store));
        for (Item item : ctx.active) {
            Long source = ctx.source(item);
            Entry from = ctx.catalog.get(source);
            int quantity = item.getQuantity();
            Long manual = options.choices.get(item.getId());
            Map<String,Long> overrides = options.storeChoices == null ? Map.of()
                    : options.storeChoices.getOrDefault(item.getId(), Map.of());
            Offer current = (from == null ? PriceMatcher.describe(ProductResponse.from(item.getProduct())) : from).offer(quantity);
            String origin = current.product().store();
            if (!stores.containsAll(overrides.keySet()) || overrides.containsKey(origin)
                    || manual != null && !overrides.isEmpty()) throw new BadRequestException("Incompatible alternative");
            var matches = new LinkedHashMap<String,Match>();
            boolean remembered = false;
            var similarity = from == null || from.size() == null ? null : semantics.neighbors(from.product().name());
            for (String store : stores) {
                if (store.equals(origin)) {
                    if (from != null) totals.put(store, totals.get(store).add(current));
                    continue;
                }
                var key = new Pair(item.getProduct().getId(), ctx.warehouses.get(store));
                Long chosen = personal.get(key);
                if (options.policy == Policy.exact && chosen != null && chosen > 0) chosen = null;
                if (chosen != null) remembered = true;
                if (overrides.containsKey(store)) chosen = overrides.get(store);
                if (manual != null) {
                    var requested = ctx.catalog.get(manual);
                    if (manual == 0 || requested != null && store.equals(requested.product().store())) chosen = manual;
                }
                Match candidate = from == null || from.size() == null
                        ? new Match(from == null ? "unavailable" : "unknownSize", null, List.of())
                        : PriceMatcher.match(from, quantity, catalogs.getOrDefault(store, List.of()), options.policy,
                            similarity, chosen, reviewed.get(key));
                if (overrides.getOrDefault(store, 0L) > 0 && candidate.selected() == null)
                    throw new BadRequestException("Incompatible alternative");
                matches.put(store, candidate);
                if (candidate.selected() != null) totals.put(store, totals.get(store).add(candidate.selected()));
                revision.append(store).append(candidate.status()).append(candidate.selected());
            }
            boolean otherZone = from == null && !ctx.warehouses.get(origin).equals(item.getProduct().getWarehouse().getId());
            var local = matches.entrySet().stream().filter(e -> !advisory.containsKey(e.getKey()))
                    .map(Map.Entry::getValue).toList();
            Match match = best(matches.values(), manual);
            if (match.selected() != null && (advisory.containsKey(origin)
                    || advisory.containsKey(match.selected().product().store()))) {
                match = advisory.containsKey(origin) || manual != null
                        ? new Match("review", null, match.alternatives()) : best(local, null);
                if (match.selected() == null) match = new Match("review", null, match.alternatives());
            }
            boolean close = match.selected() != null
                    && Math.abs(current.totalCents() - match.selected().totalCents()) < MARGIN_CENTS;
            lines.add(new Line(item.getId(), current, match, remembered, matches, otherZone, close));
            Offer target = match.selected();
            revision.append('|').append(item.getId()).append(':').append(item.getProduct().getId()).append(current).append(match.status()).append(target)
                    .append(item.getKind()).append(item.getRecurrenceEvery()).append(item.getRecurrenceUnit())
                    .append(item.getParticipantIds().stream().sorted().toList());
            if (target == null) continue;
            compared++;
            original += current.totalCents();
            var preferred = !close && target.totalCents() < current.totalCents() ? target : current;
            optimized += preferred.totalCents();
            optimizedStores.add(preferred.product().store());
            // Legacy totals cover only the common Mercadona/Lidl subset.
            Offer m = offerAt(origin, current, matches, "mercadona");
            Offer l = offerAt(origin, current, matches, "lidl");
            if (m != null && l != null) {
                mercadona += m.totalCents();
                lidl += l.totalCents();
            }
        }
        var ranked = stores.stream().filter(s -> !advisory.containsKey(s))
                .sorted(Comparator.comparingLong(s -> totals.get(s).cents())).toList();
        if (partial || !unavailable.isEmpty() || ranked.size() < 2 || lines.isEmpty()
                || lines.stream().anyMatch(l -> advisory.containsKey(l.original.product().store())
                    || l.original.size() == null || l.otherZone)
                || ranked.stream().anyMatch(s -> totals.get(s).count() != lines.size()))
            ranked = List.of();
        return new Report(UUID.nameUUIDFromBytes(revision.toString().getBytes(StandardCharsets.UTF_8)).toString(),
                ctx.list.getName(), label, ctx.members.size(), compared, original, mercadona, lidl, optimized, lines,
                stores, totals, partial, unavailable, advisory, MARGIN_CENTS, List.copyOf(optimizedStores), ranked);
    }

    private static Offer offerAt(String origin, Offer current, Map<String,Match> matches, String store) {
        if (origin.equals(store)) return current;
        return matches.containsKey(store) ? matches.get(store).selected() : null;
    }

    private static Match best(Collection<Match> matches, Long manual) {
        var selected = matches.stream().filter(m -> m.selected() != null)
                .filter(m -> manual == null || m.selected().product().id().equals(manual))
                .min(Comparator.comparingLong(m -> m.selected().totalCents())).orElse(null);
        if (manual != null && manual > 0 && selected == null)
            throw new BadRequestException("Incompatible alternative");
        String status = selected != null ? selected.status() : matches.stream().map(Match::status)
                .min(Comparator.comparingInt(List.of("unavailable","unknownSize","review","excluded","missing")::indexOf))
                .orElse("missing");
        return new Match(status, selected == null ? null : selected.selected(),
                matches.stream().flatMap(m -> m.alternatives().stream()).toList());
    }


    @Transactional
    public void remember(User user, Long id, Map<String,Long> warehouses, Preference request) {
        Context ctx = context(user, id, warehouses);
        var item = ctx.active.stream().filter(i -> i.getId().equals(request.itemId)
                && ctx.source(i) == request.sourceId).findFirst()
                .orElseThrow(() -> new BadRequestException("Comparison changed"));
        Entry source = ctx.catalog.get(request.sourceId);
        if (source == null) throw new BadRequestException("Comparison changed");
        Entry target = request.targetId == null ? null : ctx.catalog.get(request.targetId);
        if (request.targetId != null && request.targetId != 0
                && (target == null || PriceMatcher.convert(source, item.getQuantity(), target) == null))
            throw new BadRequestException("Incompatible alternative");
        if (request.destination != null && (!warehouses.containsKey(request.destination)
                || request.destination.equals(source.product().store())
                || target != null && !request.destination.equals(target.product().store())))
            throw new BadRequestException("Incompatible alternative");
        for (var store : warehouses.entrySet()) {
            if (request.destination != null && !request.destination.equals(store.getKey())) continue;
            if (store.getKey().equals(source.product().store())) continue;
            if (target != null && !store.getKey().equals(target.product().store())) continue;
            if (request.targetId == null) {
                db.update("delete from product_preferences where user_id=? and source_id=? and target_warehouse_id=?",
                        user.getId(), item.getProduct().getId(), store.getValue());
            } else {
                db.update("""
                        insert into product_preferences(user_id,source_id,target_warehouse_id,target_id) values(?,?,?,?)
                        on conflict(user_id,source_id,target_warehouse_id) do update set target_id=excluded.target_id
                        """, user.getId(), item.getProduct().getId(), store.getValue(), request.targetId == 0 ? null : request.targetId);
            }
        }
    }

    @Transactional
    public Result apply(User user, Long id, Map<String,Long> warehouses, Apply request) {
        db.queryForList("select id from items where list_id=? order by id for update", Long.class, id);
        Context ctx = context(user, id, warehouses);
        Report report = calculate(user, ctx, request.options, false, List.of());
        if (!report.revision.equals(request.revision.toString())) throw new BadRequestException("Comparison changed");
        boolean replace = request.action == Action.replace;
        boolean optimize = request.action == Action.optimized;
        String store = optimize ? StoreSelection.canonical(String.join(",", report.stores)) : request.action.name();
        if (!replace && !optimize && !warehouses.containsKey(store))
            throw new BadRequestException("Invalid comparison stores");
        ShoppingList destination = ctx.list;
        if (!replace) {
            String suffix = switch (request.action) {
                case optimized -> " · Optimizada";
                case lidl -> " · Lidl";
                case carrefour -> " · Carrefour";
                case dia -> " · Dia";
                default -> " · Mercadona";
            };
            String name = ctx.list.getName();
            destination = lists.create(user, name.substring(0, Math.min(name.length(), 60 - suffix.length())) + suffix, store, null, ctx.list.getZone());
            for (ListMember member : ctx.members) {
                if (member.getUser().getId() != user.getId()) lists.addMember(destination, member.getUser());
            }
        }
        int count = 0;
        for (int i = 0; i < ctx.active.size(); i++) {
            Item source = ctx.active.get(i);
            Line line = report.lines.get(i);
            Offer alternative = line.match.selected();
            if ("unavailable".equals(line.match.status())) continue;
            if (replace && !request.selected.contains(source.getId())) continue;
            Offer choice = alternative;
            if (optimize && (line.withinMargin || alternative == null || alternative.totalCents() >= line.original.totalCents())) {
                choice = line.original;
            } else if (!replace && !optimize) {
                choice = offerAt(line.original.product().store(), line.original, line.matches, store);
            }
            if (choice == null) continue;
            for (var offer : List.of(line.original, choice)) {
                if (!Boolean.TRUE.equals(db.queryForObject("""
                        select exists(select 1 from products where id=? and active and unit_price_cents=?
                          and last_synced_at=? and (valid_until is null or valid_until>clock_timestamp()) for share)
                        """, Boolean.class, offer.product().id(), offer.product().unitPriceCents(),
                        java.sql.Timestamp.from(offer.product().consultedAt()))))
                    throw new BadRequestException("Comparison changed");
            }
            Item item = source;
            if (!replace) {
                item = new Item();
                item.setListId(destination.getId());
                item.setParticipantIds(new ArrayList<>(source.getParticipantIds()));
                item.setKind(source.getKind());
                item.setRecurrenceEvery(source.getRecurrenceEvery());
                item.setRecurrenceUnit(source.getRecurrenceUnit());
                item.setState(Item.STATE_ACTIVE);
                item.setAddedBy(user.getId());
                item.setCreatedAt(Instant.now());
            }
            if (replace && !destination.accepts(choice.product().store())) {
                String existing = String.join(",", StoreSelection.parse(destination.getDefaultStore()));
                destination.setDefaultStore(StoreSelection.canonical(existing + "," + choice.product().store()));
            }
            boolean original = choice.product().id().equals(source.getProduct().getId());
            item.setNearbyCode(original ? source.getNearbyCode() : null);
            item.setNearbyName(original ? source.getNearbyName() : null);
            item.setProduct(products.getReferenceById(choice.product().id()));
            item.setQuantity(choice.quantity());
            items.save(item);
            count++;
        }
        if (count == 0 || replace && count != request.selected.size()) throw new BadRequestException("Comparison changed");
        return new Result(destination.getId(), count);
    }
}
