package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.port.SemanticAssessmentPort;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.stereotype.Component;

/**
 * Explicit fail-closed {@link SemanticAssessmentPort} adapter while S05 semantic APIs ({@code API-164..167})
 * remain deferred to downstream integration.
 */
@Component
@ConditionalOnMissingBean(SemanticAssessmentPort.class)
public class UnavailableSemanticAssessmentAdapter implements SemanticAssessmentPort {

	private static final String REASON = "S05_ADAPTER_NOT_CONFIGURED";

	@Override
	public SemanticExecutionResult evaluate(SemanticExecutionRequest request) {
		Objects.requireNonNull(request, "request");
		return new SemanticExecutionResult(
				ExecutionStatus.UNAVAILABLE, Optional.empty(), List.of(), Optional.of(REASON));
	}

	@Override
	public SemanticExecutionResult reconcileTimedOutExecution(SemanticReconcileRequest request) {
		Objects.requireNonNull(request, "request");
		return new SemanticExecutionResult(
				ExecutionStatus.UNAVAILABLE, Optional.of(request.executionId()), List.of(), Optional.of(REASON));
	}
}
