package io.github.nabehhq.nabeh.core.continuation;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.InvalidCursorException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CursorTokenCodecTest {

    @Test
    void roundTripsV1TokenWithoutSqlOrSchemaLeakage() {
        String id = CursorTokenCodec.generateCursorId();
        String encoded = CursorTokenCodec.encode(id, 200, 50);

        assertThat(encoded).startsWith("v1.");
        assertThat(encoded).doesNotContainIgnoringCase("select").doesNotContain("|");

        CursorTokenCodec.DecodedCursor decoded = CursorTokenCodec.decode(encoded);
        assertThat(decoded.cursorId()).isEqualTo(id);
        assertThat(decoded.offset()).isEqualTo(200);
        assertThat(decoded.limit()).isEqualTo(50);
    }

    @Test
    void rejectsMalformedOrTamperedTokens() {
        assertThatThrownBy(() -> CursorTokenCodec.decode(null)).isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> CursorTokenCodec.decode("v2.abc")).isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> CursorTokenCodec.decode("v1.!!!")).isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> CursorTokenCodec.decode("v1.Y2lkfC0xfDUw")) // cid|-1|50
                .isInstanceOf(InvalidCursorException.class);
        assertThatThrownBy(() -> CursorTokenCodec.decode("v1.Y2lkfDB8MA")) // cid|0|0
                .isInstanceOf(InvalidCursorException.class);
    }

    @Test
    void scopeKeyIsolatesTenantsAndActorsDeterministically() {
        String s1 = CursorTokenCodec.scopeKey(new CallerScope("alice", "t1"));
        String s2 = CursorTokenCodec.scopeKey(new CallerScope("alice", "t1"));
        String s3 = CursorTokenCodec.scopeKey(new CallerScope("alice", "t2"));
        String s4 = CursorTokenCodec.scopeKey(new CallerScope("alice", null));

        assertThat(s1).hasSize(64).isEqualTo(s2);
        assertThat(s1).isNotEqualTo(s3).isNotEqualTo(s4);
    }
}
