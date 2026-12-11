package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.ReviewSnapshotSerializationException;
import com.livingdocs.document.model.ManagerDecisionResult;
import com.livingdocs.document.service.ApprovalSnapshotCodec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** JSON adapter for API-124 manager decision response envelopes. */
@Component
@RequiredArgsConstructor
public class JacksonApprovalSnapshotCodec implements ApprovalSnapshotCodec {
    private final JsonMapper json;
    private final ManagerDecisionMapper mapper;

    @Override
    public String encode(ManagerDecisionResult result) {
        try {
            var body = SuccessResponse.of(result.receipt().outcomeCode(), result.receipt().description(),
                    mapper.toResponse(result));
            return json.writeValueAsString(body);
        } catch (RuntimeException e) {
            throw new ReviewSnapshotSerializationException(e);
        }
    }

    @Override
    public ManagerDecisionResult decode(String snapshot) {
        try {
            var stored = json.readValue(snapshot, new TypeReference<SuccessResponse<ReviewResponse>>() {});
            return mapper.toResult(stored.getData(),
                    new ManagerDecisionResult.Receipt(stored.getCode(), stored.getMessage()));
        } catch (RuntimeException e) {
            throw new ReviewSnapshotSerializationException(e);
        }
    }
}
