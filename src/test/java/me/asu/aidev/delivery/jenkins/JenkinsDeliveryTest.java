package me.asu.aidev.delivery.jenkins;

import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.workflow.application.WorkflowRuns;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JenkinsDeliveryTest {
    private static final String OWNER = "web:pilot";
    private static final String TASK = "FP-pilot";
    private static final String JOB = "qa-delivery";
    private static final String SHA = "a".repeat(40);
    private static final String URL = "http://127.0.0.1:8181/jenkins/job/QA/job/qa-delivery/";
    private SingleConnectionDataSource data;
    private JdbcTemplate jdbc;
    private JenkinsClient remote;
    private JenkinsClient contract;
    private JenkinsDelivery delivery;

    @BeforeEach void setup() {
        data = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        jdbc = new JdbcTemplate(data);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(data);
        jdbc.update("""
                INSERT INTO workflow_execution(id, actor, version, state, run_json, updated_ms, request_id, request_digest)
                VALUES (?, ?, 0, 'COMPLETED', '{}', 0, 'request', 'digest')
                """, TASK, OWNER);
        contract = new JenkinsClient(new AuthorityRepository(jdbc), "http://127.0.0.1:8181/jenkins",
                "test", "token", "QA", "https://git.example.test/demo.git", "main", "Jenkinsfile", "");
        remote = mock(JenkinsClient.class);
        when(remote.enabled()).thenReturn(true);
        when(remote.key()).thenReturn(contract.key());
        when(remote.jobUrl(JOB)).thenReturn(contract.jobUrl(JOB));
        delivery = new JenkinsDelivery(jdbc, remote, mock(WorkflowRuns.class), new DataSourceTransactionManager(data));
    }

    @AfterEach void closeDatabase() { data.destroy(); }

    @Test void successfulBuildRemainsUnverifiedUntilTheExactVersionAndEvidenceAreRecorded() throws Exception {
        doReturn(jobInfo("")).when(remote).jobInfo(JOB);
        when(remote.trigger(eq(JOB), eq(SHA), anyString())).thenReturn(new JenkinsClient.Response(201, "/jenkins/queue/item/61/", null));
        when(remote.queueId(any())).thenAnswer(call -> contract.queueId(call.getArgument(0)));
        doReturn(Map.of("id", 61, "task", Map.of("url", URL), "executable", Map.of("number", 7))).when(remote).queue(61);
        when(remote.matchesJob(URL, JOB)).thenReturn(true);
        useParameterVerification();
        String request = newId();
        delivery.register(OWNER, JOB);
        var started = delivery.build(OWNER, request, JOB, TASK, SHA);
        doReturn(buildInfo(started.id())).when(remote).build(JOB, 7);
        assertEquals("QUEUED", started.state());
        assertEquals(started.id(), delivery.build(OWNER, request, JOB, TASK, SHA).id());
        assertThrows(IllegalStateException.class, () -> delivery.build(OWNER, newId(), JOB, TASK, SHA));
        assertThrows(NoSuchElementException.class, () -> delivery.refresh("web:other", started.id()));
        var built = delivery.refresh(OWNER, started.id());
        assertEquals("BUILD_SUCCEEDED", built.state());
        assertEquals(7L, built.buildNumber());
        assertThrows(IllegalStateException.class, () -> delivery.verifyDeployment(OWNER, built.id(), "b".repeat(40), "test probe"));
        assertEquals("DEPLOYMENT_VERIFIED", delivery.verifyDeployment(OWNER, built.id(), SHA, "qa status and version check").state());
        verify(remote, times(1)).trigger(JOB, SHA, started.id());
    }

    @Test void creationBindsOnlyTheMatchingJobAndDoesNotTriggerABuild() throws Exception {
        var marker = new AtomicReference<String>();
        when(remote.jobInfo(JOB)).thenAnswer(call -> marker.get() == null ? null : jobInfo(marker.get()));
        when(remote.create(eq(JOB), anyString())).thenAnswer(call -> {
            marker.set(call.getArgument(1));
            return new JenkinsClient.Response(200, null, null);
        });
        String request = newId();
        var created = delivery.create(OWNER, request, JOB);
        assertEquals("CREATED", created.state());
        assertEquals(List.of(JOB), delivery.targets(OWNER));
        assertEquals(created.id(), delivery.create(OWNER, request, JOB).id());
        assertEquals("REJECTED", delivery.create(OWNER, newId(), JOB).state());
        verify(remote, times(1)).create(eq(JOB), anyString());
        verify(remote, never()).trigger(anyString(), anyString(), anyString());
    }

    @Test void missingTriggerResponseKeepsItsRequestWithoutRetrying() throws Exception {
        doReturn(jobInfo("")).when(remote).jobInfo(JOB);
        when(remote.trigger(eq(JOB), eq(SHA), anyString())).thenThrow(new IOException("simulated connection loss"));
        delivery.register(OWNER, JOB);
        String request = newId();
        var lost = delivery.build(OWNER, request, JOB, TASK, SHA);
        assertEquals("UNKNOWN", lost.state());
        assertEquals("UNKNOWN", delivery.refresh(OWNER, lost.id()).state());
        assertEquals(lost.id(), delivery.build(OWNER, request, JOB, TASK, SHA).id());
        assertThrows(IllegalStateException.class, () -> delivery.build(OWNER, newId(), JOB, TASK, SHA));
        verify(remote, times(1)).trigger(JOB, SHA, lost.id());
        doReturn(Map.of("id", 61, "task", Map.of("url", URL), "executable", Map.of("number", 7))).when(remote).queue(61);
        when(remote.matchesJob(URL, JOB)).thenReturn(true);
        doReturn(buildInfo(newId())).when(remote).build(JOB, 7);
        useParameterVerification();
        assertThrows(IllegalStateException.class, () -> delivery.recoverQueue(OWNER, lost.id(), 61));
        assertEquals("NO_EFFECT", delivery.confirmNoEffect(OWNER, lost.id(), "Checked original Job and queue").state());
    }

    @Test void anOldTimestampDoesNotReleaseAnActiveSender() throws Exception {
        doReturn(jobInfo("")).when(remote).jobInfo(JOB);
        delivery.register(OWNER, JOB);
        when(remote.trigger(eq(JOB), eq(SHA), anyString())).thenAnswer(call -> {
            String operation = call.getArgument(2);
            Long timestamp = jdbc.queryForObject("SELECT updated_ms FROM jenkins_delivery_operation WHERE id=?", Long.class, operation);
            jdbc.update("UPDATE jenkins_delivery_operation SET updated_ms=? WHERE id=?", timestamp - 120_000L, operation);
            try {
                assertEquals("SUBMITTING", delivery.refresh(OWNER, operation).state());
                assertThrows(IllegalStateException.class, () -> delivery.confirmNoEffect(OWNER, operation, "queue empty"));
                assertThrows(IllegalStateException.class, () -> delivery.build(OWNER, newId(), JOB, TASK, SHA));
            } finally {
                jdbc.update("UPDATE jenkins_delivery_operation SET updated_ms=? WHERE id=?", timestamp, operation);
            }
            throw new IOException("simulated connection loss");
        });
        assertEquals("UNKNOWN", delivery.build(OWNER, newId(), JOB, TASK, SHA).state());
    }

    @Test void queueReceiptMustIdentifyTheConfiguredJenkinsQueue() {
        assertEquals(61L, contract.queueId(new JenkinsClient.Response(303, "/jenkins/queue/item/61/", null)));
        assertNull(contract.queueId(new JenkinsClient.Response(303, "https://other.example/jenkins/queue/item/61/", null)));
        assertNull(contract.queueId(new JenkinsClient.Response(201, "/other/queue/item/61/", null)));
        assertNull(contract.queueId(new JenkinsClient.Response(302, "/jenkins/queue/item/61/", null)));
    }

    private static String newId() { return UUID.randomUUID().toString(); }

    private void useParameterVerification() {
        when(remote.matchesOperation(anyMap(), eq(SHA), anyString())).thenAnswer(
                call -> contract.matchesOperation(call.getArgument(0), SHA, call.getArgument(2)));
    }

    private static Map<String, Object> jobInfo(String description) {
        return Map.of("name", JOB, "description", description, "property", List.of(Map.of("parameterDefinitions", List.of(
                Map.of("name", "RELEASE_REF"), Map.of("name", "AIW_OPERATION_ID")))));
    }

    private static Map<String, Object> buildInfo(String operation) {
        return Map.of("number", 7, "queueId", 61, "building", false, "result", "SUCCESS",
                "actions", List.of(Map.of("parameters", List.of(Map.of("name", "RELEASE_REF", "value", SHA),
                        Map.of("name", "AIW_OPERATION_ID", "value", operation)))));
    }
}
