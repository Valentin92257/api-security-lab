package lab.detector.engine;

import lab.detector.engine.ObjectPathResolver.ObjectReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ObjectPathResolverTest {
    @Test
    void replacesOnlyTheFinalSegmentAndIgnoresTheQuery() {
        assertThat(ObjectPathResolver.resolve("/v2/users/5/files/007?next=/files/8"))
                .isEqualTo(new ObjectReference("/v2/users/5/files/{id}", 7));
        assertThat(ObjectPathResolver.resolve("/9007199254740991"))
                .isEqualTo(new ObjectReference("/{id}", 9_007_199_254_740_991L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/files", "/files?id=1", "/files/2/", "/files/2/details", "/files/abc",
            "/files/000", "/files/-1", "/files/+1", "/files/9007199254740992", "/files/12345678901234567890"})
    void skipsPathsWithoutAValidObjectId(String path) {
        assertThat(ObjectPathResolver.resolve(path)).isNull();
    }
}
