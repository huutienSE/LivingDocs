package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.ContentProvenanceView;
import com.livingdocs.document.entity.DocumentContentRevisionEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ContentProvenanceMapper {
    @Mapping(target = "revisionId", source = "id")
    @Mapping(target = "evidence", source = "provenanceEvidence")
    ContentProvenanceView toView(DocumentContentRevisionEntity content);
}
