package com.livingdocs.document.client;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Selection;
import com.livingdocs.document.exception.DocumentDraftException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.model.DraftSourceTargetKind;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class S02DocumentDraftSourceResolverTest {
    @Test
    void missingEndpointReturnsSourceUnavailableBeforeRequestingToken() {
        var authority = mock(S01FreshAuthorizationClient.class);
        var resolver = new S02DocumentDraftSourceResolver(new JsonMapper(), authority, "", false, 16000);
        var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        var selection = new Selection(scope, DraftSourceTargetKind.TRACKED_BRANCH, "refs/heads/main", null);

        assertThatThrownBy(() -> resolver.resolve(selection, "draft-source-test"))
                .isInstanceOfSatisfying(DocumentDraftException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(ReviewErrorCode.SOURCE_RESOLVE_UNAVAILABLE);
                    assertThat(failure.status()).isEqualTo(503);
                });
        verifyNoInteractions(authority);
    }
}
