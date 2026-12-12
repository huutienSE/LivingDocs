package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.RevalidationResultView;
import com.livingdocs.document.model.RevalidationResult;
import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface DocumentRevalidationMapper {
    RevalidationResultView toView(RevalidationResult result);
}
