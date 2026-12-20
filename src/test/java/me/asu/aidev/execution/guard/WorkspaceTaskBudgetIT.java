package me.asu.aidev.execution.guard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import me.asu.aidev.authority.WorkerAccess;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties={"aiwde.execution.accounting-mode=enforce",
        "aiwde.web-console.auth.password=workspace-budget-test", "aiwde.approval.telegram.enabled=false"})
@ActiveProfiles("sqlite")
class WorkspaceTaskBudgetIT {
    private static final Path ROOT = tempRoot();
    @Autowired WebApplicationContext web;
    @Autowired WebConsoleSecurityService console;
    @Autowired ExecutionGuard guard;
    @Autowired WorkTaskService work;
    @Autowired WorkerAccess access;
    private final ObjectMapper json = new ObjectMapper();

    private static Path tempRoot() {
        try { return Files.createTempDirectory("workspace-task-budget-"); }
        catch (java.io.IOException error) { throw new ExceptionInInitializerError(error); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + ROOT.resolve("plane.db"));
        registry.add("aiwde.plans.temporary-root", () -> ROOT.resolve("locations").toString());
    }

    @Test
    void chargesTheSameTaskBudgetAndDeniesMoreWorkAfterItIsSpent() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web).build();
        var browser = new MockHttpSession();
        console.login(browser);
        String csrf = console.ensureCsrf(browser);
        mvc.perform(post("/api/tasks").session(browser).header("X-CSRF-Token",csrf).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("instruction","write notes","workspace",true))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        var budget = new GuardContract.Budget(120_000L,1L,10L,60_000L,10L,
                new GuardContract.Price("USD","fixture-rate",1_000_000L,1_000_000L,1_000_000L));
        var submitted = mvc.perform(post("/api/tasks").session(browser).header("X-CSRF-Token",csrf).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("instruction","write notes","workspace",true,"budget",budget))))
                .andReturn().getResponse();
        assertThat(submitted.getStatus()).as(submitted.getContentAsString()).isEqualTo(200);
        String id = json.readTree(submitted.getContentAsString()).path("id").path("value").asText();
        var context = guard.context(id);
        String worker = "budget-test-worker";
        String token = access.create("web:admin",new WorkerAccess.Create(UUID.randomUUID().toString(),worker,"test")).token();
        var caps = new HashSet<>(work.get(new TaskId(id)).requiredCapabilities());
        context.snapshot().references().stream().filter(ref -> ref.kind().equals("worker-profile"))
                .forEach(ref -> caps.add("fixed-worker-profile:"+ref.id()+":"+ref.sha256()));
        send(mvc,token,"/workers/register",Map.of("workerId",worker,"runtimeType","openai-agents:task",
                "maxConcurrency",1,"capabilities",caps),200);
        var claim = send(mvc,token,"/tasks/claim",Map.of("workerId",worker),200);
        assertThat(claim.path("taskId").asText()).isEqualTo(id);
        var lease = new GuardContract.Lease(worker,claim.path("attemptId").asText(),claim.path("leaseToken").asText());
        send(mvc,token,"/tasks/"+id+"/start",Map.of("workerId",worker,"leaseToken",lease.leaseToken()),200);
        String hash = "a".repeat(64);
        var first = new GuardContract.Begin(GuardContract.PROTOCOL,context.instanceId(),lease,"budget-first",
                GuardContract.Tool.MODEL,"workspace",".",hash,1);
        assertThat(send(mvc,token,"/tasks/"+id+"/operations/begin",first,200).path("execute").asBoolean()).isTrue();
        send(mvc,token,"/tasks/"+id+"/operations/finish",new GuardContract.Finish(lease,first.operationId(),
                "SUCCEEDED",hash,"model-receipt.json",new GuardContract.Usage(10,0,0)),200);
        var repeated = new GuardContract.Begin(GuardContract.PROTOCOL,context.instanceId(),lease,"budget-second",
                GuardContract.Tool.MODEL,"workspace",".",hash,1);
        assertThat(send(mvc,token,"/tasks/"+id+"/operations/begin",repeated,200).path("execute").asBoolean()).isFalse();
        send(mvc,token,"/tasks/"+id+"/fail",Map.of("workerId",worker,"leaseToken",lease.leaseToken(),
                "failureCategory","OUTPUT_INVALID"),200);
        var settled = guard.context(id).budgets().stream().filter(b -> "COST_MICROS".equals(b.get("dimension"))).findFirst().orElseThrow();
        assertThat(((Number)settled.get("used_value")).longValue()).isEqualTo(10);
        assertThat(((Number)settled.get("reserved_value")).longValue()).isZero();
        long version = work.get(new TaskId(id)).version();
        mvc.perform(post("/api/tasks/"+id+"/retry").session(browser).header("X-CSRF-Token",csrf).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("version",version,"reason","Retry after failure."))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());

        var second = mvc.perform(post("/api/tasks").session(browser).header("X-CSRF-Token",csrf).contentType("application/json")
                .content(json.writeValueAsString(Map.of("instruction","prepare a deliverable","workspace",true,"budget",budget))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        String source = json.readTree(second.getResponse().getContentAsString()).path("id").path("value").asText();
        var downstream = mvc.perform(post("/api/tasks").session(browser).header("X-CSRF-Token",csrf).contentType("application/json")
                .content(json.writeValueAsString(Map.of("instruction","Read the deliverable", "dependsOn",java.util.List.of(Map.of("value",source))))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        var dependent = new TaskId(json.readTree(downstream.getResponse().getContentAsString()).path("id").path("value").asText());
        assertThat(work.get(dependent).state().name()).isEqualTo("BLOCKED");
        var next = send(mvc,token,"/tasks/claim",Map.of("workerId",worker),200);
        assertThat(next.path("taskId").asText()).isEqualTo(source);
        var nextLease=new GuardContract.Lease(worker,next.path("attemptId").asText(),next.path("leaseToken").asText());
        send(mvc,token,"/tasks/"+source+"/start",Map.of("workerId",worker,"leaseToken",nextLease.leaseToken()),200);
        var step=new GuardContract.Begin(GuardContract.PROTOCOL,guard.context(source).instanceId(),nextLease,"budget-source",
                GuardContract.Tool.MODEL,"workspace",".",hash,1);
        assertThat(send(mvc,token,"/tasks/"+source+"/operations/begin",step,200).path("execute").asBoolean()).isTrue();
        send(mvc,token,"/tasks/"+source+"/operations/finish",new GuardContract.Finish(nextLease,step.operationId(),
                "SUCCEEDED",hash,"model-receipt.json",new GuardContract.Usage(10,0,0)),200);
        send(mvc,token,"/tasks/"+source+"/delivery",Map.of("lease",nextLease,"delivery",new GuardContract.Delivery(
                "workspace",null,null,java.util.List.of(),java.util.List.of(),java.util.List.of(),java.util.List.of(),
                guard.context(source).snapshot().references())),200);
        String manifest=".ai/handoffs/"+me.asu.aidev.authority.AuthorityRepository.hash(source)+"/"
                +me.asu.aidev.authority.AuthorityRepository.hash(nextLease.attemptId())+"/manifest.json";
        send(mvc,token,"/tasks/"+source+"/complete",Map.of("workerId",worker,"leaseToken",nextLease.leaseToken(),
                "report",Map.of("verdict","PASS","summary","Delivered."),
                "handoff",Map.of("manifest",manifest,"sha256",hash)),200);
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
        while (work.get(dependent).state().name().equals("BLOCKED") && System.nanoTime()<deadline) Thread.sleep(25);
        assertThat(work.get(dependent).state().name()).isEqualTo("READY");
    }

    private JsonNode send(MockMvc mvc,String token,String path,Object input,int status) throws Exception {
        var response = mvc.perform(post("/api/r1/worker-protocol/v1"+path).header("Authorization","Bearer "+token)
                .contentType("application/json").content(json.writeValueAsString(input))).andReturn().getResponse();
        assertThat(response.getStatus()).as(path+" "+response.getContentAsString()).isEqualTo(status);
        return json.readTree(response.getContentAsString());
    }
}
