package io.github.nabehhq.nabeh.report;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.assertj.core.api.Assertions.assertThat;

class ReportQueueTest {

    @Test
    void destroyShutsDownWorkerThreads() throws Exception {
        NabehProperties properties = new NabehProperties();
        properties.getReport().setMaxConcurrentReports(1);
        ReportQueue queue = new ReportQueue(properties.getReport());

        CountDownLatch ran = new CountDownLatch(1);
        queue.submit(ran::countDown);
        assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();

        queue.destroy();

        assertThat(Thread.getAllStackTraces().keySet())
                .noneMatch(t -> t.isAlive() && t.getName().startsWith("nabeh-report-"));
    }
}
