package me.asu.aidev.workflow.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import me.asu.aidev.webconsole.security.WebConsoleSecurityInterceptor;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.workflow.protocol.http.WorkflowConsole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WorkflowKnowledgeTest {
    private static final String SITE="https://work.example.invalid";
    private static final WorkflowKnowledge.Ref REF=new WorkflowKnowledge.Ref("doc_A","rev_1",null);
    private final ObjectMapper json=new ObjectMapper();
    private final WebConsoleSecurityService security=new WebConsoleSecurityService("owner","test-only");
    private final MockHttpSession session=new MockHttpSession();
    private final WorkflowRuns runs=mock(WorkflowRuns.class);
    private final List<HttpRequest> sent=new ArrayList<>();
    private final Map<String,Object> document=new HashMap<>();
    @TempDir Path folder;
    private Path token;
    private int code=200;
    private Object data;
    private WorkflowKnowledge knowledge;
    private MockMvc mvc;

    @BeforeEach @SuppressWarnings("unchecked") void setup() throws Exception {
        token=Files.writeString(folder.resolve("work.token"),"only-for-the-kb\n");
        knowledge=new WorkflowKnowledge(SITE+"/",token.toString());
        var http=mock(HttpClient.class);
        ReflectionTestUtils.setField(knowledge,"http",http);
        when(http.<byte[]>send(any(HttpRequest.class),any())).thenAnswer(call->{
            sent.add(call.getArgument(0));
            HttpResponse<byte[]> response=mock(HttpResponse.class);
            when(response.statusCode()).thenReturn(code);
            when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("application/json; charset=utf-8")),(k,v)->true));
            when(response.body()).thenReturn(json.writeValueAsBytes(Map.of("apiVersion","1.0","data",data)));
            return response;
        });
        document.putAll(Map.of("documentId","doc_A","revision","rev_1","title","Weekly brief",
                "updatedAt","2026-06-02T08:00:00Z","contentHash","sha256:"+"d".repeat(64),
                "memory",Map.of("status","current"),"citationState","none","canCite",true,"freshness","current"));
        document.putAll(Map.of("excerpt","Index only","content","Approved text","truncated",false,
                "source",Map.of("kind","import","url","https://untrusted.invalid/")));
        data=document;
        security.login(session);
        var controller=new WorkflowConsole(runs,security);
        ReflectionTestUtils.setField(controller,"knowledge",knowledge);
        mvc=MockMvcBuilders.standaloneSetup(controller).addInterceptors(new WebConsoleSecurityInterceptor(security)).build();
    }

    private ResultActions call(String path,Object input) throws Exception {
        return mvc.perform(post("/api/r1/workflows/"+path).secure(true).session(session)
                .header("X-CSRF-Token",security.ensureCsrf(session)).contentType("application/json")
                .content(json.writeValueAsBytes(input)));
    }

    @Test void searchFiltersUnusableHitsAndDoesNotReturnDocumentBodiesOrTokens() throws Exception {
        var privateNote=new HashMap<>(document);
        privateNote.put("canCite",false);
        privateNote.put("title","Do not show");
        data=Map.of("items",List.of(document,privateNote),"complete",true,"hasMore",true);
        var response=call("knowledge/search",Map.of("query","weekly")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].excerpt").value("Index only"))
                .andExpect(jsonPath("$.complete").value(false)).andExpect(jsonPath("$.hasMore").value(true));
        assertThat(response.andReturn().getResponse().getContentAsString())
                .doesNotContain("only-for-the-kb","Approved text","Do not show","untrusted.invalid");
        assertThat(sent.getFirst().method()).isEqualTo("POST");
        assertThat(sent.getFirst().uri().toString()).isEqualTo(SITE+"/api/secretary/search");
        call("knowledge/search",Map.of("query"," ")).andExpect(status().isUnprocessableEntity());
        assertThat(sent).hasSize(1);
    }

    @Test void startReadsThePreviewedRevisionAgainAndSuppliesOnlyTheVerifiedReference() throws Exception {
        var preview=call("knowledge/preview",REF).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.content").value("Approved text")).andExpect(jsonPath("$.material").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(preview).contains("Approved text",SITE+"/webui/documents/doc_A","rev_1")
                .doesNotContain("Index only","only-for-the-kb","untrusted.invalid",token.toString());
        Files.writeString(token,"rotated-token");
        var ref=json.readTree(preview).get("reference");
        call("start",Map.of("requestId","req","definitionId","wf","version",1,"knowledge",ref)).andExpect(status().isOk());
        verify(runs).start(eq("req"),eq("wf"),eq(1L),isNull(),isNull(),isNull(),argThat(s->
                s.material().digest().equals(ref.get("digest").textValue()) && s.material().kind().equals("knowledge")
                        && s.material().content().endsWith("Approved text")));
        assertThat(sent).hasSize(2).allSatisfy(request->{
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.uri().toString()).isEqualTo(SITE+"/api/secretary/documents/doc_A?revision=rev_1&maxChars=12000");
        });
        assertThat(sent.getLast().headers().firstValue("Authorization")).contains("Bearer rotated-token");
    }

    @Test void changedContentWrongRevisionAndRevokedAccessCannotCreateARun() throws Exception {
        var original=knowledge.read(REF).reference();
        document.put("content","Different content with the same claimed revision");
        var start=Map.of("requestId","req","definitionId","wf","version",1,"knowledge",original);
        call("start",start).andExpect(status().isConflict());
        document.put("revision","rev_2");
        call("start",start).andExpect(status().isConflict());
        for(int status:List.of(401,403,404,409,422)) {
            code=status;
            call("start",start).andExpect(status().isConflict());
        }
        code=503;
        call("start",start).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(runs);
    }

    @Test void staleIncompleteUnconfirmedAndTruncatedDocumentsAreRejected() throws Exception {
        var invalid=Map.<String,Object>of("freshness","stale","memory",Map.of("status","superseded"),
                "citationState","incomplete","canCite",false,"truncated",true,"documentId","doc_B");
        for(var change:invalid.entrySet()) {
            Object before=document.put(change.getKey(),change.getValue());
            assertThatThrownBy(()->knowledge.read(REF)).isInstanceOf(IllegalStateException.class);
            document.put(change.getKey(),before);
        }
        document.put("freshness","unknown");
        assertThatThrownBy(()->knowledge.read(REF)).isInstanceOf(IllegalStateException.class);
        document.put("source",Map.of("kind","external_reference"));
        assertThat(knowledge.read(REF).citation()).contains("Freshness: unknown");
        document.remove("canCite");
        assertThatThrownBy(()->knowledge.read(REF)).isInstanceOf(IllegalStateException.class);
    }

    @Test void noAccessWithoutOwnerConfigurationOrValidSelection() throws Exception {
        mvc.perform(post("/api/r1/workflows/knowledge/search").secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/r1/workflows/knowledge/search").secure(true).session(session)).andExpect(status().isForbidden());
        assertThat(new WorkflowKnowledge("","").enabled()).isFalse();
        var unsafe=new WorkflowKnowledge("http://work.example.invalid/",token.toString());
        assertThatThrownBy(()->unsafe.read(REF)).isInstanceOf(IllegalStateException.class);
        call("knowledge/preview",Map.of("documentId","../notes","revision","v")).andExpect(status().isUnprocessableEntity());
        var unverified=Map.of("requestId","req","definitionId","wf","version",1,"knowledge",REF);
        call("start",unverified).andExpect(status().isUnprocessableEntity());
        new WebConsoleSecurityService("another","test").login(session);
        call("knowledge/search",Map.of("query","report")).andExpect(status().isForbidden());
        call("knowledge/preview",REF).andExpect(status().isForbidden());
        call("start",unverified).andExpect(status().isForbidden());
        assertThat(sent).isEmpty();
        verifyNoInteractions(runs);
    }

    @Test void invalidResponsesAndRedirectsGiveNoKnowledgeOrRemoteErrorText() throws Exception {
        document.put("contentHash","not-a-hash");
        assertThatThrownBy(()->knowledge.read(REF)).isInstanceOf(IOException.class);
        code=302;
        var response=call("knowledge/preview",REF).andExpect(status().isServiceUnavailable());
        assertThat(response.andReturn().getResponse().getContentAsString()).doesNotContain("Approved text","only-for-the-kb");
        assertThat(sent).hasSize(2);
    }
}
