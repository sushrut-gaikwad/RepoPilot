package dev.repopilot.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Reciprocal Rank Fusion: {@code score(d) = sum over rankings of 1 / (k + rank(d))}, rank starting at 1.
 * Needs only ranks, so vector distances and ts_rank scores never have to be put on one scale.
 */
public final class ReciprocalRankFusion {

    public static final int DEFAULT_K = 60;

    public record Scored<T>(T item, double score) {
    }

    private ReciprocalRankFusion() {
    }

    /**
     * Fuses rankings (best first). Items are identified by {@code key}; the first occurrence's object
     * is kept. Ties keep first-seen order, so results are deterministic.
     */
    public static <T, K> List<Scored<T>> fuse(List<List<T>> rankings, Function<T, K> key, int k) {
        Map<K, T> items = new LinkedHashMap<>();
        Map<K, Double> scores = new LinkedHashMap<>();
        for (List<T> ranking : rankings) {
            for (int i = 0; i < ranking.size(); i++) {
                T item = ranking.get(i);
                K id = key.apply(item);
                items.putIfAbsent(id, item);
                scores.merge(id, 1.0 / (k + i + 1), Double::sum);
            }
        }
        List<Scored<T>> out = new ArrayList<>(items.size());
        items.forEach((id, item) -> out.add(new Scored<>(item, scores.get(id))));
        out.sort(Comparator.comparingDouble((Scored<T> s) -> s.score()).reversed()); // stable sort
        return out;
    }
}
