package com.livingdocs.document;

import com.livingdocs.document.model.ContentFormat;
import com.livingdocs.document.model.ContentHash;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ContentHashTest {
    // Independent vectors: SHA-256 of the literal F3 byte frames, calculated before the implementation.
    @Test void declaredFormatAndExactContentUseTheFrozenF3Frame() {
        assertThat(ContentHash.digest(ContentFormat.TEXT, "hello"))
                .isEqualTo("8160ea49a71bd6afc22f616124b93fb3a7a79b474d43d6886044d07fb7743855");
        assertThat(ContentHash.digest(ContentFormat.MARKDOWN, "hello"))
                .isEqualTo("1ca9588c02bc780b66f0184190fd86124d5421cf9010555477673b4a3d2391ad");
        assertThat(ContentHash.digest(ContentFormat.TEXT, "a\n"))
                .isEqualTo("660695acf511f8844359858ae3e26074479bc1f633a34a07fb8f67cf4490fc56");
        assertThat(ContentHash.digest(ContentFormat.TEXT, "a\r\n"))
                .isEqualTo("e1e6b80871fcbf6134629c760171523f6538743fc58725961701fd3e706d298d");
    }

    @Test void whitespaceAndUnicodeArePreservedWithoutNormalization() {
        assertThat(ContentHash.digest(ContentFormat.TEXT, "hello "))
                .isNotEqualTo(ContentHash.digest(ContentFormat.TEXT, "hello"));
        assertThat(ContentHash.digest(ContentFormat.TEXT, "\u00e9"))
                .isNotEqualTo(ContentHash.digest(ContentFormat.TEXT, "e\u0301"));
        assertThat(ContentHash.digest(ContentFormat.TEXT, "\ud83d\ude80"))
                .matches("[0-9a-f]{64}");
    }

    @Test void invalidUnicodeAndMissingCanonicalInputsAreRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> ContentHash.digest(ContentFormat.TEXT, "\ud800"));
        assertThatIllegalArgumentException().isThrownBy(() -> ContentHash.digest(ContentFormat.TEXT, "\udc00"));
        assertThatIllegalArgumentException().isThrownBy(() -> ContentHash.digest(null, "hello"));
        assertThatIllegalArgumentException().isThrownBy(() -> ContentHash.digest(ContentFormat.TEXT, null));
    }
}
