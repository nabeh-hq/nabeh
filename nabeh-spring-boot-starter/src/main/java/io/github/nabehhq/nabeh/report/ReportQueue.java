package io.github.nabehhq.nabeh.report;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import io.github.nabehhq.nabeh.properties.Report;

/**
 * Bounded report execution queue with admission slots.
 * <p>
 * A {@link ThreadPoolTaskExecutor} (core = max = max-concurrent-reports, queue = queue-capacity, AbortPolicy) runs the
 * workers. A semaphore of {@code max-concurrent-reports + queue-capacity} provides a clean {@code 429} before a row is
 * written; it is released in the worker's {@code finally}.
 */
public class ReportQueue implements DisposableBean {

    private final ThreadPoolTaskExecutor executor;
    private final Semaphore admission;

    public ReportQueue(Report report) {
        ThreadPoolTaskExecutor exec = new ThreadPoolTaskExecutor();
        exec.setCorePoolSize(report.getMaxConcurrentReports());
        exec.setMaxPoolSize(report.getMaxConcurrentReports());
        exec.setQueueCapacity(report.getQueueCapacity());
        exec.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        exec.setThreadNamePrefix("nabeh-report-");
        exec.setWaitForTasksToCompleteOnShutdown(true);
        exec.setAwaitTerminationSeconds(30);
        exec.initialize();
        this.executor = exec;
        this.admission = new Semaphore(report.getMaxConcurrentReports() + report.getQueueCapacity());
    }

    public boolean tryAcquire() {
        return admission.tryAcquire();
    }

    public void release() {
        admission.release();
    }

    public void submit(Runnable task) throws RejectedExecutionException {
        executor.execute(task);
    }

    /**
     * Spring calls this on context close. Without it the manually created {@link ThreadPoolTaskExecutor} is never shut
     * down: its non-daemon workers keep the JVM alive and in-flight reports are not drained.
     */
    @Override
    public void destroy() {
        executor.shutdown();
    }
}
