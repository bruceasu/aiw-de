package me.asu.aidev.questions;

import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.execution.guard.GuardContract;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import static me.asu.aidev.questions.QuestionContract.*;

@RestController
public class QuestionController {
    @org.springframework.beans.factory.annotation.Autowired private NativeQuestions nativeQuestions;
    private final AuthorityRepository repo;private final FormalQuestions questions;
    public QuestionController(AuthorityRepository repo,FormalQuestions questions) {this.repo=repo;this.questions=questions;}
    private <T> T read(String raw,Class<T> type) {
        int limit=type==Reply.class?800000:32768;
        if(raw.length()>limit)throw new IllegalArgumentException("Question envelope limit");
        return repo.decode(raw,type);
    }
    public record Read(String questionId) {}
    @PostMapping("/api/r1/worker-protocol/v1/tasks/{task}/questions/source") public Object source(@PathVariable String task,@RequestBody String raw) {return questions.source(task,read(raw,GuardContract.Lease.class));}
    @PostMapping("/api/r1/worker-protocol/v1/tasks/{task}/questions/checkpoints") public Object checkpoints(@PathVariable String task,@RequestBody String raw) {return questions.checkpoints(task,read(raw,GuardContract.Lease.class));}
    @PostMapping("/api/r1/worker-protocol/v1/tasks/{task}/questions/receipt") public Object receipt(@PathVariable String task,@RequestBody String raw) {return questions.receipt(task,read(raw,QuestionReceipt.class));}
    @PostMapping("/api/r1/worker-protocol/v1/tasks/{task}/questions/open") public Object open(@PathVariable String task,@RequestBody String raw) {return questions.open(task,read(raw,Open.class));}
    @PostMapping("/api/r1/worker-protocol/v1/tasks/{task}/questions/ack") public Object ack(@PathVariable String task,@RequestBody String raw,@RequestParam(defaultValue="v1") String version) {
        if("v2".equals(version))return nativeQuestions.acknowledge(task,read(raw,NativeQuestions.Ack.class));
        if(!"v1".equals(version))throw new IllegalArgumentException("Unsupported question acknowledgment protocol");
        return questions.acknowledge(task,read(raw,GuardContract.Yield.class));
    }
    public Object ack(String task,String raw) { return ack(task,raw,"v1"); }
    @PostMapping("/api/r1/authority/questions/read") public Question question(@RequestBody String raw) {
        return questions.humanQuestion(read(raw,Read.class).questionId());
    }
    @PostMapping("/api/r1/authority/questions/reply") public Question reply(@RequestBody String raw) {
        return questions.humanReply(read(raw,Reply.class));
    }
    @ExceptionHandler(SecurityException.class) public ResponseEntity<?> denied() {return ResponseEntity.status(403).body(Map.of("code","QUESTION_SCOPE_DENIED"));}
    @ExceptionHandler({IllegalArgumentException.class,NoSuchElementException.class}) public ResponseEntity<?> invalid() {return ResponseEntity.unprocessableContent().body(Map.of("code","QUESTION_INVALID_INPUT"));}
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<?> conflict() {return ResponseEntity.status(409).body(Map.of("code","QUESTION_STATE_CHANGED","replay",false));}
}
