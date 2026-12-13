package me.asu.aidev.execution.config;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection.CheckCase;
import me.asu.aidev.modelauth.PlaneModelRuntime;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagerComparisonTest {
    final AuthorityRepository repo=new AuthorityRepository(mock(JdbcTemplate.class));
    final AgentFactorySettings factory=mock(AgentFactorySettings.class);
    final PlaneModelRuntime runtime=mock(PlaneModelRuntime.class);
    final ManagerProfileSelection manager=new ManagerProfileSelection(factory,repo,null,null,runtime);
    final List<CheckCase> cases=List.of(new CheckCase("c1","Cite a source","A"),new CheckCase("c2","List costs","B"));
    final List<JsonNode> requests=new ArrayList<>();

    AgentFactorySettings.RuntimeProfiles profiles(String revision) {
        var settings=new AgentFactorySettings.Settings("codex-app-server","test-model","low",false,null,null,null);
        return new AgentFactorySettings.RuntimeProfiles(revision,"check","check",
                List.of(new AgentFactorySettings.RuntimeProfile("check",4,true,settings)));
    }

    void fakeProcess(boolean duplicate) throws Exception {
        when(factory.runtimeProfiles()).thenReturn(profiles("first"));
        // Capture the actual subprocess wire format without starting Python or a model provider.
        var builder=mock(ProcessBuilder.class,RETURNS_SELF);
        when(runtime.command("manager_model")).thenReturn(builder);
        when(builder.environment()).thenReturn(new HashMap<>());
        when(builder.start()).thenAnswer(call->{
            var stdin=new ByteArrayOutputStream();
            var process=mock(Process.class);
            var handle=mock(ProcessHandle.class);
            when(process.toHandle()).thenReturn(handle);
            when(process.waitFor(anyLong(),any(TimeUnit.class))).thenReturn(true);
            when(process.getOutputStream()).thenReturn(stdin);
            when(process.getInputStream()).thenAnswer(read->{
                var request=repo.decode(stdin.toString(StandardCharsets.UTF_8),JsonNode.class);
                requests.add(request);
                var ratings=List.of(Map.of("id","c2","verdict","REPAIR_REQUIRED","reason","Costs missing"),
                        Map.of("id",duplicate?"c2":"c1","verdict","PASS","reason","Source provided"));
                String reply=repo.encode(Map.of("requestId",request.path("requestId").asText(),"ratings",ratings));
                return new ByteArrayInputStream(reply.getBytes(StandardCharsets.UTF_8));
            });
            return process;
        });
    }

    @Test void versionsAreBlindAndCompletelySeparateWithStableCasesAndProfile() throws Exception {
        fakeProcess(false);
        var comparison=manager.compareSkill("owner","proposal","original","candidate",cases,"zh");
        assertThat(requests).hasSize(2);
        var a=requests.getFirst();var b=requests.getLast();
        assertThat(a.path("mode").asText()).isEqualTo("skill_eval");
        assertThat(a.path("language").asText()).isEqualTo("Chinese");
        assertThat(a.path("requestId")).isNotEqualTo(b.path("requestId"));
        assertThat(a.path("settings")).isEqualTo(b.path("settings"));
        assertThat(a.path("draft").path("cases")).isEqualTo(b.path("draft").path("cases"));
        assertThat(a.toString()).contains("original").doesNotContain("candidate","owner","proposal","expected");
        assertThat(b.toString()).contains("candidate").doesNotContain("original","Source provided");
        assertThat(comparison.profileVersion()).isEqualTo(4);
        assertThat(comparison.baseline()).extracting(ManagerProfileSelection.Grade::id).containsExactly("c1","c2");
    }

    @Test void duplicateCaseIdsOrChangedProfilesPreventTheSecondCall() throws Exception {
        fakeProcess(true);
        assertThatThrownBy(()->manager.compareSkill("owner","proposal","before","after",cases,"en"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("rating");
        assertThat(requests).hasSize(1);
        fakeProcess(false);
        when(factory.runtimeProfiles()).thenReturn(profiles("first"),profiles("changed"));
        assertThatThrownBy(()->manager.compareSkill("owner","proposal","before","after",cases,"en"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Profiles changed");
        assertThat(requests).hasSize(2);
    }

    @Test void bothPromptsMustFitBeforeAnyInference(){
        when(factory.runtimeProfiles()).thenReturn(profiles("first"));
        assertThatThrownBy(()->manager.compareSkill("owner","proposal","before","x".repeat(66000),cases,"zh"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(runtime);
    }
}
