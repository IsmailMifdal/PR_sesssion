package io.prsentinel.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.prsentinel.review.RepoConfig.Blocking;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class CheckDecisionTest {

    /** Écartée, donc jamais triée, puis rétablie : on ne sait pas si elle est grave, l'outil seul ne suffit pas. */
    @Test
    void anAlertRestoredWithoutAVerdictBlocksWhateverTheToolSays() {
        var minor = new CheckDecision.Alert("MEDIUM", null, null, false);
        var restored = new CheckDecision.Alert("MEDIUM", null, null, true);
        assertThat(CheckDecision.evaluate(List.of(minor), 0, 0, Blocking.CRITIQUE, Lang.FR).success()).isTrue();
        assertThat(CheckDecision.evaluate(List.of(restored), 0, 0, Blocking.CRITIQUE, Lang.FR).blocking()).isTrue();
    }

    @Test
    void retriesSlowDownButNeverBeyondAnHour() {
        assertThat(CheckSettler.delay(1)).isEqualTo(Duration.ofSeconds(10));
        assertThat(CheckSettler.delay(4)).isEqualTo(Duration.ofSeconds(80));
        assertThat(CheckSettler.delay(CheckSettler.MAX_ATTEMPTS)).isEqualTo(Duration.ofHours(1));
    }
}
