package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.client.C2SnapshotClient.WorkflowCall;
import com.livingdocs.analysis.client.C2SnapshotClient.WorkflowFailure;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.Work;
import com.livingdocs.analysis.port.SemanticAssessmentPort;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@Primary
@ConditionalOnProperty(name = "livingdocs.s03.ai.enabled", havingValue = "true")
public class DurableSemanticAssessmentAdapter implements SemanticAssessmentPort.Durable {
    private final C2SnapshotClient client;
    private final URI s05;
    private final JsonMapper json;

    public DurableSemanticAssessmentAdapter(C2SnapshotClient client, JsonMapper json,
            @Value("${livingdocs.s03.ai.s05-base-url:}") String url) {
        this.client = client;
        this.json = json;
        this.s05 = URI.create(url);
        client.validateWorkflowUri(s05);
    }

    @Override
    public SemanticExecutionResult evaluate(SemanticExecutionRequest request) {
        return durableWorkerRequired();
    }

    @Override
    public SemanticExecutionResult reconcileTimedOutExecution(SemanticReconcileRequest request) {
        return durableWorkerRequired();
    }

    private static SemanticExecutionResult durableWorkerRequired() {
        return new SemanticExecutionResult(ExecutionStatus.UNAVAILABLE, Optional.empty(), List.of(),
                Optional.of("DURABLE_WORKER_REQUIRED"));
    }

    @Override
    public JsonNode context(Work work, JsonNode query) {
        return client.workflow(s05, work.claim().scope(), WorkflowCall.RETRIEVE, null, null, query);
    }

    @Override
    public JsonNode index(Work work, JsonNode query) {
        return client.workflow(s05, work.claim().scope(), WorkflowCall.INDEX, null,
                work.executionId().toString(), query);
    }

    @Override
    public JsonNode readStatus(Work work) {
        return client.workflow(s05, work.claim().scope(), WorkflowCall.STATUS, work.executionId(), null, null);
    }

    @Override
    public JsonNode reconcile(Work work) {
        try {
            return readStatus(work);
        } catch (WorkflowFailure missing) {
            if (missing.status() != 404 || !java.time.Instant.now().isBefore(work.deadline())) throw missing;
            return client.workflow(s05, work.claim().scope(), WorkflowCall.START, null,
                    "s03-c3-v1:" + work.executionId(), work.execution());
        }
    }

    @Override
    public JsonNode result(Work work) {
        return client.workflow(s05, work.claim().scope(), WorkflowCall.RESULT, work.executionId(), null, null);
    }

    @Override
    public void cancel(Work work, String reason) {
        if (work.execution() == null) return;
        client.workflow(s05, work.claim().scope(), WorkflowCall.CANCEL, work.executionId(), null,
                json.createObjectNode().put("reason", reason));
    }

    @Override
    public JsonNode materialize(Work work) {
        return client.workflow(s05, work.claim().scope(), WorkflowCall.CANDIDATE, null,
                "s03-c4-v1:" + work.operationId(), work.materialization()).path("data");
    }

    @Override
    public JsonNode receipt(Work work) {
        return publicationReceipt(work.claim().scope(), work.operationId());
    }

    @Override
    public JsonNode publicationReceipt(com.livingdocs.analysis.model.ControlledDraftWorkflow.Scope scope,
                                       java.util.UUID operation) {
        return client.workflow(s05, scope, WorkflowCall.RECEIPT, operation, null, null).path("data");
    }
}
