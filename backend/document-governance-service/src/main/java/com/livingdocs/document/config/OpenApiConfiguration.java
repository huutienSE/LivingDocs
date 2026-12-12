package com.livingdocs.document.config;

import com.livingdocs.document.model.SuccessCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springdoc.core.customizers.OpenApiCustomizer;
import io.swagger.v3.oas.models.media.Schema;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfiguration {
    @Bean
    OpenApiCustomizer nullableEnums() {
        return api -> {
            for (Schema<?> schema : api.getComponents().getSchemas().values()) {
                if (schema.getProperties() != null) {
                    for (Schema<?> property : schema.getProperties().values()) {
                        includeNullInEnum(property);
                    }
                }
            }
        };
    }

    @Bean
    OpenApiCustomizer publishResponseSchema() {
        return api -> {
            var route = api.getPaths().get("/api/v1/document-versions/{versionId}/publish");
            if (route == null) return;
            var schemas = api.getComponents().getSchemas();
            Schema<?> view = schemas.get("PublishedDocumentVersionView");
            allowOnlyNull(view.getProperties().get("reviewStage"));

            var response = route.getPost().getResponses().get("200").getContent().get("application/json").getSchema();
            String reference = response.get$ref();
            Schema<?> envelope = reference == null ? response : schemas.get(reference.substring(reference.lastIndexOf('/') + 1));
            var successCode = new StringSchema();
            successCode.setEnum(List.of(SuccessCode.DOCUMENT_PUBLISHED.getWireCode()));
            envelope.getProperties().put("code", successCode);
        };
    }

    private static <T> void allowOnlyNull(Schema<T> schema) {
        schema.setNullable(true);
        schema.setEnum(Collections.singletonList(null));
    }

    private <T> void includeNullInEnum(Schema<T> schema) {
        if (Boolean.TRUE.equals(schema.getNullable()) && schema.getEnum() != null
                && !schema.getEnum().contains(null)) {
            var values = new ArrayList<>(schema.getEnum());
            values.add(null);
            schema.setEnum(values);
        }
    }

    @Bean
    OpenAPI reviewOpenApi() {
        return new OpenAPI().openapi("3.0.3")
                .info(new Info().title("LivingDocs S04 Staff Review").version("0.3.0"))
                .components(new Components().addSecuritySchemes("bearerAuth", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"))
                        .addSecuritySchemes("serviceAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }
}
