package com.mercacount.oauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.mercacount.dto.ItemDtos.*;
import com.mercacount.models.Item;
import com.mercacount.models.User;
import com.mercacount.repositories.UserRepository;
import com.mercacount.services.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;

import java.time.Instant;
import java.util.*;

import static com.mercacount.oauth.ListPlan.*;

@Service
@RequiredArgsConstructor
public class ListProposals {
    private static final Set<String> DIRECT_OPERATIONS = Set.of("add", "ensure", "remove");

    private final McpAuthorizationStore grants;
    private final RegisteredClientRepository clients;
    private final McpOAuthConfig options;
    private final UserRepository users;
    private final ShoppingListService lists;
    private final ListPlan planner;
    private final ItemService items;
    private final ListEvents events;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    static class Failure extends RuntimeException {
        final int status;
        Failure(int status) { this.status = status; }
    }

    record Result(String proposalId, String status,
                  @JsonInclude(JsonInclude.Include.NON_NULL) String reviewUrl,
                  String expiresAt, String clientName,
                  long listId, String listName, List<Line> changes, List<Line> covered, List<String> skipped,
                  long additionalCents, boolean partialEstimate) {}
    record Row(String id, String grant, String request, String preview, long expiry, String status) {}

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new Failure(500); }
    }

    private <T> T decode(String value, Class<T> type) {
        try { return json.readValue(value, type); }
        catch (JsonProcessingException e) { throw new Failure(500); }
    }

    private OAuth2Authorization authorize(String id, long owner) {
        if (!options.listWrite || db.queryForList("select id from mcp_grant where id=? and owner_id=? for update",
                String.class, id, owner).isEmpty()) throw new Failure(403);
        var grant = grants.findById(id);
        if (grant == null || grant.getAccessToken() == null || !grant.getAccessToken().isActive()) throw new Failure(403);
        OAuth2AuthorizationRequest req = grant.getAttribute(OAuth2AuthorizationRequest.class.getName());
        var scopes = Set.of("lists:read", "lists:write");
        if (!McpOAuthConfig.RESOURCE.equals(req.getAdditionalParameters().get("resource"))
                || !grant.getAuthorizedScopes().containsAll(scopes)
                || !grant.getAccessToken().getToken().getScopes().containsAll(scopes)) throw new Failure(403);
        return grant;
    }

    private OAuth2Authorization bearer(String token) {
        var found = grants.findByToken(token, OAuth2TokenType.ACCESS_TOKEN);
        if (found == null) throw new Failure(401);
        var grant = authorize(found.getId(), Long.parseLong(found.getPrincipalName()));
        if (!grant.getAccessToken().getToken().getTokenValue().equals(token)) throw new Failure(401);
        return grant;
    }

    private Optional<Row> lookup(String where, Object... args) {
        return db.query("select id,grant_id,request_data,preview,expires_at,status from mcp_list_proposal where " + where,
                (r,i) -> new Row(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5),r.getString(6)),
                args).stream().findFirst();
    }

    private Result result(Row row, OAuth2Authorization grant, String status) {
        var p = decode(row.preview, Preview.class);
        if ("pending".equals(status) && row.expiry <= McpAuthorizationStore.now()) status = "expired";
        String link = "pending".equals(status) ? McpOAuthConfig.WEB + "/profile/integrations/mcp/list-proposals/" + row.id : null;
        return new Result(row.id, status, link, Instant.ofEpochSecond(row.expiry).toString(),
                clients.findById(grant.getRegisteredClientId()).getClientName(), decode(row.request, Request.class).listId(),
                p.listName(), p.changes(), p.covered(), p.skipped(), p.additionalCents(), p.partialEstimate());
    }

    @Transactional
    public Result prepare(String token, Request request) {
        var grant = bearer(token);
        long owner = Long.parseLong(grant.getPrincipalName());
        var user = users.findById(owner).orElseThrow(() -> new Failure(403));
        String input = encode(request);
        lists.requireMembership(request.listId(), user);
        var previous = lookup("grant_id=? and owner_id=? and operation_id=?", grant.getId(), owner, request.operationId());
        if (previous.isPresent()) {
            var row = previous.get();
            if (!row.request.equals(input)) throw new Failure(409);
            return result(row, grant, row.status);
        }
        var preview = planner.calculate(user, request);
        long expiry = Math.min(McpAuthorizationStore.now() + 300, grant.getAccessToken().getToken().getExpiresAt().getEpochSecond());
        String status;
        if (preview.changes().isEmpty()) {
            status = "covered";
        } else if (request.changes().stream().allMatch(change -> DIRECT_OPERATIONS.contains(change.op()))) {
            apply(user, request.listId(), preview);
            status = "applied";
        } else {
            // Si alguna operación necesita revisión, se espera para aplicar el lote completo.
            status = "pending";
        }
        var row = new Row(UUID.randomUUID().toString(), grant.getId(), input, encode(preview), expiry, status);
        db.update("""
                insert into mcp_list_proposal(id,owner_id,grant_id,list_id,operation_id,request_data,preview,expires_at,status)
                values(?,?,?,?,?,?,?,?,?)
                """, row.id, owner, row.grant, request.listId(), request.operationId(), input, row.preview, expiry, row.status);
        return result(row, grant, row.status);
    }

    @Transactional
    public Result status(String token, String id) {
        var grant = bearer(token);
        var row = lookup("id=? and grant_id=?", id, grant.getId()).orElseThrow(() -> new Failure(404));
        var user = users.findById(Long.parseLong(grant.getPrincipalName())).orElseThrow(() -> new Failure(403));
        lists.requireMembership(decode(row.request, Request.class).listId(), user);
        return result(row, grant, row.status);
    }

    @Transactional
    public Result review(User user, String id, Boolean approve) {
        var initial = lookup("id=? and owner_id=?", id, user.getId()).orElseThrow(() -> new Failure(404));
        var grant = authorize(initial.grant, user.getId());
        var row = lookup("id=? and owner_id=? for update", id, user.getId()).orElseThrow(() -> new Failure(404));
        lists.requireMembership(decode(row.request, Request.class).listId(), user);
        var current = result(row, grant, row.status);
        if (approve == null || !current.status.equals("pending")) return current;
        String status = "cancelled";
        if (approve) {
            var request = decode(row.request, Request.class);
            Preview fresh = null;
            try {
                fresh = planner.calculate(user, request);
            } catch (Failure e) {
                if (e.status != 409 && e.status != 422 && e.status != 400) throw e;
            } catch (com.mercacount.exceptions.ResourceNotFoundException ignored) {
                // Un producto que desaparece también invalida el lote completo.
            }
            if (row.expiry <= McpAuthorizationStore.now()) status = "expired";
            else if (fresh == null || !fresh.equals(decode(row.preview, Preview.class))) status = "conflict";
            else {
                apply(user, request.listId(), fresh);
                status = "applied";
            }
        }
        db.update("update mcp_list_proposal set status=? where id=?", status, id);
        return result(row, grant, status);
    }

    private void apply(User user, long list, Preview preview) {
        for (var line : preview.changes()) {
            if (line.itemId() == null)
                items.create(list, user, new CreateItemRequest(line.productId(), line.quantity(), Item.KIND_ONCE, null, line.participantIds()));
            else if (line.op().equals("remove")) items.remove(list, user, line.itemId());
            else items.update(list, user, line.itemId(), new UpdateItemRequest(line.quantity(), null, null, null));
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { events.itemsChanged(list); }
        });
    }

    public void forgetParticipant(long userId) {
        var previews = db.query("""
                select id, preview from mcp_list_proposal
                where owner_id <> ? and jsonb_path_exists(
                    cast(preview as jsonb), '$.*[*].participantIds[*] ? (@ == $account)',
                    jsonb_build_object('account', cast(? as bigint))
                ) order by id for update
                """, (rs, i) -> Map.entry(rs.getString("id"), rs.getString("preview")), userId, userId);
        for (var entry : previews) {
            JsonNode preview = decode(entry.getValue(), JsonNode.class);
            for (String section : List.of("changes", "covered")) {
                for (JsonNode line : preview.path(section)) {
                    if (!(line.path("participants") instanceof ArrayNode names)) continue;
                    var ids = line.path("participantIds");
                    for (int i = 0; i < Math.min(ids.size(), names.size()); i++) {
                        if (ids.get(i).asLong() == userId) names.set(i, TextNode.valueOf("Antiguo miembro"));
                    }
                }
            }
            db.update("""
                    update mcp_list_proposal set preview = ?,
                    status = case when status = 'pending' then 'cancelled' else status end where id = ?
                    """, encode(preview), entry.getKey());
        }
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000)
    public void cleanup() {
        db.update("delete from mcp_list_proposal where expires_at<?", McpAuthorizationStore.now()-86400);
    }
}
