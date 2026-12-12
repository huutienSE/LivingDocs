package com.livingdocs.analysis.dto.request;

import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RevalidationImpactRequest {
	private static final String SHA = "^(?!0{40}$)[0-9a-f]{40}$";

	@NotNull private UUID tenantId;
	@NotNull private UUID workspaceId;
	@NotNull private UUID repositoryConnectionId;
	@NotNull private UUID documentId;
	@NotNull private UUID documentVersionId;
	@NotNull private TargetKind targetKind;
	@NotBlank @Size(max = 512) private String targetRef;
	@NotNull @Pattern(regexp = SHA) private String boundSha;
	@NotNull @Pattern(regexp = SHA) private String currentHeadSha;
	@NotNull @Pattern(regexp = "^[A-Za-z0-9._:-]{1,128}$") private String correlationId;
	@NotNull @Size(max = 100) private List<@NotNull @Valid SourceLink> sourceLinks;

	@Getter
	@Setter
	public static class SourceLink {
		@NotNull private UUID sourceLinkId;
		@NotBlank @Size(max = 1024)
		@Pattern(regexp = "^(?!/|.*(?:^|/)\\.{1,2}(?:/|$))[^\\\\\\p{Cntrl}]+$")
		private String sourcePath;
		@Size(max = 255) @Pattern(regexp = ".*\\S.*") private String symbol;
		@Size(max = 255) @Pattern(regexp = ".*\\S.*") private String sectionRef;
	}
}
