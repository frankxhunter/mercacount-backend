package com.mercacount.oauth;

import com.mercacount.models.ShoppingZone;
import com.mercacount.dto.ItemDtos.ItemResponse;
import com.mercacount.models.Item;
import com.mercacount.models.User;
import com.mercacount.services.CatalogService;
import com.mercacount.services.ShoppingListService;
import com.mercacount.repositories.ItemRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class ListPlan {
    private final ShoppingListService lists;
    private final ItemRepository items;
    private final CatalogService catalog;

    record Request(@Positive long listId, @NotNull @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String operationId,
                   @NotNull @Size(min=1,max=50) List<@NotNull @Valid Change> changes,
                   @Size(max=50) List<@NotBlank @Size(max=160) String> skipped) {
        Request { if (skipped == null) skipped = List.of(); }
    }
    record Change(@NotNull @Pattern(regexp="add|ensure|set|remove") String op,
                  @Positive Long productId, @Positive Long itemId, @Positive Integer quantity,
                  boolean separate, @Size(max=100) String recipeAmount, boolean onlyMe) {}
    record Line(String op, Long itemId, long productId, String name, String store, String packaging, int current, int quantity,
                List<Long> participantIds, List<String> participants, String recipeAmount, int unitPriceCents, boolean separate) {}
    record Preview(String listName, List<Line> changes, List<Line> covered, List<String> skipped,
                   long additionalCents, boolean partialEstimate, List<ItemResponse> snapshot) {}

    Preview calculate(User user, Request request) {
        var list = lists.requireMembership(request.listId, user);
        var all = items.findAllByListIdOrderByCreatedAtDescIdDesc(request.listId).stream()
                .map(ItemResponse::from).toList();
        var labels = new HashMap<Long, String>();
        for (var member : lists.members(request.listId, user)) {
            var person = member.getUser();
            String name = person.getDisplayName();
            labels.put(person.getId(), person.getId() == user.getId() ? "Tú" :
                    name == null || name.isBlank() ? "Miembro #" + person.getId() : name);
        }
        var everyone = labels.keySet().stream().sorted().toList();
        if (!labels.containsKey(user.getId())) throw new ListProposals.Failure(409);
        var changes = new ArrayList<Line>();
        var covered = new ArrayList<Line>();
        var touched = new HashSet<Long>();
        long total = 0;
        boolean partial = false;
        for (Change c : request.changes) {
            boolean byProduct = c.op.equals("add") || c.op.equals("ensure");
            if (byProduct != (c.productId != null) || byProduct == (c.itemId != null)
                    || c.op.equals("remove") != (c.quantity == null) || (!byProduct && (c.separate || c.onlyMe)))
                throw new ListProposals.Failure(400);
            var requested = c.onlyMe ? List.of(user.getId()) : everyone;
            ItemResponse target = null;
            long product;
            if (byProduct) {
                product = c.productId;
                var matches = all.stream().filter(i -> i.product().id().equals(c.productId)).toList();
                boolean recurring = matches.stream().anyMatch(i -> Item.KIND_RECURRING.equals(i.kind()));
                if (c.separate && !recurring)
                    throw new ListProposals.Failure(400);
                // Una línea personal y otra compartida pueden tener el mismo producto.
                // Solo sumar envases cuando coinciden todos los participantes.
                var compatible = matches.stream()
                        .filter(i -> !c.separate || !Item.KIND_RECURRING.equals(i.kind()))
                        .filter(i -> i.participantIds().stream().sorted().toList().equals(requested))
                        .toList();
                if (compatible.size() > 1 || (recurring && !c.separate && compatible.isEmpty())) throw new ListProposals.Failure(422);
                if (!compatible.isEmpty()) target = compatible.getFirst();
            } else {
                target = all.stream().filter(i -> i.id().equals(c.itemId)).findFirst()
                        .orElseThrow(() -> new ListProposals.Failure(409));
                product = target.product().id();
            }
            if (!touched.add(product)) throw new ListProposals.Failure(422);
            if (target != null && (!Item.KIND_ONCE.equals(target.kind()) || !Item.STATE_ACTIVE.equals(target.state())))
                throw new ListProposals.Failure(422);
            var p = catalog.get(ShoppingZone.resolve(user, list), product);
            if (!list.accepts(p.getWarehouse().getStore())) throw new ListProposals.Failure(422);
            if (!p.isActive()) throw new ListProposals.Failure(409);
            int before = target == null ? 0 : target.quantity();
            long after = switch (c.op) {
                case "add" -> (long) before + c.quantity;
                case "ensure" -> Math.max(before, c.quantity);
                case "set" -> c.quantity;
                case "remove" -> 0;
                default -> throw new ListProposals.Failure(400);
            };
            if (after > Integer.MAX_VALUE) throw new ListProposals.Failure(400);
            var participants = target == null ? requested : target.participantIds();
            if (participants.isEmpty() || !labels.keySet().containsAll(participants))
                throw new ListProposals.Failure(409);
            var line = new Line(c.op, target == null ? null : target.id(), product, p.getName(), p.getWarehouse().getStore(), p.getPackaging(),
                    before, (int)after, participants, participants.stream().map(labels::get).toList(),
                    c.recipeAmount, p.getUnitPriceCents(), c.separate);
            (before == after ? covered : changes).add(line);
            if (after > before) {
                if (p.getUnitPriceCents() == 0 || p.getPackaging() == null || p.getPackaging().isBlank()) partial = true;
                else total = Math.addExact(total, (after - before) * p.getUnitPriceCents());
            }
        }
        var snapshot = all.stream().filter(i -> touched.contains(i.product().id())).toList();
        return new Preview(list.getName(), changes, covered, request.skipped, total, partial, snapshot);
    }
}
