package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.request.ManagerDecisionRequest;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.model.ManagerDecisionCommand;
import com.livingdocs.document.model.ManagerDecisionResult;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ManagerDecisionMapper {
    ManagerDecisionCommand toCommand(ManagerDecisionRequest request);

    ReviewResponse toResponse(ManagerDecisionResult result);

    @Mapping(target = "receipt", source = "receipt")
    ManagerDecisionResult toResult(ReviewResponse response, ManagerDecisionResult.Receipt receipt);
}
