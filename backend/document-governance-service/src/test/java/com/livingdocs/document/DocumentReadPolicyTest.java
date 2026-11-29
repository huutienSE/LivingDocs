package com.livingdocs.document;

import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.security.DocumentReadPolicy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DocumentReadPolicyTest {
    @Test void readAuthorityIsRoleIndependentAndBoundToOneGrant() {
        var workspace=UUID.randomUUID();var repo=UUID.randomUUID();
        var g=new S01AccessContext.Grant(workspace,Set.of("DEVELOPER"),Set.of("DOCUMENT_READ","WORKSPACE_VIEW"),Set.of(repo));
        var actor=new S01AccessContext(UUID.randomUUID(),UUID.randomUUID(),1,java.time.Instant.now(),List.of(g));var grants=DocumentReadPolicy.grants(actor);
        assertThat(DocumentReadPolicy.permits(grants,workspace,repo)).isTrue();assertThat(DocumentReadPolicy.permits(grants,workspace,null)).isTrue();
        assertThat(DocumentReadPolicy.permits(grants,UUID.randomUUID(),repo)).isFalse();assertThat(DocumentReadPolicy.permits(grants,workspace,UUID.randomUUID())).isFalse();
    }
}
