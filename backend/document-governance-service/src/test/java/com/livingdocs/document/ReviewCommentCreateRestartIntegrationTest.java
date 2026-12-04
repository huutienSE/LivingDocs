package com.livingdocs.document;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentCreateApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;

class ReviewCommentCreateRestartIntegrationTest extends PostgresTestSupport {
    private ConfigurableApplicationContext start(){
        var values=new HashMap<String,Object>(properties());values.put("server.port",0);values.put("spring.config.import","");
        return new SpringApplicationBuilder(DocumentGovernanceServiceApplication.class).run(values.entrySet().stream().map(e->"--"+e.getKey()+"="+e.getValue()).toArray(String[]::new));
    }
    @Test void api118CreatedCommentIsReadBy117AfterRealServerAndPoolRestart() throws Exception {
        ReviewApiIntegrationTest.Fixture f;String before;var json=new JsonMapper();
        try(var app=start()){
            f=writer();int port=((WebServerApplicationContext)app).getWebServer().getPort();
            var response=postAt(port,f.version(),tokenFor(f),"{\"sectionRef\":\"historical-section\",\"message\":\"Change requested\"}");
            assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
            var read=getAt(port,f.version(),tokenFor(f));assertThat(read.statusCode()).isEqualTo(200);before=read.body();
            assertThat(json.readTree(before).path("data").path("items").get(0)).isEqualTo(json.readTree(response.body()).path("data"));
        }
        try(var app=start()){
            var response=getAt(((WebServerApplicationContext)app).getWebServer().getPort(),f.version(),tokenFor(f));
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);assertThat(response.body()).isEqualTo(before);
        }
    }
}
