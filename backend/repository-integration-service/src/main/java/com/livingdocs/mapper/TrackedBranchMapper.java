package com.livingdocs.mapper;
import com.livingdocs.model.TrackedBranchConfiguration;
import com.livingdocs.dto.response.TrackedBranchView;
import org.mapstruct.*;
@Mapper(componentModel="spring",unmappedTargetPolicy=ReportingPolicy.ERROR)
public interface TrackedBranchMapper {
    TrackedBranchView toView(TrackedBranchConfiguration configuration);
}
