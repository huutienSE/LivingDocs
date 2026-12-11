package com.livingdocs.config;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

/** Reviewed wire schemas complement concrete Controller DTOs; HTTP evidence checks conformance. */
@Configuration(proxyBeanMethods = false)
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT",
        description = "S01 human JWT: RS256, issuer urn:livingdocs:s01, audience livingdocs-api")
public class GitHubAuthorizationHttpConfiguration {
    @Bean
    OpenApiCustomizer githubAuthorizationContract() {
        return api -> {
            OpenAPI contract = loadContract("openapi/liv151-authorization.json", "GitHub authorization contract is unavailable");
            overlayContract(api, contract);
            Schema context = contract.getComponents().getSchemas().get("GitHubAuthorizationContext");
            api.getComponents().addSchemas("GitHubAuthorizationContextView", context);
        };
    }

    @Bean
    OpenApiCustomizer repositoryConnectionContract() {
        return api -> {
            OpenAPI contract = loadContract("openapi/liv152-repository-connection.json", "Repository connection contract is unavailable");
            overlayContract(api, contract);
        };
    }

    @Bean
    OpenApiCustomizer repositoryConnectionListContract() {
        return api -> {
            OpenAPI contract = loadContract("openapi/liv153-repository-connection-list.json", "Repository connection list contract is unavailable");
            overlayContract(api, contract);
        };
    }

    @Bean
    OpenApiCustomizer trackedBranchContract() {
        return api -> overlayContract(api,loadContract("openapi/liv160-161-tracked-branches.json","Tracked branch contract is unavailable"));
    }

    private static OpenAPI loadContract(String path, String failureMessage) {
        try (var input = new ClassPathResource(path).getInputStream()) {
            return io.swagger.v3.core.util.Json.mapper().readValue(input, OpenAPI.class);
        } catch (java.io.IOException malformed) {
            throw new IllegalStateException(failureMessage, malformed);
        }
    }

    private static void overlayContract(OpenAPI api, OpenAPI contract) {
        if (contract.getComponents() != null) {
            if (contract.getComponents().getSchemas() != null) {
                contract.getComponents().getSchemas().forEach(api.getComponents()::addSchemas);
            }
            if (contract.getComponents().getResponses() != null) {
                contract.getComponents().getResponses().forEach(api.getComponents()::addResponses);
            }
        }
        if (contract.getPaths() == null) return;
        contract.getPaths().forEach((path, template) -> {
            var actual = api.getPaths().get(path);
            if (actual == null) return;
            template.readOperationsMap().forEach((method, operation) -> {
                var target = actual.readOperationsMap().get(method);
                if (target == null || !operation.getOperationId().equals(target.getOperationId())) return;
                target.setParameters(operation.getParameters());
                target.setRequestBody(operation.getRequestBody());
                target.setResponses(operation.getResponses());
                target.setSecurity(operation.getSecurity());
                target.setExtensions(operation.getExtensions());
                target.setDescription(operation.getDescription());
                target.setSummary(operation.getSummary());
                target.setTags(operation.getTags());
            });
        });
    }
}
