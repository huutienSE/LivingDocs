package com.livingdocs.document;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.security.FinalApprovalEditorGuard;
import com.livingdocs.document.exception.StaffEditException;
import static com.livingdocs.document.StaffMinorEditApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.*;
import static org.assertj.core.api.Assertions.*;
class StaffMinorEditRestartIntegrationTest extends PostgresTestSupport {
    private ConfigurableApplicationContext start(){
        var values=new HashMap<String,Object>(properties());values.put("server.port",0);values.put("spring.config.import","");
        return new SpringApplicationBuilder(DocumentGovernanceServiceApplication.class).run(values.entrySet().stream().map(e->"--"+e.getKey()+"="+e.getValue()).toArray(String[]::new));
    }
    @Test void correctionAndEditorGuardSurviveApplicationAndPoolRestart() throws Exception {
        ReviewApiIntegrationTest.Fixture f;
        try(var app=start()){
            f=editable();var r=patchAt(((WebServerApplicationContext)app).getWebServer().getPort(),f.version(),tokenFor(f),payload(),etag(f,0));
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);assertThat(counts(f)).isEqualTo("1:2:1");
        }
        try(var app=start()){
            assertThat(counts(f)).isEqualTo("1:2:1");
            var tx=app.getBean(PlatformTransactionManager.class);var scopes=app.getBean(DocumentVersionRepository.class);var guard=app.getBean(FinalApprovalEditorGuard.class);
            assertThatThrownBy(()->new TransactionTemplate(tx).execute(s->{scopes.setTenant(f.tenant());guard.requireNotEditor(f.tenant(),f.version(),f.actor());return null;})).isInstanceOf(StaffEditException.class);
        }
    }
}
