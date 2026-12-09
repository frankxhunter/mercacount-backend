package com.mercacount.services;

import com.mercacount.exceptions.BadRequestException;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

final class Recurrences {
    private Recurrences() {
    }

    static Instant next(Instant from, int every, String unit) {
        ZonedDateTime base = from.atZone(ZoneOffset.UTC);
        ZonedDateTime next = switch (unit) {
            case "day" -> base.plusDays(every);
            case "week" -> base.plusWeeks(every);
            case "month" -> base.plusMonths(every);
            case "year" -> base.plusYears(every);
            default -> throw new BadRequestException("Invalid recurrence unit");
        };
        return next.toInstant();
    }
}
