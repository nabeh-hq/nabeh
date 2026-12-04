package io.github.nabehhq.nabeh.report.storage;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.nabehhq.nabeh.api.NabehException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalReportStorageTest {

    @TempDir
    Path tempDir;

    @Test
    void commitMovesPartToFinalObject() throws Exception {
        LocalReportStorage storage = new LocalReportStorage(tempDir.toString());
        ReportSink sink = storage.openSink("abc/report.csv", "text/csv", 1024);

        try (OutputStream out = sink.out()) {
            out.write("hello".getBytes(StandardCharsets.UTF_8));
        }
        assertThat(sink.bytesWritten()).isEqualTo(5);
        assertThat(Files.exists(tempDir.resolve("abc/report.csv"))).isFalse();
        sink.commit();

        assertThat(Files.readString(tempDir.resolve("abc/report.csv"))).isEqualTo("hello");
        assertThat(storage.openStream("abc/report.csv")).hasContent("hello");
        assertThat(Files.exists(tempDir.resolve("abc/report.csv.part"))).isFalse();

        storage.delete("abc/report.csv");
        assertThat(Files.exists(tempDir.resolve("abc/report.csv"))).isFalse();
        // Deleting a missing object is not an error.
        storage.delete("abc/report.csv");
    }

    @Test
    void abortLeavesNoObject() throws Exception {
        LocalReportStorage storage = new LocalReportStorage(tempDir.toString());
        ReportSink sink = storage.openSink("abc/report.csv", "text/csv", 1024);
        sink.out().write("partial".getBytes(StandardCharsets.UTF_8));
        sink.close();

        assertThat(Files.exists(tempDir.resolve("abc/report.csv"))).isFalse();
        assertThat(Files.exists(tempDir.resolve("abc/report.csv.part"))).isFalse();
    }

    @Test
    void byteCapAbortsBeforeCrossingTheLimit() throws Exception {
        LocalReportStorage storage = new LocalReportStorage(tempDir.toString());
        ReportSink sink = storage.openSink("abc/report.csv", "text/csv", 5);

        assertThatThrownBy(() -> sink.out().write("123456".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(NabehException.class).hasMessageContaining("byte cap")
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("BYTE_LIMIT_EXCEEDED"));
        sink.close();

        assertThat(Files.exists(tempDir.resolve("abc/report.csv"))).isFalse();
        assertThat(Files.exists(tempDir.resolve("abc/report.csv.part"))).isFalse();
    }

    @Test
    void rejectsTraversalAndInvalidKeys() {
        LocalReportStorage storage = new LocalReportStorage(tempDir.toString());

        assertThatThrownBy(() -> storage.openSink("../escape.csv", "text/csv", 1024))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> storage.openSink("/absolute.csv", "text/csv", 1024))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> storage.openSink("a\\b.csv", "text/csv", 1024)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> storage.openSink("abc/report.txt", "text/plain", 1024))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> storage.openSink("abc/report", "text/csv", 1024))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void cleanupOrphansRemovesOnlyPartFiles() throws Exception {
        LocalReportStorage storage = new LocalReportStorage(tempDir.toString());
        storage.verifyWritable();
        Files.createDirectories(tempDir.resolve("abc"));
        Files.writeString(tempDir.resolve("abc/old.csv.part"), "x");
        Files.writeString(tempDir.resolve("abc/keep.csv"), "keep");

        storage.cleanupOrphans();

        assertThat(Files.exists(tempDir.resolve("abc/old.csv.part"))).isFalse();
        assertThat(Files.readString(tempDir.resolve("abc/keep.csv"))).isEqualTo("keep");
    }
}
