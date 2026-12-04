package io.github.nabehhq.nabeh.report.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.github.nabehhq.nabeh.api.ReportByteLimitExceededException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class S3ReportStorageTest {

    private static final int MIN_PART_SIZE = 5_242_880;
    private static final String XLSX_CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private S3Client s3;
    private S3ReportStorage storage;

    @BeforeEach
    void setUp() {
        s3 = mock(S3Client.class);
        storage = new S3ReportStorage(s3, null, "my-bucket", "reports", false, null, Duration.ofHours(1));
    }

    @Test
    void rejectsNullKey() {
        assertThatThrownBy(() -> storage.openSink(null, "text/csv", 1024)).isInstanceOf(SecurityException.class)
                .hasMessageContaining("Invalid storage key");
    }

    @Test
    void rejectsKeyWithLeadingSlash() {
        assertThatThrownBy(() -> storage.openSink("/evil", "text/csv", 1024)).isInstanceOf(SecurityException.class)
                .hasMessageContaining("Invalid storage key");
    }

    @Test
    void rejectsKeyWithPathTraversal() {
        assertThatThrownBy(() -> storage.openSink("../evil", "text/csv", 1024)).isInstanceOf(SecurityException.class)
                .hasMessageContaining("Invalid storage key");
    }

    @Test
    void openSinkReturnsReportSink() throws IOException {
        ReportSink sink = storage.openSink("report-1.csv", "text/csv", 1024 * 1024);
        assertThat(sink).isNotNull();
        assertThat(sink.out()).isNotNull();
        assertThat(sink.bytesWritten()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void openStreamReturnsInputStream() throws IOException {
        ResponseInputStream<GetObjectResponse> mockStream = mock(ResponseInputStream.class);
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(mockStream);

        InputStream result = storage.openStream("report-1.csv");
        assertThat(result).isSameAs(mockStream);
        verify(s3).getObject(any(GetObjectRequest.class));
    }

    @Test
    void openStreamThrowsIOExceptionOnNoSuchKey() {
        when(s3.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Not found").build());

        assertThatThrownBy(() -> storage.openStream("missing.csv")).isInstanceOf(IOException.class)
                .hasMessageContaining("not found");
    }

    @Test
    void openStreamWrapsSdkExceptionInIOException() {
        when(s3.getObject(any(GetObjectRequest.class))).thenThrow(SdkClientException.create("network timeout"));

        assertThatThrownBy(() -> storage.openStream("report-1.csv")).isInstanceOf(IOException.class)
                .hasMessageContaining("Failed to read report object");
    }

    @Test
    void deleteCallsS3DeleteWithPrefixedKey() throws IOException {
        storage.delete("report-1.csv");

        ArgumentCaptor<DeleteObjectRequest> captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(captor.capture());
        assertThat(captor.getValue().bucket()).isEqualTo("my-bucket");
        assertThat(captor.getValue().key()).isEqualTo("reports/report-1.csv");
    }

    @Test
    void deleteWrapsSdkExceptionInIOException() {
        when(s3.deleteObject(any(DeleteObjectRequest.class))).thenThrow(SdkClientException.create("denied"));

        assertThatThrownBy(() -> storage.delete("report-1.csv")).isInstanceOf(IOException.class)
                .hasMessageContaining("Failed to delete report object");
    }

    @Test
    void supportsPresignedUrlsReturnsFalseWhenDisabledOrNoPresigner() {
        assertThat(storage.supportsPresignedUrls()).isFalse();

        S3Presigner presigner = mock(S3Presigner.class);
        S3ReportStorage disabledWithPresigner = new S3ReportStorage(s3, presigner, "my-bucket", "reports", false, null,
                Duration.ofHours(1));
        assertThat(disabledWithPresigner.supportsPresignedUrls()).isFalse();
        assertThat(disabledWithPresigner.presignedGetUrl("report-1.csv", Duration.ofHours(1), "report.csv")).isEmpty();
    }

    @Test
    void presignedGetUrlReturnsEmptyWhenNoPresigner() {
        Optional<String> url = storage.presignedGetUrl("report-1.csv", Duration.ofHours(1), "report.csv");
        assertThat(url).isEmpty();
    }

    @Test
    void presignedGetUrlBuildsSanitizedRequestForCsvAndXlsx() throws Exception {
        S3Presigner presigner = mock(S3Presigner.class);
        PresignedGetObjectRequest presignedCsv = mock(PresignedGetObjectRequest.class);
        when(presignedCsv.url()).thenReturn(URI.create("https://s3.example.com/reports/r1.csv?sig=1").toURL());
        PresignedGetObjectRequest presignedXlsx = mock(PresignedGetObjectRequest.class);
        when(presignedXlsx.url()).thenReturn(URI.create("https://s3.example.com/reports/r2.xlsx?sig=2").toURL());
        when(presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presignedCsv, presignedXlsx);

        S3ReportStorage presignedStorage = new S3ReportStorage(s3, presigner, "my-bucket", "reports", true, null,
                Duration.ofHours(1));
        assertThat(presignedStorage.supportsPresignedUrls()).isTrue();

        Optional<String> csvUrl = presignedStorage.presignedGetUrl("r1.csv", Duration.ofMinutes(15),
                "my report/2026?.csv");
        Optional<String> xlsxUrl = presignedStorage.presignedGetUrl("r2.xlsx", Duration.ofMinutes(30), null);

        assertThat(csvUrl).contains("https://s3.example.com/reports/r1.csv?sig=1");
        assertThat(xlsxUrl).contains("https://s3.example.com/reports/r2.xlsx?sig=2");

        ArgumentCaptor<GetObjectPresignRequest> captor = ArgumentCaptor.forClass(GetObjectPresignRequest.class);
        verify(presigner, times(2)).presignGetObject(captor.capture());

        List<GetObjectPresignRequest> requests = captor.getAllValues();
        GetObjectPresignRequest csvReq = requests.get(0);
        assertThat(csvReq.signatureDuration()).isEqualTo(Duration.ofMinutes(15));
        assertThat(csvReq.getObjectRequest().bucket()).isEqualTo("my-bucket");
        assertThat(csvReq.getObjectRequest().key()).isEqualTo("reports/r1.csv");
        assertThat(csvReq.getObjectRequest().responseContentType()).isEqualTo("text/csv; charset=utf-8");
        assertThat(csvReq.getObjectRequest().responseContentDisposition())
                .isEqualTo("attachment; filename=\"my_report_2026_.csv\"");

        GetObjectPresignRequest xlsxReq = requests.get(1);
        assertThat(xlsxReq.signatureDuration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(xlsxReq.getObjectRequest().key()).isEqualTo("reports/r2.xlsx");
        assertThat(xlsxReq.getObjectRequest().responseContentType()).isEqualTo(XLSX_CONTENT_TYPE);
        assertThat(xlsxReq.getObjectRequest().responseContentDisposition())
                .isEqualTo("attachment; filename=\"report\"");
    }

    @Test
    void contentTypeForXlsxIsPropagatedOnCommit() throws IOException {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        ReportSink sink = storage.openSink("report-1.xlsx", XLSX_CONTENT_TYPE, 1024 * 1024);
        sink.out().write("xlsx-bytes".getBytes(StandardCharsets.UTF_8));
        sink.commit();

        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3).putObject(captor.capture(), any(RequestBody.class));
        assertThat(captor.getValue().bucket()).isEqualTo("my-bucket");
        assertThat(captor.getValue().key()).isEqualTo("reports/report-1.xlsx");
        assertThat(captor.getValue().contentType()).isEqualTo(XLSX_CONTENT_TYPE);
    }

    @Test
    void sinkEnforcesByteLimit() throws IOException {
        ReportSink sink = storage.openSink("report-1.csv", "text/csv", 10);
        OutputStream out = sink.out();
        assertThatThrownBy(() -> {
            for (int i = 0; i < 15; i++) {
                out.write('a');
            }
            out.flush();
        }).isInstanceOf(ReportByteLimitExceededException.class);
    }

    @Test
    void sinkCommitPutsObjectAndEmptyCommitUploadsZeroBytes() throws IOException {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        ReportSink sink = storage.openSink("report-1.csv", "text/csv", 1024 * 1024);
        OutputStream out = sink.out();
        out.write("hello".getBytes(StandardCharsets.UTF_8));
        out.flush();
        sink.commit();

        ReportSink emptySink = storage.openSink("empty.csv", "text/csv", 1024);
        emptySink.commit();

        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3, times(2)).putObject(captor.capture(), any(RequestBody.class));
        assertThat(captor.getAllValues().get(0).key()).isEqualTo("reports/report-1.csv");
        assertThat(captor.getAllValues().get(1).key()).isEqualTo("reports/empty.csv");
    }

    @Test
    void sinkCloseWithoutCommitDoesNotUploadSinglePart() throws IOException {
        ReportSink sink = storage.openSink("report-1.csv", "text/csv", 1024 * 1024);
        OutputStream out = sink.out();
        out.write("hello".getBytes(StandardCharsets.UTF_8));
        out.flush();
        sink.close();

        verify(s3, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verify(s3, never()).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void prefixIsNormalizedAndAppliedToKeys() throws IOException {
        ResponseInputStream<GetObjectResponse> mockStream = mock(ResponseInputStream.class);
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(mockStream);

        storage.openStream("report-1.csv");

        S3ReportStorage blankPrefix = new S3ReportStorage(s3, null, "my-bucket", "   ", false, null,
                Duration.ofHours(1));
        blankPrefix.openStream("report-2.csv");

        S3ReportStorage trailingSlash = new S3ReportStorage(s3, null, "my-bucket", "custom/", false, null,
                Duration.ofHours(1));
        trailingSlash.openStream("report-3.csv");

        ArgumentCaptor<GetObjectRequest> captor = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3, times(3)).getObject(captor.capture());
        List<GetObjectRequest> captured = captor.getAllValues();
        assertThat(captured.get(0).bucket()).isEqualTo("my-bucket");
        assertThat(captured.get(0).key()).isEqualTo("reports/report-1.csv");
        assertThat(captured.get(1).key()).isEqualTo("reports/report-2.csv");
        assertThat(captured.get(2).key()).isEqualTo("custom/report-3.csv");
    }

    @Test
    void serverSideEncryptionAes256AppliedToSinglePartAndMultipart() throws IOException {
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("up-sse").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class)))
                .thenReturn(UploadPartResponse.builder().eTag("etag").build());
        when(s3.completeMultipartUpload(any(CompleteMultipartUploadRequest.class)))
                .thenReturn(CompleteMultipartUploadResponse.builder().build());

        S3ReportStorage encrypted = new S3ReportStorage(s3, null, "bucket", null, false, "AES256", Duration.ofHours(1));

        ReportSink single = encrypted.openSink("small.csv", "text/csv", 1024);
        single.out().write("abc".getBytes(StandardCharsets.UTF_8));
        single.commit();

        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3).putObject(putCaptor.capture(), any(RequestBody.class));
        assertThat(putCaptor.getValue().serverSideEncryptionAsString()).isEqualTo("AES256");

        ReportSink multi = encrypted.openSink("large.csv", "text/csv", MIN_PART_SIZE + 1024L);
        writeBytes(multi.out(), MIN_PART_SIZE + 16);
        multi.commit();

        ArgumentCaptor<CreateMultipartUploadRequest> createCaptor = ArgumentCaptor
                .forClass(CreateMultipartUploadRequest.class);
        verify(s3).createMultipartUpload(createCaptor.capture());
        assertThat(createCaptor.getValue().serverSideEncryptionAsString()).isEqualTo("AES256");
    }

    @Test
    void multipartUploadCompletesWithAllPartsWhenStreamExceedsMinPartSize() throws IOException {
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("up-1").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class))).thenReturn(
                UploadPartResponse.builder().eTag("etag-1").build(),
                UploadPartResponse.builder().eTag("etag-2").build());
        when(s3.completeMultipartUpload(any(CompleteMultipartUploadRequest.class)))
                .thenReturn(CompleteMultipartUploadResponse.builder().build());

        ReportSink sink = storage.openSink("big.csv", "text/csv", MIN_PART_SIZE + 1024L);
        writeBytes(sink.out(), MIN_PART_SIZE + 100);
        assertThat(sink.bytesWritten()).isEqualTo(MIN_PART_SIZE + 100L);
        sink.commit();

        ArgumentCaptor<UploadPartRequest> partCaptor = ArgumentCaptor.forClass(UploadPartRequest.class);
        verify(s3, times(2)).uploadPart(partCaptor.capture(), any(RequestBody.class));
        assertThat(partCaptor.getAllValues().get(0).partNumber()).isEqualTo(1);
        assertThat(partCaptor.getAllValues().get(0).contentLength()).isEqualTo(MIN_PART_SIZE);
        assertThat(partCaptor.getAllValues().get(1).partNumber()).isEqualTo(2);
        assertThat(partCaptor.getAllValues().get(1).contentLength()).isEqualTo(100L);

        ArgumentCaptor<CompleteMultipartUploadRequest> completeCaptor = ArgumentCaptor
                .forClass(CompleteMultipartUploadRequest.class);
        verify(s3).completeMultipartUpload(completeCaptor.capture());
        assertThat(completeCaptor.getValue().uploadId()).isEqualTo("up-1");
        List<CompletedPart> parts = completeCaptor.getValue().multipartUpload().parts();
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).partNumber()).isEqualTo(1);
        assertThat(parts.get(0).eTag()).isEqualTo("etag-1");
        assertThat(parts.get(1).partNumber()).isEqualTo(2);
        assertThat(parts.get(1).eTag()).isEqualTo("etag-2");
        verify(s3, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    void multipartCloseWithoutCommitAbortsUpload() throws IOException {
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("up-abort").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class)))
                .thenReturn(UploadPartResponse.builder().eTag("etag-1").build());

        ReportSink sink = storage.openSink("aborted.csv", "text/csv", MIN_PART_SIZE + 1024L);
        writeBytes(sink.out(), MIN_PART_SIZE + 1);
        sink.close();

        ArgumentCaptor<AbortMultipartUploadRequest> abortCaptor = ArgumentCaptor
                .forClass(AbortMultipartUploadRequest.class);
        verify(s3).abortMultipartUpload(abortCaptor.capture());
        assertThat(abortCaptor.getValue().uploadId()).isEqualTo("up-abort");
        assertThat(abortCaptor.getValue().key()).isEqualTo("reports/aborted.csv");
        verify(s3, never()).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
    }

    @Test
    void multipartByteLimitExceededAbortsUpload() throws IOException {
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("up-cap").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class)))
                .thenReturn(UploadPartResponse.builder().eTag("etag-1").build());

        ReportSink sink = storage.openSink("capped.csv", "text/csv", MIN_PART_SIZE + 10L);
        OutputStream out = sink.out();
        writeBytes(out, MIN_PART_SIZE + 1);

        assertThatThrownBy(() -> out.write(new byte[20])).isInstanceOf(ReportByteLimitExceededException.class);

        ArgumentCaptor<AbortMultipartUploadRequest> abortCaptor = ArgumentCaptor
                .forClass(AbortMultipartUploadRequest.class);
        verify(s3).abortMultipartUpload(abortCaptor.capture());
        assertThat(abortCaptor.getValue().uploadId()).isEqualTo("up-cap");
    }

    @Test
    void multipartCommitFailureAbortsUploadAndWrapsSdkException() throws IOException {
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("up-fail").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class))).thenReturn(
                UploadPartResponse.builder().eTag("etag-1").build(),
                UploadPartResponse.builder().eTag("etag-2").build());
        when(s3.completeMultipartUpload(any(CompleteMultipartUploadRequest.class)))
                .thenThrow(SdkClientException.create("s3 error"));

        ReportSink sink = storage.openSink("failed.csv", "text/csv", MIN_PART_SIZE + 1024L);
        writeBytes(sink.out(), MIN_PART_SIZE + 10);

        assertThatThrownBy(sink::commit).isInstanceOf(IOException.class)
                .hasMessageContaining("Failed to commit S3 upload");

        ArgumentCaptor<AbortMultipartUploadRequest> abortCaptor = ArgumentCaptor
                .forClass(AbortMultipartUploadRequest.class);
        verify(s3).abortMultipartUpload(abortCaptor.capture());
        assertThat(abortCaptor.getValue().uploadId()).isEqualTo("up-fail");
    }

    @Test
    void normalizeSseRejectsUnsupportedValue() {
        assertThatThrownBy(() -> new S3ReportStorage(s3, null, "bucket", null, false, "aws:kms", Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unsupported");
    }

    @Test
    void normalizeSseAcceptsNone() {
        S3ReportStorage s = new S3ReportStorage(s3, null, "bucket", null, false, "none", Duration.ofHours(1));
        assertThat(s).isNotNull();
    }

    private static void writeBytes(OutputStream out, int totalBytes) throws IOException {
        byte[] chunk = new byte[65_536];
        int remaining = totalBytes;
        while (remaining > 0) {
            int n = Math.min(remaining, chunk.length);
            out.write(chunk, 0, n);
            remaining -= n;
        }
        out.flush();
    }
}
