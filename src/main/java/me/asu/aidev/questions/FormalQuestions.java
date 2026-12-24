package me.asu.aidev.questions;

import java.time.Instant;
import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.execution.guard.*;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.work.history.HistoricalPlans;
import me.asu.aidev.work.history.WorkflowPlan;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static me.asu.aidev.questions.QuestionContract.*;
import static me.asu.aidev.execution.guard.GuardContract.*;

/** Durable question facts and a single transactional consumer; transports have no progression authority. */
@Service
public class FormalQuestions {
    @org.springframework.beans.factory.annotation.Autowired private QuestionImages questionImages;
    @org.springframework.beans.factory.annotation.Autowired private ObjectProvider<NativeQuestions> nativeQuestions;
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.execution.run.NativePlanOwners nativeOwners;
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.worker.port.WorkerRepository workers;
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.execution.application.TaskHandoffs handoffs;
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.execution.application.ExecutionLocations locations;
    private final AuthorityRepository repo;private final AuthorityBoundary boundary;private final ExecutionGuard guard;
    private final ExecutionYieldService yields;private final WorkTaskRepository tasks;
    private final HistoricalPlans plans;private final WebConsoleSecurityService security;
    private final ObjectProvider<SourceResolver> resolvers;
    public FormalQuestions(AuthorityRepository repo,AuthorityBoundary boundary,ExecutionGuard guard,ExecutionYieldService yields,
            WorkTaskRepository tasks,HistoricalPlans plans,WebConsoleSecurityService security,ObjectProvider<SourceResolver> resolvers) {
        this.repo=repo;this.boundary=boundary;this.guard=guard;this.yields=yields;this.tasks=tasks;this.plans=plans;this.security=security;this.resolvers=resolvers;
    }
    public Question get(String id) {
        var r=repo.jdbc().queryForMap("SELECT * FROM formal_question WHERE id=?",id);
        var q=repo.decode(String.valueOf(r.get("payload_json")),Question.class);
        var answer=r.get("answer_json")==null?null:repo.decode(String.valueOf(r.get("answer_json")),Answer.class);
        return new Question(q.protocol(),q.questionId(),q.ownerId(),q.source(),q.sourceAttemptId(),q.sourceQuestionKey(),q.kind(),q.question(),q.context(),q.options(),q.answerRequirements(),
                ((Number)r.get("request_version")).longValue(),State.valueOf(String.valueOf(r.get("state"))),((Number)r.get("answer_revision")).longValue(),
                answer,q.checkpoint(),
                (String)r.get("successor_task_id"),(String)r.get("blocked_reason"));
    }
    private String owner(String plan) {
        var rows=repo.jdbc().queryForList("SELECT owner_id FROM execution_policy WHERE plan_id=?",String.class,plan);
        if(rows.size()!=1)throw new SecurityException("Exact execution policy owner required");
        return rows.getFirst();
    }
    @Transactional public Source source(String task,Lease lease) {
        if(!guard.managed(task)) {
            boundary.lock();guard.verifyLease(task,lease,true,true);
            return nativeQuestions.getObject().sourceFor(task,nativeOwners.task(task,true).ownerId());
        }
        boundary.lock();guard.verifyLease(task,lease,true,true);var c=guard.context(task);var t=tasks.find(new TaskId(task)).orElseThrow();
        var graph=resolvers.orderedStream().map(r->r.sourceFor(task,c.ownerId())).filter(Objects::nonNull).toList();
        if(graph.size()>1) throw new IllegalStateException("Ambiguous graph task source");if(graph.size()==1) return graph.getFirst();
        if(t.subjectType().equals("flexible-plan")) return new Source(SourceKind.LEGACY_PLAN_TASK,c.planId(),plans.get(c.planId()).version(),task,null);
        var sources=resolvers.orderedStream().map(r->r.sourceFor(task,c.ownerId())).filter(Objects::nonNull).toList();
        if(sources.size()!=1) throw new IllegalArgumentException("Unsupported or ambiguous task source");return sources.getFirst();
    }
    private void human(String owner,String action) {
        guard.owner(owner);if(security.currentDelegationAuthority(boundary.human(),action).isEmpty()) throw new SecurityException("Current human role required");
    }
    private void readHuman(String owner) {
        guard.owner(owner);if(security.currentDelegationAuthority(boundary.human(),"A19_ANSWER").isEmpty()&&security.currentDelegationAuthority(boundary.human(),"A18_BUDGET").isEmpty()) throw new SecurityException("Current owner operation or approval role required to read work questions");
    }
    @Transactional(readOnly=true) public Question humanQuestion(String questionId) {
        GuardContract.text(questionId,128);
        var question=get(questionId);
        readHuman(question.ownerId());
        return question;
    }
    private SourceResolver resolver(Source source) {
        var found=resolvers.orderedStream().filter(r->r.kind()==source.kind()).toList();
        if(found.size()!=1) throw new IllegalStateException("Question source resolver unavailable or ambiguous");return found.getFirst();
    }
    private String validate(Source source,String owner,boolean opening) {
        if(source.kind()==SourceKind.NATIVE_PLAN_TASK)return resolver(source).validate(source,owner,opening);
        if(!owner(source.planId()).equals(owner)) throw new SecurityException("Question source owner mismatch");
        if(AuthorityRepository.flag(guard.policyRow(source.planId()).get("revoked"))) throw new IllegalStateException("Question source cancelled");
        if(source.kind()==SourceKind.WORKFLOW_GRAPH_EXECUTION) throw new IllegalStateException("Graph question source retired");
        if(source.taskId()==null||source.executionId()!=null) throw new IllegalArgumentException("Exact existing task source required");
        var task=tasks.find(new TaskId(source.taskId())).orElseThrow();var c=guard.context(source.taskId());
        if(resolvers.orderedStream().anyMatch(r->r.sourceFor(source.taskId(),owner)!=null)) throw new IllegalArgumentException("Task has a dedicated question source");
        if(!c.ownerId().equals(owner)||!c.planId().equals(source.planId())||!task.subjectId().equals(source.planId())) throw new SecurityException("Task is outside this plan");
        if(task.subjectType().equals("flexible-plan")) {
            var p=plans.get(source.planId());
            if(opening && (p.version()!=source.planVersion()||p.state()!=WorkflowPlan.State.CONFIRMED)) throw new IllegalStateException("Plan changed");
            if(me.asu.aidev.work.history.WorkflowTaskPosition.parse(p,task.id()).isEmpty()) throw new IllegalArgumentException("Unknown workflow slot");
            return AuthorityRepository.hash(repo.encode(p.spec()));
        }
        throw new IllegalArgumentException("Unsupported existing task source");
    }
    private Question insert(Question q,String sourceDigest,String requestDigest) {
        long now=System.currentTimeMillis();repo.jdbc().update("INSERT INTO formal_question(id,owner_id,plan_id,source_key,source_digest,request_digest,payload_json,state,request_version,created_ms,updated_ms) VALUES(?,?,?,?,?,?,?,'OPEN',1,?,?)",
                q.questionId(),q.ownerId(),q.source().planId(),q.sourceQuestionKey(),sourceDigest,requestDigest,repo.encode(q),now,now);return q;
    }
    @Transactional public Question registerNative(Question q,String sourceDigest,String requestDigest) {
        boundary.lock();
        if(!QuestionContract.LOCATION_PROTOCOL.equals(q.protocol())||q.source().kind()!=SourceKind.NATIVE_PLAN_TASK||q.kind()!=Kind.PROFESSIONAL||!validate(q.source(),q.ownerId(),true).equals(sourceDigest))throw new SecurityException("Exact validated native source required");
        return insert(q,sourceDigest,requestDigest);
    }
    @Transactional public Object open(String taskId,Open input) {
        if(input.source().kind()==SourceKind.NATIVE_PLAN_TASK)return nativeQuestions.getObject().open(taskId,input);
        boundary.lock();if(!taskId.equals(input.source().taskId())) throw new IllegalArgumentException("Exact task source required");
        guard.verifyLease(taskId,input.lease(),true,true);var c=guard.context(taskId);String digest=AuthorityRepository.hash(repo.encode(input));
        var previous=repo.jdbc().queryForList("SELECT id,request_digest FROM formal_question WHERE owner_id=? AND plan_id=? AND source_key=?",c.ownerId(),c.planId(),input.sourceQuestionKey());
        if(!previous.isEmpty()) {if(!digest.equals(previous.getFirst().get("request_digest"))) throw new IllegalStateException("QUESTION_SOURCE_CONFLICT");return opened(get(String.valueOf(previous.getFirst().get("id"))),input.lease());}
        String sourceDigest=validate(input.source(),c.ownerId(),true);
        var checkpoint=input.checkpoint();var original=tasks.find(new TaskId(taskId)).orElseThrow();
        if(checkpoint==null||!checkpoint.configurationDigest().equals(c.configurationDigest()))
            throw new IllegalArgumentException("Fixed task checkpoint required");
        if(checkpoint.locationBased()) {
            var retained=handoffs.input(input.lease().attemptId());
            if(original.baseRevision()!=null||checkpoint.repositoryRef()!=null||checkpoint.baseRevision()!=null||checkpoint.resultRevision()!=null
                    ||!locations.forTask(original).equals(checkpoint.location())||retained==null
                    ||!retained.location().equals(checkpoint.location())||!retained.manifest().equals(checkpoint.handoff().manifest())||!retained.sha256().equals(checkpoint.handoff().sha256()))
                throw new IllegalArgumentException("Exact retained location checkpoint required");
        } else if(!Objects.equals(checkpoint.repositoryRef(),original.repositoryRef())||!Objects.equals(checkpoint.baseRevision(),original.baseRevision()))
            throw new IllegalArgumentException("Fixed Git checkpoint required");
        if(!workers.find(new me.asu.aidev.worker.domain.WorkerId(input.lease().workerId())).orElseThrow().capabilities().contains(checkpoint.storageCapability())) throw new SecurityException("Checkpoint store is not registered by this Worker");
        String operation="Q-"+AuthorityRepository.hash(taskId+":"+input.sourceQuestionKey());
        var permit=guard.begin(taskId,new Begin(GuardContract.PROTOCOL,c.instanceId(),input.lease(),operation,Tool.QUESTION,original.repositoryRef(),".",digest,c.grantRevision()));
        if(!permit.execute()) throw new SecurityException("Question permission required");
        String id="Q-"+UUID.randomUUID();
        var q=new Question(QuestionContract.PROTOCOL,id,c.ownerId(),input.source(),input.lease().attemptId(),input.sourceQuestionKey(),Kind.PROFESSIONAL,input.question(),input.context(),input.options(),input.answerRequirements(),1,State.OPEN,0,null,checkpoint,null,null);
        insert(q,sourceDigest,digest);
        repo.jdbc().update("INSERT INTO formal_question_slot(source_task_id,question_id,checkpoint_json) VALUES(?,?,?)",taskId,id,repo.encode(checkpoint));
        guard.finish(taskId,new Finish(input.lease(),operation,"SUCCEEDED",AuthorityRepository.hash(id),"question:"+id,null));
        var inputYield=yieldInput(q,input.lease());yields.prepare(taskId,inputYield);return opened(q,input.lease());
    }
    private GuardContract.Yield yieldInput(Question q,Lease lease) { return new GuardContract.Yield(lease,q.questionId(),checkpointRef(q)); }
    private FrozenRef checkpointRef(Question q) { return new FrozenRef("checkpoint",q.source().taskId(),q.checkpoint().revision(),AuthorityRepository.hash(repo.encode(q.checkpoint()))); }
    private Object opened(Question q,Lease lease) { return Map.of("question",q,"yield",yieldInput(q,lease),"releaseResources",false); }
    @Transactional public Object receipt(String task,QuestionReceipt input) {
        boundary.lock();var lease=input.lease();
        if(repo.jdbc().queryForObject("SELECT COUNT(*) FROM execution_attempt WHERE task_id=? AND id=? AND worker_id=? AND lease_token=?",Long.class,task,lease.attemptId(),lease.workerId(),lease.leaseToken())!=1) throw new SecurityException("Original owned question Attempt required");
        var rows=repo.jdbc().queryForList("SELECT q.id FROM formal_question q JOIN formal_question_slot s ON s.question_id=q.id WHERE s.source_task_id=? AND q.source_key=?",String.class,task,input.sourceQuestionKey());
        if(rows.size()!=1) throw new IllegalArgumentException("Question receipt not found");var q=get(rows.getFirst());
        if(!Objects.equals(q.sourceAttemptId(),lease.attemptId())) throw new SecurityException("Question belongs to another Attempt");
        if(q.source().kind()==SourceKind.NATIVE_PLAN_TASK)return nativeQuestions.getObject().receipt(task,input);
        return Map.of("question",q,"yield",yieldInput(q,lease),"yieldState",repo.jdbc().queryForObject("SELECT state FROM execution_yield WHERE task_id=?",String.class,task));
    }
    @Transactional public Object acknowledge(String task,GuardContract.Yield input) { boundary.lock();var result=yields.acknowledge(task,input);var q=get(input.operationId());if(!Objects.equals(q.source().taskId(),task)) throw new IllegalArgumentException("Question yield mismatch");return result; }
    @Transactional public Question humanReply(Reply input) {
        boundary.lock();
        var question=get(input.questionId());
        human(question.ownerId(),"A19_ANSWER");
        return answer(input,question,boundary.human());
    }
    private Question answer(Reply input,Question q,String actor) {
        String owner=q.ownerId();
        String channel="CONSOLE";
        if(q.requestVersion()!=input.requestVersion()) throw new SecurityException("Question request version changed");
        String digest=AuthorityRepository.hash(repo.encode(input));var prior=repo.jdbc().queryForList("SELECT * FROM formal_question_inbox WHERE owner_id=? AND channel=? AND message_id=?",owner,channel,input.messageId());
        if(!prior.isEmpty()) {if(!digest.equals(prior.getFirst().get("request_digest"))) throw new IllegalStateException("ANSWER_MESSAGE_CONFLICT");return repo.decode(String.valueOf(prior.getFirst().get("receipt_json")),Question.class);}
        if(q.state()==State.SUPERSEDED) throw new IllegalStateException("Question superseded");
        boolean same=q.answer()!=null&&q.answer().rawAnswer().equals(input.rawAnswer())&&q.answer().images().equals(input.images());
        if(q.state()==State.APPLIED&&same){receipt(owner,channel,input,digest,q);return q;}
        String expected=repo.jdbc().queryForObject("SELECT source_digest FROM formal_question WHERE id=?",String.class,q.questionId());
        if(!expected.equals(validate(q.source(),owner,false))) throw new IllegalStateException("Question source changed");
        if(!input.images().isEmpty()&&q.source().taskId()!=null)
            questionImages.withAnswer(tasks.find(new TaskId(q.source().taskId())).orElseThrow(),input.images());
        if(q.answer()!=null) {
            if(same) {receipt(owner,channel,input,digest,q);return q;}
            if(q.state()==State.APPLIED||!q.answer().delegated()||input.overrideReason()==null||!Objects.equals(input.expectedAnswerRevision(),q.answerRevision())) throw new IllegalStateException("ANSWER_REVISION_CONFLICT");
        }
        var a=new Answer(input.rawAnswer(),actor,channel,input.messageId(),q.answerRevision()+1,false,input.overrideReason(),input.images());
        if(repo.jdbc().update("UPDATE formal_question SET state='ANSWERED',answer_revision=?,answer_json=?,updated_ms=? WHERE id=? AND state IN ('OPEN','ANSWERED') AND answer_revision=?",a.revision(),repo.encode(a),System.currentTimeMillis(),q.questionId(),q.answerRevision())!=1) throw new IllegalStateException("ANSWER_CHANGED");
        repo.jdbc().update("INSERT INTO formal_question_answer VALUES(?,?,?)",q.questionId(),a.revision(),repo.encode(a));
        var result=get(q.questionId());receipt(owner,channel,input,digest,result);return result;
    }
    private void receipt(String owner,String channel,Reply input,String digest,Question q) { repo.jdbc().update("INSERT INTO formal_question_inbox VALUES(?,?,?,?,?,?)",owner,channel,input.messageId(),q.questionId(),digest,repo.encode(q)); }
    public void applied(String id,long revision,String successor) { if(repo.jdbc().update("UPDATE formal_question SET state='APPLIED',successor_task_id=?,blocked_reason=NULL,updated_ms=? WHERE id=? AND state='ANSWERED' AND answer_revision=?",successor,System.currentTimeMillis(),id,revision)!=1) throw new IllegalStateException("Question application changed"); }
    @Transactional public void consume(String id) {
        boundary.lock();var q=get(id);if(q.state()!=State.ANSWERED) return;
        String expected=repo.jdbc().queryForObject("SELECT source_digest FROM formal_question WHERE id=?",String.class,id);
        if(!expected.equals(validate(q.source(),q.ownerId(),false))) {block(id,"SOURCE_CHANGED");return;}
        if(q.source().kind()==SourceKind.NATIVE_PLAN_TASK) {
            var application=resolver(q.source()).apply(q);if(application==null) {block(id,"WAITING_SOURCE_CONTROL_OR_PREREQUISITES");return;}
            applied(id,q.answerRevision(),application.successorTaskId());return;
        }
        String successor=continueExisting(q);
        if(successor==null) {block(id,"WAITING_CONTROL_BUDGET_OR_QUIESCENCE");return;}applied(id,q.answerRevision(),successor);
    }
    private void block(String id,String reason) {repo.jdbc().update("UPDATE formal_question SET blocked_reason=? WHERE id=? AND state='ANSWERED'",reason,id);}
    private String continueExisting(Question q) {
        var old=tasks.find(new TaskId(q.source().taskId())).orElseThrow();
        if(old.state()!=TaskState.WAITING_INPUT||!guard.canClaim(old.id().value())) return null;
        if(me.asu.aidev.work.application.WorkTaskService.retired(old.subjectType())) return null;
        String root=old.id().value().replaceFirst("-resume-[1-9][0-9]*$","");int n=1;
        while(tasks.find(new TaskId(root+"-resume-"+n)).isPresent()) n++;
        String next=root+"-resume-"+n;var now=Instant.now();
        var capabilities=new HashSet<>(old.requiredCapabilities());capabilities.add(q.checkpoint().storageCapability());
        var images=questionImages==null?q.answer().images():questionImages.withAnswer(old,q.answer().images());
        if(!images.isEmpty())capabilities.add(me.asu.aidev.work.application.ImageAttachments.CAPABILITY);
        var task=new WorkTask(new TaskId(next),old.type(),TaskState.READY,old.subjectType(),old.subjectId(),Set.copyOf(capabilities),old.skillRef(),
                old.instruction()+"\nFormal question: "+q.question()+"\nOriginal answer: "+q.answer().rawAnswer(),old.repositoryRef(),q.checkpoint().resultRevision(),old.priority(),0,now,now);
        var refs=List.of(checkpointRef(q),new FrozenRef("question",q.questionId(),Long.toString(q.answerRevision()),AuthorityRepository.hash(repo.encode(q.answer()))));
        String result=yields.continueTask(old.id().value(),old.version(),task,q.questionId(),refs).value();
        if(!images.isEmpty())questionImages.freeze(result,images);
        repo.jdbc().update("UPDATE formal_question_slot SET successor_task_id=? WHERE source_task_id=? AND successor_task_id IS NULL",result,old.id().value());return result;
    }
    @Transactional public Object checkpoints(String task,Lease lease) {
        if(!guard.managed(task))return nativeQuestions.getObject().checkpoints(task,lease);
        boundary.lock();guard.verifyLease(task,lease,false,true);var refs=guard.context(task).snapshot().references();var result=new ArrayList<Map<String,Object>>();
        for(var ref:refs) if(ref.kind().equals("checkpoint")) {
            var row=repo.jdbc().queryForMap("SELECT s.checkpoint_json,s.question_id,y.state FROM formal_question_slot s JOIN execution_yield y ON y.task_id=s.source_task_id WHERE s.source_task_id=?",ref.id());
            var checkpoint=repo.decode(String.valueOf(row.get("checkpoint_json")),Checkpoint.class);
            if(!"ACKNOWLEDGED".equals(row.get("state"))||!ref.sha256().equals(AuthorityRepository.hash(repo.encode(checkpoint)))||!ref.revision().equals(checkpoint.revision())) throw new IllegalStateException("Registered checkpoint changed");
            result.add(Map.of("reference",ref,"checkpoint",checkpoint,"checkpointJson",String.valueOf(row.get("checkpoint_json")),"attemptId",get(String.valueOf(row.get("question_id"))).sourceAttemptId()));
        }return List.copyOf(result);
    }
}
