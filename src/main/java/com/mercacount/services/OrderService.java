package com.mercacount.services;

import com.mercacount.dto.OrderDtos.BalanceResponse;
import com.mercacount.dto.OrderDtos.CreateOrderRequest;
import com.mercacount.dto.OrderDtos.NewOrderLineRequest;
import com.mercacount.dto.OrderDtos.OrderResponse;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.Item;
import com.mercacount.models.ListMember;
import com.mercacount.models.OrderLine;
import com.mercacount.models.ShoppingOrder;
import com.mercacount.models.User;
import com.mercacount.repositories.ItemRepository;
import com.mercacount.repositories.ListMemberRepository;
import com.mercacount.repositories.ShoppingOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final ShoppingOrderRepository orders;
    private final ItemRepository items;
    private final ListMemberRepository members;
    private final ShoppingListService lists;

    @Transactional
    public List<BalanceResponse> receiveAllPayments(Long listId, User user, List<BalanceResponse> expected) {
        lists.requireMembership(listId, user);
        var current = calculateBalances(listId);
        var debts = response(current).stream().filter(b -> b.balanceCents() < 0).toList();
        long total = debts.stream().mapToLong(b -> -b.balanceCents()).sum();
        if (total <= 0 || current.getOrDefault(user.getId(), 0L) != total
                || expected == null || expected.size() != debts.size()
                || !new HashSet<>(expected).containsAll(debts)
                || !memberIds(listId).containsAll(debts.stream().map(BalanceResponse::userId).toList())) {
            throw new BadRequestException("Invalid payments or outdated balances");
        }
        for (var debt : debts) {
            orders.recordPayment(listId, debt.userId(), user.getId(), -debt.balanceCents());
            current.put(debt.userId(), 0L);
        }
        current.put(user.getId(), 0L);
        return response(current);
    }

    @Transactional
    public List<BalanceResponse> receivePayment(Long listId, User user, Long payer, long amount) {
        lists.requireMembership(listId, user);
        var current = calculateBalances(listId);
        long credit = current.getOrDefault(user.getId(), 0L);
        long debt = -current.getOrDefault(payer, 0L);
        if (amount <= 0 || amount != Math.min(credit, debt) || !memberIds(listId).contains(payer)) {
            throw new BadRequestException("Invalid payment or outdated balance");
        }
        orders.recordPayment(listId, payer, user.getId(), amount);
        current.put(payer, amount - debt);
        current.put(user.getId(), credit - amount);
        return response(current);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> list(Long listId, User user) {
        lists.requireMembership(listId, user);
        return orders.findAllByListIdOrderByPurchaseDateDescCreatedAtDescIdDesc(listId).stream()
                .map(OrderResponse::from)
                .toList();
    }

    @Transactional
    public OrderResponse create(Long listId, User user, CreateOrderRequest request) {
        lists.requireMembership(listId, user);
        Set<Long> memberIds = memberIds(listId);
        if (!memberIds.contains(request.paidBy())) {
            throw new BadRequestException("Payer must be a member of the list");
        }

        ShoppingOrder order = new ShoppingOrder();
        order.setListId(listId);
        order.setPaidBy(request.paidBy());
        order.setShippingCents(request.shippingCents());
        Set<Long> shippingIds = memberIds;
        if (request.shippingShares() != null) {
            validateShares(request.shippingShares(), memberIds, request.shippingCents());
            order.getShippingShares().putAll(request.shippingShares());
            shippingIds = request.shippingShares().keySet();
        }
        order.setShippingParticipantIds(shippingIds.toArray(Long[]::new));
        order.setCreatedAt(Instant.now());
        order.setPurchaseDate(request.purchaseDate() != null ? request.purchaseDate()
                : LocalDate.ofInstant(order.getCreatedAt(), ZoneId.of("Europe/Madrid")));

        Set<Long> seenItems = new HashSet<>();
        List<Item> toDelete = new ArrayList<>();
        List<Item> toSchedule = new ArrayList<>();
        int total = request.shippingCents();

        for (NewOrderLineRequest requested : request.lines()) {
            if (!seenItems.add(requested.itemId())) {
                throw new BadRequestException("Duplicate item in order");
            }
            Item item = items.findByIdAndListId(requested.itemId(), listId)
                    .orElseThrow(() -> new ResourceNotFoundException("Item not found"));
            if (!Item.STATE_ACTIVE.equals(item.getState())) {
                throw new BadRequestException("Item is not in the list");
            }

            List<Long> participantIds = item.getParticipantIds().stream()
                    .filter(memberIds::contains)
                    .distinct()
                    .toList();
            if (participantIds.isEmpty()) {
                participantIds = List.of(request.paidBy());
            }

            int unitPriceCents = item.getProduct().getUnitPriceCents();
            if (requested.unitPriceCents() != null) {
                if (unitPriceCents > 0) {
                    orders.recordReceiptPrice(item.getProduct().getWarehouse().getStore(),
                            requested.unitPriceCents() - unitPriceCents);
                }
                unitPriceCents = requested.unitPriceCents();
            }
            if (unitPriceCents <= 0) throw new BadRequestException("Enter the price on the receipt");
            long newTotal = total + (long) requested.quantity() * unitPriceCents;
            if (newTotal > Integer.MAX_VALUE) throw new BadRequestException("Order total too large");
            if (requested.shares() != null) {
                validateShares(requested.shares(), memberIds, newTotal - total);
                participantIds = List.copyOf(requested.shares().keySet());
            }
            total = (int) newTotal;

            OrderLine line = new OrderLine();
            line.setProductId(item.getProduct().getId());
            line.setName(item.getProduct().getName());
            line.setStore(item.getProduct().getWarehouse().getStore());
            line.setQuantity(requested.quantity());
            line.setUnitPriceCents(unitPriceCents);
            line.setParticipantIds(new ArrayList<>(participantIds));
            if (requested.shares() != null) line.getShares().putAll(requested.shares());
            order.addLine(line);

            if (Item.KIND_RECURRING.equals(item.getKind())
                    && item.getRecurrenceEvery() != null && item.getRecurrenceUnit() != null) {
                toSchedule.add(item);
            } else {
                toDelete.add(item);
            }
        }

        order.setTotalCents(total);
        ShoppingOrder saved = orders.save(order);

        Instant now = Instant.now();
        for (Item item : toSchedule) {
            item.setState(Item.STATE_SCHEDULED);
            item.setNextAppearance(Recurrences.next(now, item.getRecurrenceEvery(), item.getRecurrenceUnit()));
        }
        if (!toSchedule.isEmpty()) {
            items.saveAll(toSchedule);
        }
        if (!toDelete.isEmpty()) {
            items.deleteAll(toDelete);
        }

        return OrderResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public List<BalanceResponse> balances(Long listId, User user) {
        lists.requireMembership(listId, user);
        return response(calculateBalances(listId));
    }

    private static void validateShares(Map<Long, Integer> shares, Set<Long> members, long total) {
        if (shares.isEmpty() || !members.containsAll(shares.keySet())
                || shares.values().stream().anyMatch(c -> c == null || c < 0)
                || shares.values().stream().mapToLong(Integer::longValue).sum() != total) {
            throw new BadRequestException("Invalid order shares");
        }
    }

    private Map<Long, Long> calculateBalances(Long listId) {
        List<ListMember> listMembers = members.findAllByList(listId);
        List<Long> memberIds = listMembers.stream().map(m -> m.getUser().getId()).toList();

        Map<Long, Long> balances = new LinkedHashMap<>();
        for (Long memberId : memberIds) {
            balances.put(memberId, 0L);
        }

        for (ShoppingOrder order : orders.findAllByListIdOrderByPurchaseDateDescCreatedAtDescIdDesc(listId)) {
            balances.merge(order.getPaidBy(), (long) order.getTotalCents(), Long::sum);

            for (OrderLine line : order.getLines()) {
                List<Long> participants = line.getParticipantIds().isEmpty()
                        ? List.of(order.getPaidBy())
                        : line.getParticipantIds();
                long lineTotal = (long) line.getQuantity() * line.getUnitPriceCents();
                debit(balances, line.getShares(), participants, lineTotal);
            }

            List<Long> shippingParticipants = order.getShippingParticipantIds() == null
                    ? memberIds : List.of(order.getShippingParticipantIds());
            if (order.getShippingCents() > 0) {
                debit(balances, order.getShippingShares(), shippingParticipants, order.getShippingCents());
            }
        }

        for (var payment : orders.payments(listId)) {
            balances.merge(payment.getPayer(), payment.getAmount(), Long::sum);
            balances.merge(payment.getRecipient(), -payment.getAmount(), Long::sum);
        }
        return balances;
    }

    private List<BalanceResponse> response(Map<Long, Long> balances) {
        return balances.entrySet().stream()
                .map(entry -> new BalanceResponse(entry.getKey(), entry.getValue()))
                .toList();
    }

    private Set<Long> memberIds(Long listId) {
        Set<Long> ids = new LinkedHashSet<>();
        for (ListMember member : members.findAllByList(listId)) {
            ids.add(member.getUser().getId());
        }
        return ids;
    }

    private static void debit(Map<Long, Long> balances, Map<Long, Integer> shares,
                              List<Long> participants, long total) {
        if (!shares.isEmpty()) {
            shares.forEach((id, cents) -> balances.merge(id, -cents.longValue(), Long::sum));
        } else if (!participants.isEmpty()) {
            // Orders placed before explicit shares used equal parts in participant order.
            int count = participants.size();
            for (int i = 0; i < count; i++) {
                long part = total / count + (i < total % count ? 1 : 0);
                balances.merge(participants.get(i), -part, Long::sum);
            }
        }
    }
}
