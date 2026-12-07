package com.livingdocs.document;

import java.util.UUID;
import static com.livingdocs.document.ReviewApiIntegrationTest.execute;

/** Explicit known-human fixture, prepared by the test DBA before exercising a public use case. */
final class ProvenanceTestFixtures {
    private ProvenanceTestFixtures() {}

    static void human(UUID version, UUID actor) throws Exception {
        execute("UPDATE document.document_versions SET origin='HUMAN_AUTHORED' WHERE document_version_id=?", version);
        execute("""
                UPDATE document.content_revisions SET content_text='hello',content_format='TEXT',origin='HUMAN_AUTHORED',
                  actor_kind='IDENTITY',actor_ref=?,initiated_by_identity_id=?,human_contributors=CAST(? AS jsonb),
                  provenance_verified=true,identity_verified=true,hash_algorithm='LD-CONTENT-v1/SHA-256',
                  content_hash='8160ea49a71bd6afc22f616124b93fb3a7a79b474d43d6886044d07fb7743855'
                WHERE document_version_id=? AND revision_no=1
                """, actor.toString(), actor, "[\"" + actor + "\"]", version);
    }
}
