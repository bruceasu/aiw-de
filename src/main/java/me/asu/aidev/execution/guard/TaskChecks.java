package me.asu.aidev.execution.guard;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Verifies Worker check reports against the guarded operation receipt for the same attempt. */
public final class TaskChecks {
    public static final String CAPABILITY = "required-command-checks-v1";
    public static final String AUTOMATIC_CAPABILITY = "preauthorized-command-checks-v1";

    public enum ApprovalMode {
        ALWAYS, RISK, NEVER;

        public List<String> automaticCommands(List<GuardContract.Command> commands) {
            return commands.stream().filter(command -> this == NEVER || this == RISK && versionQuery(command.argv()))
                    .map(GuardContract.Command::id).toList();
        }

        private static boolean versionQuery(List<String> argv) {
            return argv.size() == 2 && switch (argv.getFirst()) {
                case "python", "git", "rg", "node" -> "--version".equals(argv.get(1));
                case "java" -> "-version".equals(argv.get(1));
                default -> false;
            };
        }
    }

    private TaskChecks() {}

    public record CheckResult(String id,String status,Integer exitCode,String operationId,String outputDigest) {}

    public static List<CheckResult> read(JdbcTemplate jdbc,String taskId,String attemptId,List<String> ids) {
        return read(jdbc,taskId,attemptId,ids,false);
    }

    public static List<CheckResult> readTask(JdbcTemplate jdbc,String taskId,String attemptId,List<String> ids) {
        return read(jdbc,taskId,attemptId,ids,true);
    }

    private static List<CheckResult> read(JdbcTemplate jdbc,String taskId,String attemptId,List<String> ids,
                                         boolean verifyFreshness) {
        if(ids.isEmpty())return List.of();
        var recorded=new java.util.HashMap<String,CheckResult>();
        if(attemptId!=null) {
            var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
            for(String raw:jdbc.queryForList("SELECT delivery_json FROM execution_delivery WHERE task_id=? AND attempt_id=?",String.class,taskId,attemptId)) {
                try {
                    var delivery=mapper.readTree(raw);
                    for(var line:delivery.path("commandsRun")) {
                        var entry=mapper.readTree(line.asText());
                        if(entry==null)continue;
                        String id=entry.path("commandId").asText(), state=entry.path("checkStatus").asText();
                        if(!ids.contains(id)||!java.util.Set.of("passed","failed","stale").contains(state)||!entry.path("exitCode").isIntegralNumber())continue;
                        int exitCode=entry.path("exitCode").intValue();
                        if((state.equals("passed")&&exitCode!=0)||(state.equals("failed")&&exitCode==0))continue;
                        String operation=entry.path("operationId").asText(), digest=entry.path("outputDigest").asText();
                        if(operation.isBlank()||!digest.matches("[0-9a-f]{64}"))continue;
                        if(!Boolean.TRUE.equals(jdbc.queryForObject("""
                                SELECT EXISTS(SELECT 1 FROM execution_operation WHERE task_id=? AND attempt_id=?
                                    AND operation_id=? AND tool_id='COMMAND' AND resource=? AND state=? AND result_digest=?)
                                """,Boolean.class,taskId,attemptId,operation,id,exitCode==0?"SUCCEEDED":"FAILED",digest)))continue;
                        if (verifyFreshness && state.equals("passed") && !fresh(jdbc,operation,ids)) state="stale";
                        recorded.put(id,new CheckResult(id,switch(state) {
                            case "passed" -> "Check passed";
                            case "failed" -> "Check failed";
                            default -> "Check needs rerun";
                        },exitCode,operation,digest));
                    }
                    for(var line:delivery.path("checksNotRun"))if(ids.contains(line.asText()))
                        recorded.putIfAbsent(line.asText(),new CheckResult(line.asText(),"Check not run",null,null,null));
                } catch(com.fasterxml.jackson.core.JsonProcessingException ignored) { /* Unreadable evidence stays unrecorded. */ }
            }
        }
        return ids.stream().map(id->recorded.getOrDefault(id,new CheckResult(id,"Not recorded",null,null,null))).toList();
    }

    private static boolean fresh(JdbcTemplate jdbc,String operation,List<String> ids) {
        var changes = jdbc.queryForList("""
                SELECT later.tool_id,later.resource,receipt.resource AS check_id FROM execution_operation receipt
                JOIN execution_operation later ON later.attempt_id=receipt.attempt_id
                 AND later.operation_id<>receipt.operation_id AND later.started_ms>=receipt.finished_ms
                 WHERE receipt.operation_id=? AND later.tool_id IN ('WRITE','COMMAND','SHELL','GIT')
                   AND later.state<>'REJECTED'
                """,operation);
        return changes.isEmpty() || changes.stream().allMatch(row -> "COMMAND".equals(row.get("tool_id"))
                && ids.contains(row.get("resource")) && !row.get("resource").equals(row.get("check_id")));
    }
}
