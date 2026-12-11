package com.livingdocs.dto.request;
import java.util.*;
import lombok.*;
import jakarta.validation.constraints.*;
@Getter @Setter
public class TrackedBranchUpdateRequest {
    @NotNull @Size(max=255) @Pattern(regexp="v1:[1-9][0-9]*:[1-9][0-9]*")
    private String expectedConfigRevision;
    @NotNull @Size(max=100)
    private List<@NotNull @Size(min=12,max=512) @Pattern(regexp="^refs/heads/.+$") String> trackedBranches;
}
