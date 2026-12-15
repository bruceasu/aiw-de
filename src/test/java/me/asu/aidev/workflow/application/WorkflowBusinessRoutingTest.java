package me.asu.aidev.workflow.application;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import me.asu.aidev.goal.application.GoalAttachments;
import me.asu.aidev.goal.application.GoalImages;
import me.asu.aidev.goal.application.GoalMethod;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.AgentFactorySettings;
import me.asu.aidev.execution.config.FactoryTaskProfiles;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.domain.CompletionVerdict;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.execution.run.NativePlanOwners;
import me.asu.aidev.execution.tools.SharedToolAccess;
import me.asu.aidev.webconsole.security.WebConsoleSecurityInterceptor;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.worker.application.TeamMembers;
import me.asu.aidev.workflow.domain.WorkflowPlan;
import me.asu.aidev.workflow.port.WorkflowPlanRepository;
import me.asu.aidev.workflow.protocol.http.WorkflowConsole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WorkflowBusinessRoutingTest {
    @TempDir Path directory;
    WorkflowRuns runs;
    WorkflowPlanService plans;
    WorkTaskRepository tasks;
    JdbcTemplate jdbc;

    @BeforeEach @SuppressWarnings("unchecked") void setup() {
        jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve("workflow.db")));
        jdbc.execute("CREATE TABLE workflow_definition(id TEXT PRIMARY KEY,actor TEXT,version INTEGER,spec_json TEXT,updated_ms INTEGER)");
        jdbc.execute("CREATE TABLE workflow_execution(id TEXT PRIMARY KEY,definition_id TEXT,actor TEXT,version INTEGER,state TEXT,run_json TEXT,updated_ms INTEGER,request_id TEXT,request_digest TEXT)");
        jdbc.execute("CREATE TABLE flexible_workflow_plan(id TEXT PRIMARY KEY,spec_json TEXT)");
        var db=new AuthorityRepository(jdbc);
        var boundary=mock(AuthorityBoundary.class);
        when(boundary.human()).thenReturn("owner");
        var store=mock(WorkflowPlanRepository.class);
        var rows=new HashMap<String,WorkflowPlan>();
        doAnswer(call->{
            WorkflowPlan plan=call.getArgument(0);
            jdbc.update("INSERT INTO flexible_workflow_plan VALUES(?,?)",plan.id(),db.encode(plan.spec()));
            rows.put(plan.id(),plan);
            return null;
        }).when(store).insert(any());
        when(store.find(anyString())).thenAnswer(call->Optional.ofNullable(rows.get(call.<String>getArgument(0))));
        when(store.transition(anyString(),anyLong(),any(),any(),anyString(),anyString(),any())).thenAnswer(call->{
            WorkflowPlan plan=rows.get(call.<String>getArgument(0));
            WorkflowPlan.State state=call.getArgument(3);
            rows.put(plan.id(),new WorkflowPlan(plan.id(),state,plan.version()+1,plan.spec(),
                    plan.createdBy(),"owner",call.getArgument(5),plan.createdAt(),call.getArgument(6)));
            return true;
        });
        tasks=mock(WorkTaskRepository.class);
        plans=spy(new WorkflowPlanService(store,null,tasks,null,null,null,null));
        doNothing().when(plans).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
        var locations=mock(PlanLocations.class);
        when(locations.allocate(anyString(),isNull())).thenReturn(directory.toString());
        when(locations.executionStoreCapability()).thenReturn("handoff-store:test");
        ObjectProvider<WorkflowPlanService> provider=mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(plans);
        runs=new WorkflowRuns(db,boundary,store,provider,mock(NativePlanOwners.class),locations,tasks,null,null);
        ReflectionTestUtils.setField(runs,"team",mock(TeamMembers.class));
    }

    @Test void generatedSkillTrialHidesTheNewSampleAndPassesTheFullDraftToTheSecondTask() {
        ReflectionTestUtils.setField(runs,"skillFiles",mock(me.asu.aidev.execution.skills.SkillFiles.class));
        var run=runs.startSkillTrial("Reviewer","Check totals","Training input","Held-out input","Show the calculation");
        verify(plans).createWorkflowExecution(any(),eq(0),anyInt(),
                argThat(text->text.contains("Training input")&&!text.contains("Held-out input")),anySet(),anySet());

        String draft="---\nname: review-totals\ndescription: Check totals.\n---\n"
                +"Check each value.\n".repeat(60)+"Keep the final check.";
        runs.completed(finishedTask(run),new CompletionReport(CompletionVerdict.PASS,"```markdown\n"+draft+"\n```\nDraft ready."));
        verify(plans).createWorkflowExecution(any(),eq(1),anyInt(),
                argThat(text->text.contains("Held-out input")&&text.contains(draft)&&!text.contains("Training input")),anySet(),anySet());

        var invalid=runs.startSkillTrial("Reviewer","Check totals","Training input","Held-out input","Show the calculation");
        runs.completed(finishedTask(invalid),new CompletionReport(CompletionVerdict.PASS,"An incomplete draft"));
        verify(plans,times(1)).createWorkflowExecution(any(),eq(1),anyInt(),anyString(),anySet(),anySet());
        assertThat(jdbc.queryForObject("SELECT state FROM workflow_execution WHERE id=?",String.class,invalid.id)).isEqualTo("FAILED");
    }

    @Test void acceptedMethodUsesFreshInputForEachRun() {
        var method=GoalMethod.from(Map.of("name","Brief editor","purpose","Write a short report","inputs","Approved notes",
                "steps","Group by topic","output","Summary","checks","Check every claim","exceptions","Flag any missing notes"));
        var saved=runs.save(null,0,method.workflow());
        var first=runs.start("order-one",saved.id(),saved.version(),"First trial",null);
        var second=runs.start("order-two",saved.id(),saved.version(),"Second trial",null);
        assertThat(first.state).isEqualTo("WAITING_USER");
        assertThat(second.current).isEqualTo("input");
        verify(plans,never()).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());

        var a=runs.control(first.id,first.version,"answer","Alpha private material");
        var b=runs.control(second.id,second.version,"answer","Beta private material");
        assertThat(a.context).contains("Alpha private material").doesNotContain("Beta");
        assertThat(b.context).contains("Beta private material").doesNotContain("Alpha");
        runs.completed(finishedTask(b),new CompletionReport(CompletionVerdict.PASS,"Draft for Beta"));
        var waiting=runs.start("order-two",saved.id(),saved.version(),"Second trial",null);
        assertThat(waiting.state).isEqualTo("WAITING_USER");
        assertThat(waiting.current).isEqualTo("review");
        var correction=runs.control(waiting.id,waiting.version,"answer","Request changes");
        assertThat(correction.current).isEqualTo("changes");
        assertThat(correction.state).isEqualTo("WAITING_USER");
        var revised=runs.control(correction.id,correction.version,"answer","Include the missing topic");
        assertThat(revised.context).contains("Include the missing topic").doesNotContain("Alpha");
        runs.completed(finishedTask(revised),new CompletionReport(CompletionVerdict.PASS,"Updated report"));
        var finalCheck=runs.start("order-two",saved.id(),saved.version(),"Second trial",null);
        assertThat(runs.control(finalCheck.id,finalCheck.version,"answer","Accept").state).isEqualTo("COMPLETED");
        verify(plans,times(3)).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
    }

    @Test void knowledgeIsFrozenForOnlyOneExecutionAndCountsAgainstSourceLimits() {
        var method=GoalMethod.from(Map.of("name","Research","purpose","Summarize the records","inputs","This week",
                "steps","Read the facts","output","One page","checks","Cite versions","exceptions","Stop if missing"));
        var saved=runs.save(null,0,method.workflow());
        var material=new WorkflowRuns.Material("knowledge","KB doc_A","Confidential fact A",null);
        var ref=new WorkflowKnowledge.Ref("doc_A","rev_1",material.digest());
        var snapshot=new WorkflowKnowledge.Snapshot(ref,"A","2026-06-02T08:00:00Z","current",
                "kb.example/doc_A\nRevision: rev_1",material.content(),material);
        var first=runs.start("kb-a",saved.id(),saved.version(),"{}",null,List.of(),snapshot);
        var retry=runs.start("kb-a",saved.id(),saved.version(),"{}",null,List.of(),snapshot);
        assertThat(retry.id).isEqualTo(first.id);
        assertThat(retry.events).filteredOn(event->event.type().equals("KNOWLEDGE")).singleElement()
                .satisfies(event->assertThat(event.content()).contains("doc_A","rev_1",material.digest()).doesNotContain("Confidential"));
        assertThatThrownBy(()->runs.start("kb-a",saved.id(),saved.version(),"{}",null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("different content");
        assertThat(runs.definition(saved.id()).spec().sources()).isEmpty();
        var a=runs.control(first.id,first.version,"answer","For this week");
        assertThat(runs.sources(finishedTask(a))).containsExactly(material);
        verify(plans).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),
                argThat(caps->caps.contains("task-materials-v1")),anySet());

        var second=runs.start("kb-b",saved.id(),saved.version(),"{}",null);
        var b=runs.control(second.id,second.version,"answer","For next week");
        assertThat(runs.sources(finishedTask(b))).isEmpty();
        assertThat(b.events).noneMatch(event->event.type().equals("KNOWLEDGE"));
        var spec=method.workflow();
        var full=runs.save(null,0,new WorkflowRuns.Spec(spec.title(),spec.goal(),spec.entry(),spec.nodes(),
                java.util.Collections.nCopies(8,new WorkflowRuns.Material("knowledge","Shared","General",null))));
        assertThatThrownBy(()->runs.start("kb-full",full.id(),full.version(),"{}",null,List.of(),snapshot))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("eight");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_execution",Integer.class)).isEqualTo(2);
    }

    private static final String RECORDS="新版已完成内测\n客户尚未验收\n周三决定是否上线";

    private WorkflowRuns.Spec checkedBrief(List<WorkflowRuns.Node> nodes) {
        return new WorkflowRuns.Spec("Weekly brief","Summarize approved records",nodes.getFirst().key(),nodes,
                List.of(),List.of(),false,false,List.of(),Map.of(),true);
    }

    private List<WorkflowRuns.Node> briefSteps() {
        return GoalMethod.from(Map.of("name","Brief editor","purpose","Write a brief","inputs","This week",
                "steps","Read the facts","output","Three findings","checks","Check claims","exceptions","Stop if missing"))
                .workflow().nodes();
    }

    private String report(String version,String risk) {
        return new AuthorityRepository(jdbc).encode(Map.of("source",version,
                "progress",Map.of("text","内测完成","quote","新版已完成内测"),
                "risk",Map.of("text","等待客户","quote",risk),
                "decision",Map.of("text","决定上线时间","quote","周三决定是否上线")));
    }

    @Test void briefTrialsRejectUnsupportedEvidenceAndIncompleteJsonWithoutDispatch() {
        String version=AuthorityRepository.hash(RECORDS);
        String good=report(version,"客户尚未验收");
        assertThat(runs.checkBrief(RECORDS,"```json\n"+good+"\n```\n\nWorking directory: /tmp").passed()).isTrue();
        assertThat(runs.checkBrief("下周\n"+RECORDS,good).issue()).isEqualTo("source");
        assertThat(runs.checkBrief(RECORDS,report(version,"客户已经验收")).items())
                .extracting(WeeklyBrief.Item::issue).containsExactly("","quote","");
        assertThat(runs.checkBrief(RECORDS,report(version,"客")).items().get(1).issue()).isEqualTo("short");
        assertThat(runs.checkBrief(RECORDS,report(version,"a".repeat(401))).items().get(1).issue()).isEqualTo("format");
        assertThat(runs.checkBrief(RECORDS,"{\"source\":\""+version+"\"}").items())
                .extracting(WeeklyBrief.Item::issue).containsExactly("missing","missing","missing");
        for(String invalid:List.of("",good+" {}",good.replaceFirst("\\{","{\"source\":\"other\","),"null")) {
            assertThat(runs.checkBrief(RECORDS,invalid).issue()).isEqualTo("format");
        }
        for(String reason:List.of("permission","input"))
            assertThat(runs.checkBrief(RECORDS,"{\"blocked\":\""+reason+"\"}").issue()).isEqualTo(reason);
        assertThatThrownBy(()->runs.checkBrief(RECORDS,"x".repeat(8001))).isInstanceOf(IllegalArgumentException.class);
        verify(plans,never()).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_execution",Integer.class)).isZero();
    }

    private final WebConsoleSecurityService security=new WebConsoleSecurityService("owner","test-only");
    private final MockHttpSession session=new MockHttpSession();

    private org.springframework.test.web.servlet.MockMvc workflowConsole() {
        security.login(session);
        return MockMvcBuilders.standaloneSetup(new WorkflowConsole(runs,security))
                .addInterceptors(new WebConsoleSecurityInterceptor(security)).build();
    }

    @Test void briefTrialUsesOperatorSessionCsrfAndDoesNotCacheMaterial() throws Exception {
        var mvc=workflowConsole();
        var url="/api/r1/workflows/brief/check";
        var request=new AuthorityRepository(jdbc).encode(Map.of("input",RECORDS,"report",report(AuthorityRepository.hash(RECORDS),"客户尚未验收")));
        mvc.perform(post(url).secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(post(url).secure(true).session(session)).andExpect(status().isForbidden());
        mvc.perform(post(url).secure(true).session(session).header("X-CSRF-Token",security.ensureCsrf(session))
                .contentType("application/json").content(request)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.items[1].quote").value("客户尚未验收"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_execution",Integer.class)).isZero();
    }

    @Test void consoleSavesBothTheOriginalAndCheckedWorkflowShapes() throws Exception {
        var db=new AuthorityRepository(jdbc);
        var mvc=workflowConsole();
        var normal=new WorkflowRuns.Spec("Report","Write","input",briefSteps(),List.of());
        assertThat(db.encode(normal)).doesNotContain("checkBrief");
        for(var spec:List.of(normal,checkedBrief(briefSteps().subList(1,5)))) {
            // The editor omits unchecked options on new text steps.
            String body=db.encode(new WorkflowConsole.Save(null,0,spec))
                    .replace(",\"workspaceTools\":false","").replace(",\"autonomousShell\":false","");
            var response=mvc.perform(post("/api/r1/workflows/definitions").secure(true).session(session)
                    .header("X-CSRF-Token",security.ensureCsrf(session)).contentType("application/json").content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.spec.nodes[0].workspaceTools").value(false))
                    .andExpect(jsonPath("$.spec.autonomousShell").value(false));
            if(spec.checkBrief())response.andExpect(jsonPath("$.spec.checkBrief").value(true));
            else response.andExpect(jsonPath("$.spec.checkBrief").doesNotExist());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_execution",Integer.class)).isZero();
    }

    @Test void checkedBriefNeedsFreshInputAndOwnerReviewAndDisallowsTools() {
        var nodes=new java.util.ArrayList<>(briefSteps().subList(1,5));
        var saved=runs.save(null,0,checkedBrief(nodes));
        assertThat(runs.definition(saved.id()).spec().checkBrief()).isTrue();
        assertThatThrownBy(()->runs.start("empty",saved.id(),saved.version()," \n",null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("source");
        assertThatThrownBy(()->runs.start("short",saved.id(),saved.version(),"草稿？··",null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("four letters");
        assertThatThrownBy(()->runs.start("directory",saved.id(),saved.version(),RECORDS,"project"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("location");
        nodes.set(0,new WorkflowRuns.Node("work","Work",WorkflowRuns.Kind.TASK,"Prepare","review",null,null,
                WorkflowRuns.Assignment.GENERAL,List.of(),true));
        assertThatThrownBy(()->checkedBrief(nodes)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("text only");
        nodes.set(0,new WorkflowRuns.Node("work","Work",WorkflowRuns.Kind.TASK,"Prepare","review",null,null,
                WorkflowRuns.Assignment.GENERAL,List.of(),false,List.of(),null,null,null,List.of(),List.of(new SharedToolAccess.Ref("notify",1))));
        assertThatThrownBy(()->checkedBrief(nodes)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("text only");
        nodes.set(0,new WorkflowRuns.Node("work","Work",WorkflowRuns.Kind.TASK,"Prepare","done",null,null,
                WorkflowRuns.Assignment.GENERAL,List.of()));
        assertThatThrownBy(()->checkedBrief(nodes)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("owner review");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flexible_workflow_plan",Integer.class)).isZero();
        verify(plans,never()).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
    }

    @Test void workerPassWithInventedQuoteWaitsForRevisionThenRequiresOwnerAcceptance() {
        var saved=runs.save(null,0,checkedBrief(briefSteps()));
        var first=runs.start("week-a",saved.id(),saved.version(),RECORDS,null);
        String version=AuthorityRepository.hash(RECORDS);
        var work=runs.control(first.id,first.version,"answer","客户已经验收");
        verify(plans).createWorkflowExecution(any(),anyInt(),anyInt(),
                argThat(instruction->instruction.contains(version)),anySet(),anySet());
        var task=finishedTask(work);
        var invalid=new CompletionReport(CompletionVerdict.PASS,report(version,"客户已经验收"));
        runs.completed(task,invalid);
        runs.completed(task,invalid);
        var blocked=runs.start("week-a",saved.id(),saved.version(),RECORDS,null);
        assertThat(blocked.state).isEqualTo("WAITING_USER");
        assertThat(blocked.current).isEqualTo("changes");
        assertThat(blocked.completedTaskId).isNull();
        assertThat(blocked.events).extracting(WorkflowRuns.Event::type)
                .containsSubsequence("BRIEF_CHECK","DRAFT_RESULT","QUESTION").doesNotContain("RESULT");
        assertThat(blocked.events).filteredOn(e->e.type().equals("BRIEF_CHECK")).singleElement()
                .satisfies(e->assertThat(e.content()).contains("\"passed\":false","\"issue\":\"quote\""));
        for(String action:List.of("retry","accept-result"))
            assertThatThrownBy(()->runs.control(blocked.id,blocked.version,action,null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->runs.control(blocked.id,blocked.version,"answer"," ")).isInstanceOf(IllegalArgumentException.class);
        var revision=runs.control(blocked.id,blocked.version,"answer","Correct the risk from the original record");
        assertThatThrownBy(()->runs.control(blocked.id,blocked.version,"answer","Again")).isInstanceOf(IllegalStateException.class);
        runs.completed(finishedTask(revision),new CompletionReport(CompletionVerdict.PASS,report(version,"客户尚未验收")));
        var waiting=runs.start("week-a",saved.id(),saved.version(),RECORDS,null);
        assertThat(waiting.state).isEqualTo("WAITING_USER");
        assertThat(waiting.current).isEqualTo("review");
        assertThat(waiting.completedTaskId).isEqualTo(revision.taskId);
        assertThat(runs.control(waiting.id,waiting.version,"answer","Accept").state).isEqualTo("COMPLETED");
        verify(plans,times(2)).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());

        String updated=RECORDS+"\n另一客户的项目";
        var second=runs.start("week-b",saved.id(),saved.version(),updated,null);
        var other=runs.control(second.id,second.version,"answer","This week only");
        runs.completed(finishedTask(other),new CompletionReport(CompletionVerdict.PASS,report(version,"客户尚未验收")));
        var stale=runs.start("week-b",saved.id(),saved.version(),updated,null);
        assertThat(stale.current).isEqualTo("changes");
        assertThat(stale.events).filteredOn(e->e.type().equals("BRIEF_CHECK")).singleElement()
                .satisfies(e->assertThat(e.content()).contains("\"issue\":\"source\""));
    }

    @Test void firstPilotKeepsTheRiskUnconfirmedUntilOwnerReviewsTheCorrectedBrief() {
        String progress="P-17 已完成 8 项检查中的 6 项，余下 2 项排到下一期。";
        String risk="P-21 交货延迟两天，客户尚未确认新的到货日期。";
        String decision="P-33 拟于周四决定是否缩小本期交付范围。";
        String input=String.join("\n",progress,risk,decision);
        var db=new AuthorityRepository(jdbc);
        var findings=new HashMap<String,Object>();
        findings.put("source",AuthorityRepository.hash(input));
        findings.put("progress",Map.of("text","检查已完成 6/8，余下 2 项排到下一期。","quote",progress));
        findings.put("risk",Map.of("text","交货延迟两天，新的到货日期已确认。","quote",risk));
        findings.put("decision",Map.of("text","拟于周四决定是否缩小交付范围。","quote",decision));
        var definition=runs.save(null,0,checkedBrief(briefSteps().subList(1,5)));
        var initial=runs.start("first-pilot",definition.id(),definition.version(),input,null);
        runs.completed(finishedTask(initial),new CompletionReport(CompletionVerdict.PASS,db.encode(findings)));
        var review=runs.start("first-pilot",definition.id(),definition.version(),input,null);
        assertThat(review.current).isEqualTo("review");
        assertThat(review.events).filteredOn(e->e.type().equals("BRIEF_CHECK")).singleElement()
                .satisfies(e->assertThat(e.content()).contains("\"passed\":true"));
        // A real quote can still be misread. Only an owner decision may accept the brief.
        assertThat(review.state).isEqualTo("WAITING_USER");
        var correction=runs.control(review.id,review.version,"answer","Request changes");
        var redo=runs.control(correction.id,correction.version,"answer","The delivery date is still unconfirmed.");
        findings.put("risk",Map.of("text","交货延迟两天，新的到货日期仍待确认。","quote",risk));
        runs.completed(finishedTask(redo),new CompletionReport(CompletionVerdict.PASS,db.encode(findings)));
        var revised=runs.start("first-pilot",definition.id(),definition.version(),input,null);
        assertThat(revised.completedTaskId).isEqualTo(redo.taskId);
        var accepted=runs.control(revised.id,revised.version,"answer","Accept");
        assertThat(accepted.state).isEqualTo("COMPLETED");
        assertThat(accepted.events).filteredOn(e->e.type().equals("BRIEF_CHECK")).hasSize(2);
        verify(plans,times(2)).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
    }

    @Test void resumingChecksOnlyThePinnedKnowledgeBodyAndExcludesHeadersAndNotes() {
        var saved=runs.save(null,0,checkedBrief(briefSteps().subList(1,5)));
        var material=new WorkflowRuns.Material("knowledge","KB doc","Use as reference\nRevision: rev_1\n\n"+RECORDS,null);
        var ref=new WorkflowKnowledge.Ref("doc","rev_1",material.digest());
        var snapshot=new WorkflowKnowledge.Snapshot(ref,"A","2026-06-02T08:00:00Z","current","Revision: rev_1",RECORDS,material);
        var run=runs.start("kb-week",saved.id(),saved.version(),"客户已经验收",null,List.of(),snapshot);
        String sourceId="knowledge-"+material.digest();
        assertThat(WeeklyBrief.source(run)).isEqualTo(new WeeklyBrief(sourceId,RECORDS));
        verify(plans).createWorkflowExecution(any(),anyInt(),anyInt(),argThat(text->text.contains(sourceId)
                &&text.contains("sourceId")&&!text.contains("Report what is done")),anySet(),anySet());
        var paused=runs.control(run.id,run.version,"pause",null);
        var task=finishedTask(run);
        var attempts=mock(ExecutionAttemptRepository.class);
        ReflectionTestUtils.setField(runs,"attempts",attempts);
        var invalid=new CompletionReport(CompletionVerdict.PASS,report(sourceId,"Revision: rev_1"));
        when(attempts.findCompletionReport(task.id())).thenReturn(Optional.of(invalid));
        runs.completed(task,invalid);
        var stopped=runs.control(paused.id,paused.version,"resume",null);
        assertThat(stopped.state).isEqualTo("WAITING_USER");
        assertThat(stopped.current).isEqualTo("changes");
        assertThat(stopped.events).extracting(WorkflowRuns.Event::type)
                .containsSubsequence("RESUMED","BRIEF_CHECK","DRAFT_RESULT","QUESTION").doesNotContain("RESULT");
        assertThat(stopped.events).filteredOn(e->e.type().equals("BRIEF_CHECK")).singleElement()
                .satisfies(e->assertThat(e.content()).contains("\"issue\":\"quote\""));
        var revision=runs.control(stopped.id,stopped.version,"answer","Check the document body");
        runs.completed(finishedTask(revision),new CompletionReport(CompletionVerdict.PASS,report(sourceId,"客户尚未验收")));
        var waiting=runs.start("kb-week",saved.id(),saved.version(),"客户已经验收",null,List.of(),snapshot);
        assertThat(waiting.current).isEqualTo("review");
        assertThat(waiting.state).isEqualTo("WAITING_USER");
        verify(plans,times(2)).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
    }

    @Test void oneScheduledOccurrenceReplaysItsTaskAndResultAndTheNextDayStartsNewWork() {
        jdbc.execute("CREATE TABLE workflow_schedule(id TEXT PRIMARY KEY,actor TEXT,state TEXT,next_ms INTEGER,spec_json TEXT)");
        long due=Instant.parse("2025-01-06T00:00:00Z").toEpochMilli();
        var spec=new WorkflowRuns.Spec("Report","Write a report","write",List.of(
                new WorkflowRuns.Node("write","Write",WorkflowRuns.Kind.TASK,"Summarize the week","end",Map.of(),null,WorkflowRuns.Assignment.GENERAL,List.of()),
                new WorkflowRuns.Node("end","End",WorkflowRuns.Kind.END,"",null,Map.of(),null,null,List.of())),List.of());
        jdbc.update("INSERT INTO workflow_schedule VALUES('daily','owner','ACTIVE',?,?)",due,new AuthorityRepository(jdbc).encode(spec));
        var first=runs.startScheduled("daily",due);
        assertThat(runs.startScheduled("daily",due).taskId).isEqualTo(first.taskId);
        runs.completed(finishedTask(first),new CompletionReport(CompletionVerdict.PASS,"Report version 1"));
        var replay=runs.startScheduled("daily",due);
        assertThat(replay.id).isEqualTo(first.id);
        assertThat(replay.state).isEqualTo("COMPLETED");
        assertThat(replay.events).filteredOn(event->event.type().equals("RESULT"))
                .extracting(WorkflowRuns.Event::content).containsExactly("Report version 1");
        verify(plans).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());

        long next=WorkflowSchedules.next("DAILY","Asia/Tokyo","09:00",1,due);
        jdbc.update("UPDATE workflow_schedule SET next_ms=?",next);
        assertThat(runs.startScheduled("daily",next).id).isNotEqualTo(first.id);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_execution",Integer.class)).isEqualTo(2);
    }

    @Test void simpleTaskDispatchesOneTaskAndCompletesWithoutAnEndNode() {
        var run=runs.simple("request-1","Create the requested deliverable",null,null,WorkflowRuns.Assignment.GENERAL,List.of(),List.of());
        assertThat(run.spec.simpleTask()).isTrue();
        assertThat(run.spec.nodes()).extracting(WorkflowRuns.Node::kind).containsExactly(WorkflowRuns.Kind.TASK);
        var plan=plans.get(run.id);
        verify(plans).createWorkflowExecution(eq(plan),eq(0),eq(1),
                argThat(instruction->!instruction.contains("workflow node")),eq(Set.of()),eq(Set.of()));
        var finished=finishedTask(run);
        runs.completed(finished,new CompletionReport(CompletionVerdict.PASS,"Actual result"));
        var replay=runs.simple("request-1","Create the requested deliverable",null,null,WorkflowRuns.Assignment.GENERAL,List.of(),List.of());
        assertThat(replay.id).isEqualTo(run.id);
        assertThat(replay.state).isEqualTo("COMPLETED");
        assertThat(replay.current).isEqualTo("task");
        assertThat(replay.events).extracting(WorkflowRuns.Event::type).containsSubsequence("DISPATCHED","RESULT","COMPLETED");
        verify(plans,times(1)).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
    }

    @Test void pictureHandoffAndQueuedSupplementFreezeTheBytesForOnlyTheirOwnTask() {
        jdbc.execute("CREATE TABLE workflow_task_images(task_id TEXT PRIMARY KEY,images_json TEXT NOT NULL)");
        String png="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jk1sAAAAASUVORK5CYII=";
        var image=new GoalImages.Image("screenshot","image/png",GoalAttachments.hash(java.util.Base64.getDecoder().decode(png)),png);
        var run=runs.simpleWithImages("image-start","Read the screenshot",null,null,WorkflowRuns.Assignment.GENERAL,
                List.of(),List.of(),false,List.of(),false,null,List.of(),null,List.of(),List.of(image));
        var task=new WorkTask(new TaskId(run.taskId),TaskType.EXTERNAL_WORK,TaskState.READY,"flexible-plan",run.id,
                Set.of(GoalImages.CAPABILITY),"general-work","Read the screenshot",null,null,TaskPriority.NORMAL,1,Instant.EPOCH,Instant.EPOCH);
        assertThat(runs.images(task)).containsExactly(image);
        assertThat(run.events).allSatisfy(e->assertThat(e.content()).doesNotContain(png));
        verify(plans).createWorkflowExecution(any(),anyInt(),anyInt(),argThat(s->!s.contains(png)),eq(Set.of(GoalImages.CAPABILITY)),eq(Set.of()));
        assertThatThrownBy(()->runs.simple("image-start","Read the screenshot",null,null,WorkflowRuns.Assignment.GENERAL,List.of(),List.of()))
                .isInstanceOf(IllegalStateException.class);

        var other=runs.simple("text-start","Review",null,null,WorkflowRuns.Assignment.GENERAL,List.of(),List.of());
        var waiting=new WorkTask(new TaskId(other.taskId),TaskType.EXTERNAL_WORK,TaskState.READY,"flexible-plan",other.id,
                Set.of(),"general-work","Review",null,null,TaskPriority.NORMAL,1,Instant.EPOCH,Instant.EPOCH);
        assertThat(runs.images(waiting)).isEmpty();
        when(tasks.find(waiting.id())).thenReturn(Optional.of(waiting));
        doReturn(List.of(waiting)).when(plans).effectiveSteps(other.id);
        when(tasks.cancelInactive(eq(waiting.id()),eq(TaskState.READY),any())).thenReturn(true);
        var updated=runs.supplement(other.id,"extra","","CONTEXT",List.of(image));
        assertThat(updated.taskId).isNotEqualTo(other.taskId);
        assertThat(updated.inputs.getFirst().state).isEqualTo("CONTEXT");
        assertThat(updated.context).doesNotContain(png);
        assertThat(jdbc.queryForObject("SELECT images_json FROM workflow_task_images WHERE task_id=?",String.class,updated.taskId)).contains(png);
        assertThat(runs.supplement(other.id,"extra","","CONTEXT",List.of(image)).taskId).isEqualTo(updated.taskId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_task_images",Integer.class)).isEqualTo(2);
    }

    @Test void theSameBusinessWorkflowCanTakeBothRoutesWithoutDispatchingAWorkerTask() {
        var rule=new WorkflowRuns.Node("receipt","Check receipt",WorkflowRuns.Kind.RULE,"",null,
                Map.of("match","confirm","otherwise","missing"),null,null,List.of(),false,List.of(),null,
                new WorkflowRuns.FieldRule("INPUT","hasReceipt","true"));
        var question=new WorkflowRuns.Node("confirm","Confirm intake",WorkflowRuns.Kind.ASK,"Accept the request?",null,
                Map.of("accept","accepted","reject","missing"),null,null,List.of());
        var accepted=new WorkflowRuns.Node("accepted","Accepted",WorkflowRuns.Kind.END,"",null,Map.of(),null,null,List.of());
        var missing=new WorkflowRuns.Node("missing","Missing or declined",WorkflowRuns.Kind.END,"",null,Map.of(),null,null,List.of());
        var spec=new WorkflowRuns.Spec("Intake","Check the application",rule.key(),List.of(rule,question,accepted,missing),List.of());
        var definition=runs.save(null,0,spec);

        var waiting=runs.start("match",definition.id(),definition.version(),"{\"hasReceipt\":true}",null);
        assertThat(waiting.state).isEqualTo("WAITING_USER");
        assertThat(waiting.current).isEqualTo("confirm");
        assertThatThrownBy(()->plans.copy(waiting.id,"owner")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported role");
        var confirmed=runs.control(waiting.id,waiting.version,"answer","accept");
        assertThat(confirmed.current).isEqualTo("accepted");
        assertThat(confirmed.state).isEqualTo("COMPLETED");

        var other=runs.start("miss",definition.id(),definition.version(),"{\"hasReceipt\":false}",null);
        assertThat(other.current).isEqualTo("missing");
        assertThat(other.state).isEqualTo("COMPLETED");
        var invalid=runs.start("invalid",definition.id(),definition.version(),"{\"hasReceipt\":true} extra",null);
        assertThat(invalid.state).isEqualTo("FAILED");
        assertThat(invalid.events.getLast().content()).contains("JSON object");
        verify(plans,never()).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
        verifyNoInteractions(tasks);
    }

    @Test void aBusinessRuleCanReadFencedJsonFromAnAgentHandoff() {
        var task=new WorkflowRuns.Node("extract","Extract fields",WorkflowRuns.Kind.TASK,"Return a JSON object","check",
                Map.of(),null,WorkflowRuns.Assignment.GENERAL,List.of());
        var rule=new WorkflowRuns.Node("check","Check status",WorkflowRuns.Kind.RULE,"",null,
                Map.of("match","accepted","otherwise","missing"),null,null,List.of(),false,List.of(),null,
                new WorkflowRuns.FieldRule("TASK_RESULT","status","approved"));
        var accepted=new WorkflowRuns.Node("accepted","Accepted",WorkflowRuns.Kind.END,"",null,Map.of(),null,null,List.of());
        var missing=new WorkflowRuns.Node("missing","Missing",WorkflowRuns.Kind.END,"",null,Map.of(),null,null,List.of());
        var definition=runs.save(null,0,new WorkflowRuns.Spec("Intake","Check the application",task.key(),
                List.of(task,rule,accepted,missing),List.of()));
        var run=runs.start("agent",definition.id(),definition.version(),"Request",null);
        runs.completed(finishedTask(run),new CompletionReport(CompletionVerdict.PASS,
                "```json\r\n{\"status\":\"approved\"}\r\n```\n\nWorking directory: D:/work"));
        var result=runs.start("agent",definition.id(),definition.version(),"Request",null);
        assertThat(result.state).isEqualTo("COMPLETED");
        assertThat(result.current).isEqualTo("accepted");
        verify(plans,times(1)).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
    }

    @Test void workflowWaitsForManagerDecisionAndOnlyDispatchesTheCurrentSelection() {
        var profiles=mock(FactoryTaskProfiles.class);
        var fixed=new AgentFactorySettings.RuntimeProfile("precise",2,true,
                new AgentFactorySettings.Settings("openai-agents","example","default",true,"python","",""));
        when(profiles.resolve("precise")).thenReturn(fixed);
        ReflectionTestUtils.setField(runs,"runtimeProfiles",profiles);
        var check=new WorkflowRuns.Node("check","Check receipt",WorkflowRuns.Kind.TASK,"Check the receipt","end",
                Map.of(),null,null,List.of(),false,List.of(),null,null,null,List.of("quick","precise"));
        var end=new WorkflowRuns.Node("end","End",WorkflowRuns.Kind.END,"",null,Map.of(),null,null,List.of());
        var definition=runs.save(null,0,new WorkflowRuns.Spec("Intake","Check the application",check.key(),List.of(check,end),List.of()));
        var run=runs.start("manager",definition.id(),definition.version(),"Private input",null);
        var request=runs.pendingProfile(run.id);
        assertThat(request.input().candidates()).containsExactly("quick","precise");
        assertThat(request.input().task()).contains("Check the receipt").doesNotContain("Private input");
        verify(plans,never()).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());

        runs.finishProfile(run.id,request.version(),null,"Invalid result");
        var failed=runs.start("manager",definition.id(),definition.version(),"Private input",null);
        assertThat(failed.state).isEqualTo("FAILED");
        assertThat(failed.events.getLast().type()).isEqualTo("MANAGER_MODEL_FAILED");
        var resumed=runs.control(failed.id,failed.version,"retry",null);
        var selected=new ManagerProfileSelection.Result("result","precise",2,"Fits");
        runs.finishProfile(run.id,request.version(),selected,null);
        verify(profiles).requireRegistered(Set.of("quick","precise"));
        verify(profiles,never()).resolve(any());
        verify(profiles,never()).bind(any(),any());
        verify(plans,never()).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),anySet(),anySet());
        runs.finishProfile(run.id,resumed.version,selected,null);
        var active=runs.start("manager",definition.id(),definition.version(),"Private input",null);
        assertThat(active.state).isEqualTo("RUNNING");
        verify(profiles).bind(active.taskId,fixed);
        verify(plans).createWorkflowExecution(any(),anyInt(),anyInt(),anyString(),eq(Set.of("handoff-store:test")),eq(Set.of()));
    }

    @Test void automaticRecoveryRequiresTheFirstSettledRateLimitAndRecordsOnlyOneRetry() {
        var run=runs.simple("rate-limit","Read the available material",null,null,WorkflowRuns.Assignment.GENERAL,List.of(),List.of());
        var task=new WorkTask(new TaskId(run.taskId),TaskType.EXTERNAL_WORK,TaskState.FAILED,"flexible-plan",run.id,
                Set.of("general-work"),"general-work","Read material",null,null,TaskPriority.NORMAL,1,Instant.EPOCH,Instant.EPOCH);
        when(tasks.find(task.id())).thenReturn(Optional.of(task));
        when(tasks.retryFailed(eq(task.id()),any())).thenReturn(true);
        jdbc.execute("CREATE TABLE work_task(id TEXT PRIMARY KEY,subject_id TEXT,attempt_no INTEGER,lease_token TEXT)");
        jdbc.execute("CREATE TABLE execution_attempt(id TEXT PRIMARY KEY,task_id TEXT,attempt_no INTEGER,state TEXT,termination_reason TEXT,finished_at_epoch_ms BIGINT,stop_requested_at_epoch_ms BIGINT)");
        jdbc.execute("CREATE TABLE execution_operation(attempt_id TEXT)");
        jdbc.execute("CREATE TABLE work_task_control_event(task_id TEXT,action TEXT)");
        jdbc.execute("CREATE TABLE web_console_plan_archive(plan_id TEXT)");
        jdbc.update("INSERT INTO work_task VALUES(?,?,1,NULL)",run.taskId,run.id);
        jdbc.update("INSERT INTO execution_attempt VALUES('attempt',?,1,'FAILED','MODEL_API_RATE_LIMIT',1,NULL)",run.taskId);
        jdbc.update("INSERT INTO execution_operation VALUES('attempt')");
        assertThat(runs.recoverModelRateLimit(run.id,run.taskId,"attempt")).isFalse();
        jdbc.update("DELETE FROM execution_operation WHERE attempt_id='attempt'");
        doAnswer(call->{jdbc.update("INSERT INTO work_task_control_event VALUES(?,?)",run.taskId,call.<String>getArgument(3));return null;})
                .when(tasks).recordControlEvent(anyString(),eq(task.id()),eq("attempt"),anyString(),anyString(),anyString(),anyBoolean(),any());
        assertThat(runs.recoverModelRateLimit(run.id,run.taskId,"attempt")).isTrue();
        assertThat(runs.recoverModelRateLimit(run.id,run.taskId,"attempt")).isFalse();
        verify(tasks,times(1)).retryFailed(eq(task.id()),any());
    }

    private WorkTask finishedTask(WorkflowRuns.Run run) {
        var finished=new WorkTask(new TaskId(run.taskId),TaskType.EXTERNAL_WORK,TaskState.COMPLETED,"flexible-plan",run.id,
                Set.of("general-work"),"general-work","Execute",1,null,null,TaskPriority.NORMAL,0,Instant.EPOCH,Instant.EPOCH);
        when(tasks.find(finished.id())).thenReturn(Optional.of(finished));
        doReturn(List.of(finished)).when(plans).effectiveSteps(run.id);
        return finished;
    }
}
