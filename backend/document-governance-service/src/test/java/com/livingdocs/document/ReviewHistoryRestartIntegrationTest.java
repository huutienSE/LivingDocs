package com.livingdocs.document;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;

class ReviewHistoryRestartIntegrationTest extends PostgresTestSupport {
    private ConfigurableApplicationContext start() {
        var values=new HashMap<String,Object>(properties());values.put("server.port",0);values.put("spring.config.import","");
        return new SpringApplicationBuilder(DocumentGovernanceServiceApplication.class).run(values.entrySet().stream().map(e->"--"+e.getKey()+"="+e.getValue()).toArray(String[]::new));
    }
    @Test void immutableHistorySurvivesServerAndConnectionPoolRestart() throws Exception {
        Fixture f;String before;
        try(var app=start()) {
            f=ReviewHistoryApiIntegrationTest.readable();
            var response=ReviewHistoryApiIntegrationTest.getAt(((WebServerApplicationContext)app).getWebServer().getPort(),f.version(),ReviewHistoryApiIntegrationTest.tokenFor(f));
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);before=response.body();
        }
        try(var app=start()) {
            var response=ReviewHistoryApiIntegrationTest.getAt(((WebServerApplicationContext)app).getWebServer().getPort(),f.version(),ReviewHistoryApiIntegrationTest.tokenFor(f));
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);assertThat(response.body()).isEqualTo(before);
        }
    }
}
