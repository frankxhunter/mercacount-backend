package com.mercacount.dto;

import com.mercacount.models.ListMember;
import com.mercacount.models.ShoppingList;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public final class ListDtos {
    private ListDtos() {
    }

    public record CreateListRequest(
            @NotBlank(message = "The name is required")
            @Size(max = 60, message = "Name must have at most 60 characters")
            String name,
            @Size(max = 30, message = "Store must have at most 30 characters")
            String defaultStore) {
    }

    public record UpdateListRequest(
            @Size(min = 1, max = 60, message = "Name must have between 1 and 60 characters")
            String name,
            @Size(min = 1, max = 30, message = "Store must have between 1 and 30 characters")
            String defaultStore) {
    }

    public record ListResponse(Long id, String name, String defaultStore, Long createdBy,
                               Instant createdAt, long memberCount) {
        public static ListResponse from(ShoppingList list, long memberCount) {
            return new ListResponse(list.getId(), list.getName(), list.getDefaultStore(),
                    list.getCreatedBy().getId(), list.getCreatedAt(), memberCount);
        }
    }

    public record MemberResponse(Long userId, String email, String displayName, Instant joinedAt) {
        public static MemberResponse from(ListMember m) {
            return new MemberResponse(m.getUser().getId(), m.getUser().getEmail(),
                    m.getUser().getDisplayName(), m.getJoinedAt());
        }
    }
}
