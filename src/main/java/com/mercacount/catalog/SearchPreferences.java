package com.mercacount.catalog;

import java.util.Map;

/** Optional learned affinity by product id, loaded once per user/query. No collection by default. */
@FunctionalInterface
public interface SearchPreferences {
    Map<Long, Double> affinity(long userId, String normalizedQuery);
}
