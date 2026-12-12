package com.livingdocs.service.impl;

import com.livingdocs.config.SourceRequestProperties;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.model.SourceRequestDeadline;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/** Giới hạn thời gian bên gọi và số I/O chưa dừng sau timeout. */
@Component
@EnableConfigurationProperties(SourceRequestProperties.class)
public class SourceRequestExecutor implements AutoCloseable {
    private final SourceRequestProperties properties;
    private final Semaphore slots;
    private final LongSupplier ticker;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public SourceRequestExecutor(SourceRequestProperties properties,
                                 @Value("${spring.datasource.hikari.maximum-pool-size:10}") int maxConcurrent) {
        this(properties, maxConcurrent, System::nanoTime);
    }

    public SourceRequestExecutor(SourceRequestProperties properties, int maxConcurrent, LongSupplier ticker) {
        if (maxConcurrent <= 0) {
            throw new IllegalArgumentException("Source request concurrency limit must be positive");
        }
        this.properties = properties;
        this.slots = new Semaphore(maxConcurrent);
        this.ticker = ticker;
    }

    public <T> T execute(Supplier<T> operation) {
        if (SourceRequestDeadline.remainingMillis() != null) {
            T result = operation.get();
            SourceRequestDeadline.check();
            return result;
        }
        return execute(new SourceRequestDeadline(properties.getRequestTimeout(), ticker), operation);
    }

    public SourceRequestDeadline newDeadline(Duration timeout) {
        return new SourceRequestDeadline(timeout, ticker);
    }

    /** Later stages receive the original deadline, including time already spent reading/parsing. */
    public <T> T execute(SourceRequestDeadline deadline, Supplier<T> operation) {
        deadline.remainingNanos();
        if (!slots.tryAcquire()) {
            throw unavailable();
        }
        var released = new AtomicBoolean();
        Runnable releaseSlot = () -> {
            if (released.compareAndSet(false, true)) {
                slots.release();
            }
        };
        var task = new FutureTask<T>(() -> {
            try (deadline) {
                deadline.bind();
                SourceRequestDeadline.check();
                T result = operation.get();
                SourceRequestDeadline.check();
                return result;
            } finally {
                // Release before FutureTask makes a completed result visible to the caller.
                releaseSlot.run();
            }
        });
        try {
            workers.execute(() -> {
                try {
                    task.run();
                } finally {
                    // Cancellation before the worker starts skips the callable above.
                    releaseSlot.run();
                }
            });
        } catch (RuntimeException rejected) {
            releaseSlot.run();
            throw unavailable();
        }
        try {
            return task.get(deadline.remainingNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            task.cancel(true);
            throw unavailable();
        } catch (TimeoutException | SourceApiException expired) {
            task.cancel(true);
            throw unavailable();
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failed.getCause() instanceof Error error) {
                throw error;
            }
            throw unavailable();
        }
    }

    private static SourceApiException unavailable() {
        return SourceApiException.unavailable(UnavailableReason.REQUEST_BUDGET_UNAVAILABLE);
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
