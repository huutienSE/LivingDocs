package com.livingdocs.document.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.TemplateException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TemplateEtagsTest {
    @Test
    void formatsAndParsesStrongTemplateVersionEtag() {
        UUID templateId = UUID.randomUUID();
        String etag = TemplateEtags.format(templateId, 3);
        assertThat(etag).isEqualTo("\"" + templateId + ":version-3\"");
        assertThat(TemplateEtags.require(templateId, etag)).isEqualTo(3);
        assertThat(TemplateEtags.require(templateId, "  " + etag + "  ")).isEqualTo(3);
    }

    @Test
    void rejectsMissingMalformedAndMismatchedEtags() {
        UUID templateId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();

        assertThatThrownBy(() -> TemplateEtags.require(templateId, null))
                .isInstanceOf(TemplateException.class)
                .extracting(e -> ((TemplateException) e).getCode())
                .isEqualTo(ReviewErrorCode.PRECONDITION_REQUIRED);

        assertThatThrownBy(() -> TemplateEtags.require(templateId, "   "))
                .isInstanceOf(TemplateException.class)
                .extracting(e -> ((TemplateException) e).getCode())
                .isEqualTo(ReviewErrorCode.PRECONDITION_REQUIRED);

        assertThatThrownBy(() -> TemplateEtags.require(templateId, "W/\"" + templateId + ":version-1\""))
                .isInstanceOf(TemplateException.class)
                .extracting(e -> ((TemplateException) e).getCode())
                .isEqualTo(ReviewErrorCode.INVALID_IF_MATCH);

        assertThatThrownBy(() -> TemplateEtags.require(templateId, "\"" + templateId + ":version-0\""))
                .isInstanceOf(TemplateException.class)
                .extracting(e -> ((TemplateException) e).getCode())
                .isEqualTo(ReviewErrorCode.INVALID_IF_MATCH);

        assertThatThrownBy(() -> TemplateEtags.require(templateId, "\"" + otherId + ":version-1\""))
                .isInstanceOf(TemplateException.class)
                .extracting(e -> ((TemplateException) e).getCode())
                .isEqualTo(ReviewErrorCode.REVISION_CONFLICT);
    }
}
