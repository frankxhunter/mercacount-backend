package com.mercacount.services;

import com.mercacount.catalog.LidlStores;
import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.mercacount.catalog.PriceMatcher.Policy;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.User;
import com.mercacount.repositories.UserRepository;
import com.mercacount.services.ComparisonService.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ComparisonServiceTest {
    @Autowired ComparisonService service;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService details;
    @Autowired JdbcTemplate db;
    @Autowired DataSource dataSource;
    @Autowired EntityManager em;
    @Autowired UserRepository users;
    @MockitoBean LidlStores stores;
    private User user;
    private final Options options = new Options(Policy.standard, Map.of());
    private final Map<String,Long> warehouses = Map.of("mercadona", -710L, "lidl", -711L);

    @BeforeEach void seed() {
        when(stores.selected(null, "16002")).thenReturn(new LidlStores.Store("ES0573","Cuenca","16002"));
        when(stores.forPostalCode("16002")).thenReturn(new LidlStores.Store("ES0573","Cuenca","16002"));
        db.update("""
                insert into users(id,email,role,postal_code) values
                (-710,'cmp1@example.test','USER','16002'),(-711,'cmp2@example.test','USER','16002'),
                (-712,'cmp3@example.test','USER','16002')
                """);
        db.update("update users set email_verified=true where id in (-710,-711,-712)");
        user = users.findById(-710L).orElseThrow();
        db.update("insert into shopping_lists(id,name,created_by,created_at) values(-710,'Casa',-710,now())");
        db.update("insert into list_members(list_id,user_id,joined_at) values(-710,-710,now()),(-710,-711,now())");
        db.update("insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at) values(-710,'mercadona','cmp','OK',now()),(-711,'lidl','ES','OK',now())");
        db.update("insert into postal_code_warehouses(store,postal_code,warehouse_id,resolved_at) values('mercadona','16002',-710,now())");
        db.update("""
                insert into products(id,warehouse_id,external_id,name,search_name,packaging,unit_price_cents,image_url,last_synced_at)
                values (71000,-710,'a','Arroz largo Hacendado','arroz','1 kg',150,null,now()),
                       (71001,-711,'b','Arroz largo Campo Largo','arroz','500g',60,'https://mam.cdn.schwarz/m/test',now()),
                       (71002,-710,'c','Fruta','fruta','Pieza',70,null,now()),
                       (71003,-711,'d','Arroz especial','arroz','1kg',160,'https://mam.cdn.schwarz/m/alt',now())
                """);
        db.update("""
                insert into items(id,list_id,product_id,quantity,kind,recurrence_every,recurrence_unit,state,added_by,created_at)
                values (71000,-710,71000,2,'recurring',2,'week','active',-710,now()),
                       (71001,-710,71002,1,'once',null,null,'active',-710,now()),
                       (71002,-710,71000,2,'recurring',1,'month','scheduled',-710,now())
                """);
        db.update("insert into item_participants values(71000,-710),(71000,-711),(71001,-710),(71002,-710)");
    }

    private String bearer(String email) {
        return "Bearer " + jwt.generateAccessToken((AccountDetails) details.loadUserByUsername(email));
    }

    @Test void comparesReadyStoresWhenAnotherCatalogIsUnavailable() {
        db.update("insert into warehouses(id,store,code,last_sync_status,product_count,last_sync_finished_at) values(-715,'carrefour','ES','FAILED',0,now())");
        var report = service.preview(user, -710L, new Options(Policy.standard, Map.of(), List.of("mercadona","lidl","carrefour")));
        assertEquals(List.of("carrefour"), report.unavailableStores());
        assertEquals(1, report.compared());
    }

    @Test void fourChainsComparePerStoreAndCopyTheRequestedAlternative() {
        db.update("update shopping_lists set default_store='mercadona,lidl,carrefour,dia' where id=-710");
        db.update("""
                insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at,product_count)
                values(-715,'carrefour','ES','OK',now(),1),(-716,'dia','16002','PARTIAL',null,1)
                """);
        db.update("""
                insert into products(id,warehouse_id,external_id,name,search_name,unit_price_cents,last_synced_at)
                values (71004,-715,'c1','Arroz largo Carrefour 1 kg.','arroz',110,now()),
                       (71005,-716,'d1','Arroz largo Dia Arrozona 500 g','arroz',50,now())
                """);
        var all = service.warehouses(user, -710L);
        var r = service.compare(user, -710L, all, options);
        assertEquals(List.of("mercadona","lidl","carrefour","dia"), r.stores());
        assertEquals(new Total(370,2), r.totals().get("mercadona"));
        assertEquals(new Total(220,1), r.totals().get("carrefour"));
        assertEquals(new Total(200,1), r.totals().get("dia"));
        assertEquals(200, r.optimizedCents());
        assertEquals(1, r.compared());
        var rice = r.lines().stream().filter(l -> l.itemId() == 71000L).findFirst().orElseThrow();
        assertEquals(3, rice.matches().size());
        assertEquals("dia", rice.match().selected().product().store());
        assertEquals(4, rice.match().selected().quantity());
        var manual = new Options(Policy.standard, Map.of(71000L,71004L));
        assertEquals("national", r.advisoryStores().get("carrefour"));
        assertEquals(0, service.compare(user,-710L,all,manual).compared());
        var copy = service.apply(user,-710L,all,new Apply(options, UUID.fromString(r.revision()),Action.carrefour,Set.of()));
        var optimized = service.apply(user,-710L,all,new Apply(options, UUID.fromString(r.revision()),Action.optimized,Set.of()));
        em.flush();
        assertEquals(71004,db.queryForObject("select product_id from items where list_id=?", Integer.class,copy.listId()));
        assertEquals(4,db.queryForObject("select quantity from items where list_id=? and product_id=71005", Integer.class,optimized.listId()));
        assertEquals("mercadona,lidl,carrefour,dia",db.queryForObject("select default_store from shopping_lists where id=?",String.class,optimized.listId()));
        var multiple = new Options(Policy.exact, Map.of(), null,
                Map.of(71000L, Map.of("carrefour", 71004L, "dia", 71005L, "lidl", 71003L)));
        var picked = service.compare(user,-710L,all,multiple);
        var row = picked.lines().stream().filter(l -> l.itemId() == 71000L).findFirst().orElseThrow();
        assertTrue(row.matches().values().stream().allMatch(m -> m.status().equals("confirmed")));
        assertEquals(71005L, row.match().selected().product().id());
        assertThrows(BadRequestException.class, () -> service.compare(user,-710L,all,
                new Options(Policy.standard, Map.of(), null, Map.of(71000L, Map.of("dia",71004L)))));
        service.remember(user,-710L,all,new Preference(71000L,71000L,71003L));
        service.remember(user,-710L,all,new Preference(71000L,71000L,71004L));
        assertEquals(new Total(320,1), service.compare(user,-710L,all,manual).totals().get("lidl"));
        service.remember(user,-710L,all,new Preference(71000L,71000L,null,null,"carrefour"));
        assertEquals(new Total(320,1), service.compare(user,-710L,all,options).totals().get("lidl"));
        db.update("update products set unit_price_cents=112 where id=71004");
        assertThrows(BadRequestException.class, () -> service.apply(user,-710L,all,
                new Apply(options,UUID.fromString(r.revision()),Action.optimized,Set.of())));
        assertThrows(BadRequestException.class, () -> service.warehouses(user, -710L, List.of("dia","dia")));
    }

    @Test void searchPricesCoverTheFullListQuantity() throws Exception {
        var path = "/api/catalog/search?store=lidl&listId=-710&q=arroz&comparisonItemId=71000";
        mvc.perform(get(path).header("Authorization",bearer(user.getEmail()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.comparisonPrices.71001.quantity").value(4))
                .andExpect(jsonPath("$.comparisonPrices.71001.totalCents").value(240))
                .andExpect(jsonPath("$.comparisonPrices.71001.perUnitCents").value(120));
        mvc.perform(get(path).header("Authorization",bearer("cmp3@example.test"))).andExpect(status().isNotFound());
    }

    @Test void zoneChangeOnlyRepricesExactLocalSkuWithoutModifyingTheList() {
        db.update("insert into warehouses(id,store,code) values(-713,'mercadona','trip')");
        var moved = Map.of("mercadona", -713L, "lidl", -711L);
        var before = service.compare(user, -710L, moved, options);
        assertEquals(0, before.compared());
        assertTrue(before.lines().stream().allMatch(Line::otherZone));
        db.update("""
                insert into products(id,warehouse_id,external_id,name,search_name,packaging,unit_price_cents,last_synced_at)
                values (71006,-713,'a','Arroz largo Hacendado','arroz','1 kg',180,now())
                """);
        var after = service.compare(user, -710L, moved, options);
        assertEquals(360, after.originalCents());
        assertEquals(71000, db.queryForObject("select product_id from items where id=71000", Integer.class));
    }

    @Test void travelZoneSharedOnlyByMembers() throws Exception {
        var token = bearer(user.getEmail());
        var other = bearer("cmp2@example.test");
        var outsider = bearer("cmp3@example.test");
        db.update("insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at) values(-713,'mercadona','trip','OK',now())");
        db.update("insert into postal_code_warehouses(store,postal_code,warehouse_id,resolved_at) values('mercadona','08204',-713,now())");
        db.update("update products set warehouse_id=-713 where id=71002");
        var branch = new LidlStores.Store("ES0243","Sabadell","08205");
        when(stores.directory()).thenReturn(List.of(branch));
        when(stores.selected("ES0243","08204")).thenReturn(branch);
        when(stores.forPostalCode("08204")).thenReturn(branch);
        db.update("insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at) values(-714,'lidl','ES0243','OK',now())");
        db.update("update products set warehouse_id=-714 where id=71001");
        String zone = "{\"postalCode\":\"08204\",\"lidlStoreCode\":\"ES0243\"}";
        mvc.perform(post("/api/lists").header("Authorization",token).contentType("application/json")
                .content("{\"name\":\"Viaje\",\"zone\":" + zone + "}")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.zone.postalCode").value("08204"));
        mvc.perform(patch("/api/lists/-710").header("Authorization",token).contentType("application/json")
                .content("{\"zone\":{\"postalCode\":\"99999\"}}")).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/lists/-710").header("Authorization",token).contentType("application/json")
                .content("{\"zone\":" + zone + "}")).andExpect(status().isOk());
        em.flush();
        em.clear();
        String path = "/api/catalog/search?store=both&listId=-710";
        mvc.perform(get(path).header("Authorization",outsider)).andExpect(status().isNotFound());
        mvc.perform(get(path).header("Authorization",other)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", org.hamcrest.Matchers.containsInAnyOrder(71001,71002)))
                .andExpect(jsonPath("$.lidlStore").value("Sabadell"));
        assertEquals(Map.of("mercadona",-713L,"lidl",-714L),service.warehouses(user,-710L));
        mvc.perform(get("/api/catalog/products/71000?listId=-710").header("Authorization",token))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/catalog/products/71002?listId=-710").header("Authorization",token))
                .andExpect(status().isOk());
        mvc.perform(get("/api/catalog/search").header("Authorization",token))
                .andExpect(jsonPath("$.items[0].id").value(71000));
        mvc.perform(get("/api/me").header("Authorization",token)).andExpect(jsonPath("$.postalCode").value("16002"));
        mvc.perform(patch("/api/lists/-710").header("Authorization",token).contentType("application/json")
                .content("{\"zone\":{\"postalCode\":\"\"}}")).andExpect(status().isBadRequest());
        assertEquals(Map.of("mercadona",-713L,"lidl",-714L),service.warehouses(user,-710L));
    }

    @Test void migrationBackfillsExistingListsFromCreatorProfile() throws Exception {
        var config = Flyway.configure().dataSource(dataSource).schemas("list_zone_backfill_test").cleanDisabled(false);
        var previous = config.target("18").load();
        try {
            previous.migrate();
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                statement.execute("""
                        insert into list_zone_backfill_test.users(id,email,role,postal_code,lidl_store_code,mercadona_store_code)
                        values (1,'zone-a@example.test','USER','08204','ES0243','n6760370750'),
                               (2,'zone-b@example.test','USER',null,null,null)
                        """);
                statement.execute("""
                        insert into list_zone_backfill_test.shopping_lists(id,name,created_by,created_at)
                        values (1,'Casa',1,now()), (2,'Sin postal',2,now())
                        """);
            }
            config.target("19").load().migrate();
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                try (var rows = statement.executeQuery(
                        "select id, postal_code, lidl_store_code, mercadona_store_code from list_zone_backfill_test.shopping_lists order by id")) {
                    assertTrue(rows.next());
                    assertEquals("08204", rows.getString("postal_code"));
                    assertEquals("ES0243", rows.getString("lidl_store_code"));
                    assertEquals("n6760370750", rows.getString("mercadona_store_code"));
                    assertTrue(rows.next());
                    assertNull(rows.getString("postal_code"));
                    assertFalse(rows.next());
                }
            }
        } finally {
            previous.clean();
        }
    }

    @Test void newListsAlwaysStoreAZone() throws Exception {
        var token = bearer(user.getEmail());
        mvc.perform(post("/api/lists").header("Authorization",token).contentType("application/json")
                .content("{\"name\":\"Viaje\",\"zone\":{\"postalCode\":\"08204\"}}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.zone.postalCode").value("08204"));
        mvc.perform(post("/api/lists").header("Authorization",token).contentType("application/json")
                .content("{\"name\":\"Casa\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.zone.postalCode").value("16002"));
        var withoutPostal = users.findById(-711L).orElseThrow();
        withoutPostal.setPostalCode(null);
        em.flush();
        mvc.perform(post("/api/lists").header("Authorization", bearer("cmp2@example.test")).contentType("application/json")
                .content("{\"name\":\"Sin código\"}")).andExpect(status().isBadRequest());
    }

    @Test void independentMercadonaChoice() throws Exception {
        user.setPostalCode("08204");
        user.setLidlStoreCode("ES0243");
        db.update("insert into postal_code_warehouses(store,postal_code,warehouse_id,resolved_at) values('mercadona','08204',-710,now())");
        db.update("insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at) values(-713,'mercadona','other','OK',now())");
        db.update("insert into postal_code_warehouses(store,postal_code,warehouse_id,resolved_at) values('mercadona','08205',-713,now())");
        db.update("update products set warehouse_id=-713 where id=71002");
        var token = bearer(user.getEmail());
        mvc.perform(get("/api/catalog/branches?store=mercadona").header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.automatic").value("n3181147323"))
                .andExpect(jsonPath("$.branches[0].distanceKm").isNumber());
        mvc.perform(patch("/api/me").header("Authorization",token).contentType("application/json")
                .content("{\"mercadonaStoreCode\":\"n0\"}")).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/me").header("Authorization",token).contentType("application/json")
                .content("{\"mercadonaStoreCode\":\"n6760370750\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.postalCode").value("08204")).andExpect(jsonPath("$.lidlStoreCode").value("ES0243"));
        em.flush();
        em.clear();
        mvc.perform(get("/api/catalog/search?store=mercadona").header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(71002));
        assertNull(users.findById(-711L).orElseThrow().getMercadonaStoreCode());
        mvc.perform(patch("/api/me").header("Authorization",token).contentType("application/json")
                .content("{\"mercadonaStoreCode\":\"\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/catalog/search?store=mercadona").header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(71000));
    }

    @Test void independentLidlChoice() throws Exception {
        var branch = new LidlStores.Store("ES0243", "Can Feu", "08205");
        when(stores.directory()).thenReturn(List.of(branch));
        when(stores.selected("ES0243", "08204")).thenReturn(branch);
        when(stores.forPostalCode("08205")).thenReturn(branch);
        when(stores.forPostalCode("08204")).thenReturn(new LidlStores.Store("ES0573","Cuenca","16002"));
        user.setPostalCode("08205");
        mvc.perform(get("/api/catalog/branches?store=lidl").header("Authorization",bearer(user.getEmail())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.automatic").value("ES0243"))
                .andExpect(jsonPath("$.branches[0].name").value("Can Feu"));
        user.setPostalCode("08204");
        db.update("insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at) values(-712,'lidl','ES0243','OK',now())");
        db.update("insert into postal_code_warehouses(store,postal_code,warehouse_id,resolved_at) values('mercadona','08204',-710,now())");
        db.update("update products set warehouse_id=-712 where id=71001");
        db.update("update products set name='Arroz vaporizado Campo Largo',search_name='arroz vaporizado campo largo' where id=71001");
        db.update("update products set name='Arroz vaporizado Hacendado',search_name='arroz vaporizado hacendado' where id=71000");
        var token = bearer(user.getEmail());
        mvc.perform(get("/api/catalog/lidl-stores").header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].code").value("ES0243"));
        mvc.perform(patch("/api/me").header("Authorization",token).contentType("application/json")
                .content("{\"lidlStoreCode\":\"ES9999\"}")).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/me").header("Authorization",token).contentType("application/json")
                .content("{\"lidlStoreCode\":\"ES0243\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.postalCode").value("08204"));
        em.flush();
        em.clear();
        mvc.perform(get("/api/catalog/search?store=lidl").header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lidlStore").value("Can Feu"))
                .andExpect(jsonPath("$.items[0].id").value(71001));
        mvc.perform(get("/api/catalog/search").param("store","both").param("q","arroz vaporizado")
                .header("Authorization",token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", org.hamcrest.Matchers.hasItems(71000, 71001)));
        assertNull(users.findById(-711L).orElseThrow().getLidlStoreCode());
        mvc.perform(patch("/api/me").header("Authorization",token).contentType("application/json")
                .content("{\"lidlStoreCode\":\"\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lidlStoreCode").doesNotExist());
    }

    @Test void httpContractAndMembership() throws Exception {
        String path = "/api/lists/-710/comparison";
        var token = bearer(user.getEmail());
        mvc.perform(get(path).header("Authorization", bearer("cmp3@example.test"))).andExpect(status().isNotFound());
        mvc.perform(get(path).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.compared").value(1)).andExpect(jsonPath("$.lidlCents").value(240));
        mvc.perform(post(path + "/preview").header("Authorization", token).contentType("application/json")
                .content("{\"policy\":\"standard\",\"choices\":{\"71000\":71003}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lidlCents").value(320));
        assertEquals(240, report().lidlCents());
    }

    private Report report() { return service.compare(user, -710L, warehouses, options); }
    private Result apply(Report r, Action action) {
        return service.apply(user, -710L, warehouses, new Apply(options, UUID.fromString(r.revision()), action, Set.of(71000L)));
    }

    @Test void comparesCommonSubsetAndCopiesWithParticipants() {
        var r = report();
        assertEquals(2, r.lines().size());
        assertEquals(1, r.compared());
        assertEquals(300, r.mercadonaCents());
        assertEquals(240, r.lidlCents());
        assertEquals(240, r.optimizedCents());
        var copy = apply(r, Action.optimized);
        assertEquals(2, copy.count());
        em.flush();
        assertEquals(2, db.queryForObject("select count(*) from list_members where list_id=?", Integer.class, copy.listId()));
        assertEquals(2, db.queryForObject("""
                select count(*) from item_participants p join items i on p.item_id=i.id
                where i.list_id=? and product_id=71001 and quantity=4 and recurrence_every=2 and recurrence_unit='week'
                """, Integer.class, copy.listId()));
        assertEquals(1, apply(report(), Action.lidl).count());
        assertEquals(71000, db.queryForObject("select product_id from items where id=71000",Integer.class));
    }

    @Test void memberPreferencesArePrivateAndOverrideReviewedPairs() {
        assertThrows(ResourceNotFoundException.class, () -> service.compare(users.findById(-712L).orElseThrow(), -710L, warehouses, options));
        db.update("insert into reviewed_equivalences values(71000,-711,71003)");
        assertEquals(320, report().lidlCents());
        service.remember(user,-710L,warehouses,new Preference(71000L,71000L,71001L));
        assertEquals(240, report().lidlCents());
        service.remember(user,-710L,warehouses,new Preference(71000L,71000L,0L));
        assertEquals(0, report().compared());
        assertEquals(320, service.compare(users.findById(-711L).orElseThrow(), -710L, warehouses, options).lidlCents());
        service.remember(user,-710L,warehouses,new Preference(71000L,71000L,null));
        assertEquals(320, report().lidlCents());
    }

    @Test void provisionalMarginPreservesOriginalAndSourcePauseInvalidatesConfirmation() {
        db.update("update products set unit_price_cents=74 where id=71001");
        new CatalogScheduler(null, warehouseRepository, db).priceHealth();
        var close = report();
        assertEquals(300, close.optimizedCents());
        assertTrue(close.lines().stream().anyMatch(Line::withinMargin));
        assertTrue(close.rankedStores().isEmpty());
        db.update("insert into paused_price_sources values('lidl')");
        var paused = report();
        assertEquals(0, paused.compared());
        assertEquals(1, paused.totals().get("lidl").count());
        assertThrows(BadRequestException.class, () -> apply(close, Action.replace));
    }

    @Test void fallbackBranchAndNationalSourcesNeverDetermineSavings() {
        when(stores.selected(null, "16002")).thenReturn(new LidlStores.Store("ES0573","Cuenca","16003"));
        assertEquals("reference", report().advisoryStores().get("lidl"));
        assertEquals(0, report().compared());
    }

    @Test void changingPriceOrExpiryInvalidatesPreview() {
        var r = report();
        db.update("update products set unit_price_cents=75 where id=71001");
        assertThrows(BadRequestException.class, () -> apply(r, Action.replace));
        db.update("update products set valid_until=now() - interval '1 minute' where id=71001");
        assertEquals(0, report().compared());
    }

    @Test void replaceKeepsRecurrenceAndAllowsReverseComparison() {
        assertEquals(1, apply(report(), Action.replace).count());
        em.flush();
        em.clear();
        assertEquals("both",db.queryForObject("select default_store from shopping_lists where id=-710",String.class));
        assertEquals(4,db.queryForObject("select quantity from items where id=71000 and recurrence_every=2",Integer.class));
        assertEquals(240, report().originalCents());
        assertEquals(300, report().mercadonaCents());
    }

    @Autowired CatalogWriter writer;
    @Autowired com.mercacount.repositories.WarehouseRepository warehouseRepository;

    @Test void activePricesAreGroupedAndExpiredOriginsCannotGenerateSavings() {
        var sync = org.mockito.Mockito.mock(CatalogSyncService.class);
        var catalog = org.mockito.Mockito.mock(CatalogService.class);
        var job = new ActivePriceRefresh(db, warehouseRepository, sync, catalog, null, writer);
        db.update("update products set valid_until=now() where warehouse_id=-710");
        assertEquals(0, report().compared());
        job.refresh();
        job.refresh();
        org.mockito.Mockito.verify(sync).requestSync(-710L);
        var started = java.time.Instant.now().plusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var fresh = new com.mercacount.catalog.ProductData("a","Arroz largo Hacendado","1 kg",null,170,null,null,null);
        writer.publish(-710L, List.of(fresh), started);
        writer.upsertBatch(-710L, List.of(new com.mercacount.catalog.ProductData("a","Old",null,null,120,null,null,null)),
                started.minusSeconds(1));
        em.flush();
        assertEquals(170, db.queryForObject("select unit_price_cents from products where id=71000", Integer.class));
        assertEquals(started.plusSeconds(172800), db.queryForObject("select valid_until from products where id=71000",
                java.sql.Timestamp.class).toInstant());
    }

    @Test void refreshesDiaWithoutRequestingAFullCatalog() {
        db.update("insert into warehouses(id,store,code,last_sync_status) values(-718,'dia','08204','PARTIAL')");
        db.update("update products set warehouse_id=-718, name='Leche entera Dia',valid_until=now()+interval '3 hours' where id=71000");
        var sync = org.mockito.Mockito.mock(CatalogSyncService.class);
        var catalog = org.mockito.Mockito.mock(CatalogService.class);
        var job = new ActivePriceRefresh(db, warehouseRepository, sync, catalog, null, writer);
        job.refresh();
        job.refresh();
        org.mockito.Mockito.verify(catalog).refreshDiaPrices(
                org.mockito.ArgumentMatchers.argThat(w -> "08204".equals(w.getCode())),
                org.mockito.ArgumentMatchers.startsWith("leche"));
        org.mockito.Mockito.verify(sync, org.mockito.Mockito.never()).requestSync(-718L);
    }
}
