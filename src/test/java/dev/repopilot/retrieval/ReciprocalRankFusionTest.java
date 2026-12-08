package dev.repopilot.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

class ReciprocalRankFusionTest {

    private static List<ReciprocalRankFusion.Scored<String>> fuse(List<List<String>> rankings) {
        return ReciprocalRankFusion.fuse(rankings, Function.identity(), 60);
    }

    @Test
    void scoresAreSumOfReciprocalRanks() {
        var fused = fuse(List.of(List.of("a", "b", "c"), List.of("b", "d")));

        assertThat(fused).extracting(ReciprocalRankFusion.Scored::item).containsExactly("b", "a", "d", "c");
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-12)); // b: rank 2 + rank 1
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 61, within(1e-12));            // a: rank 1
        assertThat(fused.get(2).score()).isCloseTo(1.0 / 62, within(1e-12));            // d: rank 2
        assertThat(fused.get(3).score()).isCloseTo(1.0 / 63, within(1e-12));            // c: rank 3
    }

    @Test
    void itemInBothListsBeatsTopOfOneList() {
        // "x" is 5th in both lists; "top" is 1st in only one: 2/65 > 1/61
        var fused = fuse(List.of(List.of("top", "p", "q", "r", "x"), List.of("s", "t", "u", "v", "x")));

        assertThat(fused.getFirst().item()).isEqualTo("x");
    }

    @Test
    void tiesKeepFirstSeenOrder() {
        var fused = fuse(List.of(List.of("a"), List.of("b")));

        assertThat(fused).extracting(ReciprocalRankFusion.Scored::item).containsExactly("a", "b");
        assertThat(fused.get(0).score()).isEqualTo(fused.get(1).score());
    }

    @Test
    void emptyAndSingleRankings() {
        assertThat(fuse(List.of(List.of(), List.of()))).isEmpty();
        assertThat(fuse(List.of(List.of("a", "b"), List.of())))
                .extracting(ReciprocalRankFusion.Scored::item).containsExactly("a", "b");
    }

    @Test
    void smallerKWeightsTopRanksMore() {
        var rankings = List.of(List.of("top", "p", "q", "r", "x"), List.of("s", "t", "u", "v", "x"));
        // with k=1: top = 1/2 = 0.5, x = 2/6 = 0.333 -> top wins
        var fused = ReciprocalRankFusion.fuse(rankings, Function.identity(), 1);

        assertThat(fused.getFirst().item()).isEqualTo("top");
    }

    @Test
    void identifiesItemsByKey() {
        record Doc(long id, String label) {
        }
        var fused = ReciprocalRankFusion.fuse(
                List.of(List.of(new Doc(1, "vector")), List.of(new Doc(1, "keyword"))), Doc::id, 60);

        assertThat(fused).singleElement().satisfies(s -> assertThat(s.item().label()).isEqualTo("vector"));
    }
}
