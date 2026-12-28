package com.mercacount.services;

import com.mercacount.models.ShoppingZone;
import com.mercacount.catalog.*;
import com.mercacount.catalog.PriceMatcher.*;
import com.mercacount.dto.CatalogDtos.ProductResponse;
import com.mercacount.exceptions.BadRequestException;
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

    public record Options(@NotNull Policy policy, @NotNull Map<Long, @NotNull @PositiveOrZero Long> choices) {}
    public record Line(Long itemId, Offer original, Match match, boolean remembered) {}
    public record Report(String revision, String name, String lidlStore, int memberCount, int compared,
                         long originalCents, long mercadonaCents, long lidlCents, long optimizedCents, List<Line> lines) {}
    public enum Action { mercadona, lidl, optimized, replace }
    public record Apply(@NotNull @Valid Options options, @NotNull UUID revision, @NotNull Action action,
                        @NotNull Set<@NotNull Long> selected) {}
    public record Result(Long listId, int count) {}
    public record Preference(@NotNull Long itemId, @NotNull Long sourceId, @PositiveOrZero Long targetId) {}
    private record Context(ShoppingList list, List<Item> active, Map<String,Long> warehouses,
                           Map<Long,Entry> catalog, List<ListMember> members) {}

    private static String other(String store) {
        return "mercadona".equals(store) ? "lidl" : "mercadona";
    }

    // Resolve lazy catalog synchronization before opening the list transaction.
    public Map<String, Long> warehouses(User user, Long listId) {
        var zone = ShoppingZone.resolve(user, lists.requireMembership(listId, user));
        return Map.of("mercadona", catalog.warehouseFor(zone, "mercadona").getId(),
                "lidl", catalog.warehouseFor(zone, "lidl").getId());
    }

    private Context context(User user, Long id, Map<String,Long> warehouses) {
        ShoppingList list = lists.requireMembership(id, user);
        var active = items.findAllByListIdOrderByCreatedAtDescIdDesc(id).stream()
                .filter(i -> Item.STATE_ACTIVE.equals(i.getState())).toList();
        var entries = new LinkedHashMap<Long,Entry>();
        if (!active.isEmpty()) {
            var targets = active.stream().map(i -> warehouses.get(other(i.getProduct().getWarehouse().getStore())))
                    .distinct().toList();
            var sources = active.stream().map(i -> i.getProduct().getId()).distinct().toList();
            for (var p : products.comparisonProducts(warehouses.values(), targets, sources)) {
                entries.put(p.id(), PriceMatcher.describe(p));
            }
        }
        return new Context(list, active, warehouses, entries, members.findAllByList(id));
    }

    @Transactional(readOnly = true)
    public Report compare(User user, Long id, Map<String, Long> warehouses, Options options) {
        return calculate(user, context(user, id, warehouses), options);
    }

    private Report calculate(User user, Context ctx, Options options) {
        Map<Long,Long> personal = new HashMap<>(), reviewed = new HashMap<>();
        db.query("""
                select e.source_id, coalesce(e.target_id,0), false from product_preferences e
                join items i on e.source_id=i.product_id where i.list_id=? and e.user_id=?
                and target_warehouse_id in (?,?)
                union all
                select e.source_id, e.target_id, true from reviewed_equivalences e
                join items i on e.source_id=i.product_id where i.list_id=? and target_warehouse_id in (?,?)
                """, rs -> {
            (rs.getBoolean(3) ? reviewed : personal).put(rs.getLong(1), rs.getLong(2));
        }, ctx.list.getId(), user.getId(), ctx.warehouses.get("mercadona"), ctx.warehouses.get("lidl"),
                ctx.list.getId(), ctx.warehouses.get("mercadona"), ctx.warehouses.get("lidl"));

        long original = 0, mercadona = 0, lidl = 0, optimized = 0;
        int compared = 0;
        var lines = new ArrayList<Line>();
        var revision = new StringBuilder().append(ctx.list.getId()).append(ctx.list.getName()).append(ctx.list.getDefaultStore()).append(ctx.list.getZone())
                .append(ctx.members.stream().map(m -> m.getUser().getId()).sorted().toList());
        for (Item item : ctx.active) {
            Long source = item.getProduct().getId();
            Entry from = ctx.catalog.get(source);
            int quantity = item.getQuantity();
            boolean manual = options.choices.containsKey(item.getId());
            Long chosen = manual ? options.choices.get(item.getId()) : personal.get(source);
            if (!manual && options.policy == Policy.exact && chosen != null && chosen > 0) chosen = null;
            Offer current = (from == null ? PriceMatcher.describe(ProductResponse.from(item.getProduct())) : from).offer(quantity);
            Match match;
            if (from == null || from.size() == null) {
                match = new Match(from == null ? "unavailable" : "unknownSize", null, List.of());
            } else {
                match = PriceMatcher.match(from, quantity, ctx.catalog.values(), options.policy,
                        semantics.neighbors(from.product().name()), chosen, reviewed.get(source));
                if (manual && chosen > 0 && match.selected() == null)
                    throw new BadRequestException("Incompatible alternative");
            }
            lines.add(new Line(item.getId(), current, match, !manual && chosen != null));
            Offer target = match.selected();
            revision.append('|').append(item.getId()).append(current).append(match.status()).append(target)
                    .append(item.getKind()).append(item.getRecurrenceEvery()).append(item.getRecurrenceUnit())
                    .append(item.getParticipantIds().stream().sorted().toList());
            if (target == null) continue;
            compared++;
            boolean isMercadona = "mercadona".equals(current.product().store());
            original += current.totalCents();
            mercadona += isMercadona ? current.totalCents() : target.totalCents();
            lidl += isMercadona ? target.totalCents() : current.totalCents();
            optimized += Math.min(current.totalCents(), target.totalCents());
        }
        var zone = ShoppingZone.resolve(user, ctx.list);
        var branch = branches.selected(zone.lidlStoreCode(), zone.postalCode());
        String label = branch.label(zone.postalCode(), zone.lidlStoreCode());
        return new Report(UUID.nameUUIDFromBytes(revision.toString().getBytes(StandardCharsets.UTF_8)).toString(),
                ctx.list.getName(), label, ctx.members.size(), compared, original, mercadona, lidl, optimized, lines);
    }

    @Transactional
    public void remember(User user, Long id, Map<String,Long> warehouses, Preference request) {
        Context ctx = context(user, id, warehouses);
        var item = ctx.active.stream().filter(i -> i.getId().equals(request.itemId)
                && i.getProduct().getId().equals(request.sourceId)).findFirst()
                .orElseThrow(() -> new BadRequestException("Comparison changed"));
        Entry source = ctx.catalog.get(request.sourceId);
        if (source == null) throw new BadRequestException("Comparison changed");
        Long warehouse = warehouses.get(other(source.product().store()));
        if (request.targetId == null) {
            db.update("delete from product_preferences where user_id=? and source_id=? and target_warehouse_id=?",
                    user.getId(), request.sourceId, warehouse);
            return;
        }
        Entry target = ctx.catalog.get(request.targetId);
        if (request.targetId != 0 && (target == null || PriceMatcher.convert(source, item.getQuantity(), target) == null))
            throw new BadRequestException("Incompatible alternative");
        db.update("""
                insert into product_preferences(user_id,source_id,target_warehouse_id,target_id) values(?,?,?,?)
                on conflict(user_id,source_id,target_warehouse_id) do update set target_id=excluded.target_id
                """, user.getId(), request.sourceId, warehouse, request.targetId == 0 ? null : request.targetId);
    }

    @Transactional
    public Result apply(User user, Long id, Map<String,Long> warehouses, Apply request) {
        Context ctx = context(user, id, warehouses);
        Report report = calculate(user, ctx, request.options);
        if (!report.revision.equals(request.revision.toString())) throw new BadRequestException("Comparison changed");
        boolean replace = request.action == Action.replace;
        boolean optimize = request.action == Action.optimized;
        String store = optimize ? "both" : request.action.name();
        ShoppingList destination = ctx.list;
        if (!replace) {
            String suffix = switch (request.action) {
                case optimized -> " · Optimizada";
                case lidl -> " · Lidl";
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
            if (optimize && (alternative == null || alternative.totalCents() >= line.original.totalCents())) {
                choice = line.original;
            } else if (!replace && store.equals(line.original.product().store())) {
                choice = line.original;
            }
            if (choice == null) continue;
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
            if (replace && !destination.accepts(choice.product().store())) destination.setDefaultStore("both");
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
