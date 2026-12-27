package com.livingdocs.analysis.service.impl;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.BehaviorMode;
import com.livingdocs.analysis.repository.AnalysisWorkerStore;
import com.livingdocs.analysis.repository.ControlledDraftWorkRepository;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.EnableScheduling;

class WorkerSchedulingTest {
    @EnableScheduling
    static class Scheduling {}

    @Test
    void draftWorkerKeepsPollingWhileAnalysisIsBlocked() throws Exception {
        var analysis = mock(AnalysisWorkerStore.class);
        var drafts = mock(ControlledDraftWorkRepository.class);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var polls = new CountDownLatch(2);
        var claims = new AtomicInteger();
        when(analysis.claim(300, 4)).thenAnswer(call -> {
            claims.incrementAndGet();
            started.countDown();
            release.await(15, SECONDS);
            return Optional.empty();
        });
        when(drafts.claim()).thenAnswer(call -> {
            if (started.getCount() == 0 && release.getCount() > 0) polls.countDown();
            return Optional.empty();
        });
        try (var context = new AnnotationConfigApplicationContext()) {
            var sources = new YamlPropertySourceLoader().load("production", new ClassPathResource("application.yaml"));
            sources.forEach(context.getEnvironment().getPropertySources()::addLast);
            TestPropertyValues.of("livingdocs.s03.worker.enabled=true", "livingdocs.s03.ai.enabled=true")
                    .applyTo(context);
            context.register(Scheduling.class, TaskSchedulingAutoConfiguration.class);
            context.registerBean("analysis", AnalysisJobWorker.class, () -> new AnalysisJobWorker(
                    analysis, mock(C2SnapshotClient.class), null, null, null, 300, 4));
            context.registerBean("drafts", ControlledDraftWorker.class, () -> new ControlledDraftWorker(
                    drafts, null, null, null, BehaviorMode.PREVIEW_ONLY));
            context.refresh();
            try {
                assertTrue(started.await(5, SECONDS), "Analysis did not start");
                assertTrue(polls.await(6, SECONDS), "Analysis starved draft polling");
                assertEquals(1, claims.get(), "Fixed-delay analysis must not overlap itself");
            } finally {
                release.countDown();
            }
        }
    }
}
