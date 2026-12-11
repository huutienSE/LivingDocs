package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.CollectionView;
import com.livingdocs.document.entity.CollectionEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface CollectionMapper {
    @Mapping(target = "collectionId", source = "id")
    CollectionView toView(CollectionEntity collection);
}
