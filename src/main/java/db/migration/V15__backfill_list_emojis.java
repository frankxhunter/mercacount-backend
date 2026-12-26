package db.migration;

import com.mercacount.services.ListEmoji;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class V15__backfill_list_emojis extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        Map<Long, Set<String>> usedByUser = new HashMap<>();
        List<PendingList> pending = new ArrayList<>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     select l.id, l.name, l.emoji, array(
                         select m.user_id from list_members m where m.list_id = l.id
                         union select l.created_by
                     ) as participants
                     from shopping_lists l
                     order by l.created_at, l.id
                     """)) {
            while (rows.next()) {
                var participants = (Long[]) rows.getArray("participants").getArray();
                var emoji = rows.getString("emoji");
                if (emoji == null) {
                    pending.add(new PendingList(rows.getLong("id"), rows.getString("name"), participants));
                } else {
                    recordEmoji(usedByUser, participants, emoji);
                }
            }
        }

        try (var update = connection.prepareStatement("update shopping_lists set emoji = ? where id = ? and emoji is null")) {
            for (var list : pending) {
                Set<String> used = new HashSet<>();
                for (long participant : list.participants()) {
                    used.addAll(usedByUser.getOrDefault(participant, Set.of()));
                }
                var emoji = ListEmoji.suggest(list.name(), used);
                if (emoji == null) continue;
                update.setString(1, emoji);
                update.setLong(2, list.id());
                update.addBatch();
                recordEmoji(usedByUser, list.participants(), emoji);
            }
            update.executeBatch();
        }
    }

    private static void recordEmoji(Map<Long, Set<String>> usedByUser, Long[] participants, String emoji) {
        for (long participant : participants) {
            usedByUser.computeIfAbsent(participant, id -> new HashSet<>()).add(emoji);
        }
    }

    private record PendingList(long id, String name, Long[] participants) {}
}
