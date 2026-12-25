package com.mercacount.repositories;

import com.mercacount.catalog.ProductData;
import com.mercacount.dto.CatalogDtos.SearchResult;
import com.mercacount.models.*;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ProductRepositorySearchTest {

    @Autowired
    ProductRepository products;

    @Autowired
    TestEntityManager em;

    @Test
    void searchRanksByMatchPercentAcrossPages() {
        Warehouse warehouse = new Warehouse("test", UUID.randomUUID().toString().substring(0, 20));
        em.persist(warehouse);

        save(warehouse, "Leche");
        save(warehouse, "Leche desnatada");
        save(warehouse, "Pan de leche");
        save(warehouse, "Bebida de leche");
        save(warehouse, "Pan");
        em.flush();
        em.clear();

        Page<SearchResult> first = products.searchRanked(warehouse.getId(), 1L, "leche", PageRequest.of(0, 2));
        Page<SearchResult> second = products.searchRanked(warehouse.getId(), 1L, "leche", PageRequest.of(1, 2));

        assertEquals(4, first.getTotalElements());
        assertEquals(List.of("leche", "leche desnatada"),
                first.getContent().stream().map(r -> r.name().toLowerCase()).toList());
        assertEquals(List.of("pan de leche", "bebida de leche"),
                second.getContent().stream().map(r -> r.name().toLowerCase()).toList());
    }

    @Test
    void mixedSearchCombinesStoresBeforePaginationAndExcludesExpiredOffers() {
        var lidl = em.persist(new Warehouse("lidl", "test-" + UUID.randomUUID().toString().substring(0, 12)));
        var mercadona = em.persist(new Warehouse("mercadona", "test-" + UUID.randomUUID().toString().substring(0, 12)));
        save(lidl, "Leche").setImageUrl("https://www.lidl.es/assets/gcp123.png");
        save(lidl, "Leche sin foto");
        save(lidl, "Leche sin precio").setUnitPriceCents(0);
        Product expired = save(lidl, "Leche entera");
        expired.setImageUrl("https://www.lidl.es/assets/gcp123.png");
        expired.setValidUntil(Instant.EPOCH);
        save(mercadona, "Leche desnatada");
        em.flush();
        var ids = List.of(lidl.getId(), mercadona.getId());
        var first = products.searchRanked(ids, 1L, "leche", PageRequest.of(0, 1));
        assertEquals(2, first.getTotalElements());
        assertEquals("lidl", first.getContent().getFirst().store());
        assertEquals("mercadona", products.searchRanked(ids, 1L, "leche", PageRequest.of(1, 1))
                .getContent().getFirst().store());
    }

    @Test
    void personalHistoryPrecedesExactMatchesBeforePagination() {
        Warehouse warehouse = em.persist(new Warehouse("test", "milk"));
        save(warehouse, "Leche");
        Product skim = save(warehouse, "Leche desnatada");
        Product whole = save(warehouse, "Leche entera");
        User buyer = memberUser();
        User other = memberUser();
        ShoppingList list = new ShoppingList();
        list.setName("Casa");
        list.setCreatedBy(buyer);
        list.setCreatedAt(Instant.now());
        em.persist(list);
        for (User user : List.of(buyer, other)) {
            ListMember member = new ListMember();
            member.setUser(user);
            member.setList(list);
            member.setJoinedAt(Instant.now());
            em.persist(member);
        }

        ShoppingOrder order = new ShoppingOrder();
        order.setListId(list.getId());
        order.setPaidBy(other.getId());
        order.setCreatedAt(Instant.now());
        order.setPurchaseDate(LocalDate.now());
        OrderLine line = new OrderLine();
        line.setProductId(skim.getId());
        line.setName(skim.getName());
        line.setQuantity(1);
        line.getParticipantIds().add(buyer.getId());
        order.addLine(line);
        em.persist(order);

        Item item = new Item();
        item.setListId(list.getId());
        item.setAddedBy(other.getId());
        item.setProduct(whole);
        item.setQuantity(1);
        item.setKind(Item.KIND_ONCE);
        item.setState(Item.STATE_ACTIVE);
        item.setCreatedAt(Instant.now());
        em.persist(item);
        em.flush();

        var first = products.searchRanked(warehouse.getId(), buyer.getId(), "leche", PageRequest.of(0, 1));
        assertEquals(3, first.getTotalElements());
        assertEquals(skim.getId(), first.getContent().get(0).id());
        assertTrue(first.getContent().get(0).favorite());
        var rest = products.searchRanked(warehouse.getId(), buyer.getId(), "leche", PageRequest.of(1, 1));
        assertEquals("Leche", rest.getContent().get(0).name());
        assertFalse(rest.getContent().get(0).favorite());

        var shared = products.searchRanked(warehouse.getId(), other.getId(), "leche", PageRequest.of(0, 3));
        assertEquals(whole.getId(), shared.getContent().get(0).id());
        assertEquals(List.of(true, false, false), shared.stream().map(SearchResult::favorite).toList());

        var ids = List.of(warehouse.getId());
        var page = PageRequest.of(0, 1);
        assertTrue(products.searchRanked(ids, other.getId(), "", true, page).isEmpty());
        for (int i = 0; i < 2; i++) {
            var purchase = new ShoppingOrder();
            purchase.setListId(list.getId());
            purchase.setPaidBy(buyer.getId());
            purchase.setCreatedAt(Instant.now());
            purchase.setPurchaseDate(LocalDate.now());
            var purchased = new OrderLine();
            purchased.setProductId(whole.getId());
            purchased.setName(whole.getName());
            purchased.setQuantity(1);
            purchased.getParticipantIds().add(buyer.getId());
            purchase.addLine(purchased);
            em.persist(purchase);
        }
        em.flush();
        var suggestions = products.searchRanked(ids, buyer.getId(), "", true, page);
        assertEquals(2, suggestions.getTotalElements());
        assertEquals(whole.getId(), suggestions.getContent().getFirst().id());
    }

    @Test
    void filtersPricesBeforeCombiningAndPagingStores() {
        var mercadona = em.persist(new Warehouse("mercadona", "price-test"));
        var lidl = em.persist(new Warehouse("lidl", "price-test"));
        save(mercadona, "Leche entera").setUnitPriceCents(300);
        save(mercadona, "Leche entera Hacendado").setUnitPriceCents(576);
        var pack = save(lidl, "Leche entera Milbona");
        pack.setUnitPriceCents(301);
        pack.setImageUrl("https://www.lidl.es/assets/gcp1.png");
        em.flush();
        var ids = List.of(mercadona.getId(), lidl.getId());
        var first = products.searchRanked(ids, 1L, "Leche de mas de 3€", PageRequest.of(0, 1));
        var second = products.searchRanked(ids, 1L, "Leche de mas de 3€", PageRequest.of(1, 1));
        assertEquals(2, first.getTotalElements());
        assertEquals(List.of(301, 576), java.util.stream.Stream.concat(first.stream(), second.stream())
                .map(SearchResult::unitPriceCents).sorted().toList());
        for (Long id : ids) {
            assertEquals(1, products.searchRanked(id, 1L, "leche >3€", PageRequest.of(0, 10)).getTotalElements());
        }
    }

    private User memberUser() {
        User user = new User();
        user.setRole(Roles.USER);
        user.setEmail(UUID.randomUUID() + "@example.com");
        user.setPassword("test");
        return em.persist(user);
    }

    private Product save(Warehouse warehouse, String name) {
        Product product = new Product(warehouse, UUID.randomUUID().toString().substring(0, 20));
        product.apply(new ProductData(product.getExternalId(), name, null, null, 100, null, null, null), Instant.now());
        return em.persist(product);
    }
}
