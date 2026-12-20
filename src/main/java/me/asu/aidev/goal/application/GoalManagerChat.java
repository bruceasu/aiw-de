package me.asu.aidev.goal.application;

import me.asu.aidev.work.domain.TaskMaterial;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.execution.guard.GuardContract.Command;
import me.asu.aidev.goal.domain.GoalData.Content;
import me.asu.aidev.goal.domain.GoalData.Draft;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.software.SecretaryWishWorkspace;
import me.asu.aidev.workflow.application.WorkflowRuns;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class GoalManagerChat {
    public record Send(long revision,String message,String language,String projectId,List<String> imageIds,List<GoalImages.Image> images) {
        public Send(long revision,String message,String language,String projectId){this(revision,message,language,projectId,null,null);}
    }
    public record Turn(long sourceRevision,String message,String reply,String agreedGoal,String projectId,String executionId,
                       List<String> imageIds,String imageRequestDigest) {}
    public record Chat(List<Turn> turns,GoalManagerAdvice.Entry latestAdvice,DiscussionBoard.WishQuestion question,
                       SecretaryWishWorkspace.Project project,String projectError,String secretaryExecution,SecretaryWishWorkspace.DirectoryGrant directoryGrant) {}
    public record DirectoryChange(long revision,String expectedGrantId,String directory) {}

    private final GoalRepository goals;
    private final DiscussionBoard board;
    private final GoalManagerAdvice advice;
    private final ManagerProfileSelection manager;
    private final SecretaryWishWorkspace projects;
    private final WorkflowRuns workflows;
    private final TransactionTemplate transactions;
    private final AuthorityBoundary boundary;
    private final GoalAttachments files;

    public GoalManagerChat(GoalRepository goals,DiscussionBoard board,GoalManagerAdvice advice,
                           ManagerProfileSelection manager,SecretaryWishWorkspace projects,
                           WorkflowRuns workflows,TransactionTemplate transactions,AuthorityBoundary boundary,GoalAttachments files) {
        this.goals=goals;this.board=board;this.advice=advice;this.manager=manager;
        this.projects=projects;this.workflows=workflows;this.transactions=transactions;
        this.boundary=boundary;
        this.files=files;
    }

    private List<Turn> turns(String wish) {
        return goals.jdbc().query("""
            SELECT t.source_revision,t.message,a.advice,t.agreed_goal,t.project_id,t.execution_id,t.image_ids,t.image_request_digest
              FROM goal_manager_turn t JOIN goal_manager_advice a ON a.id=t.advice_id
             WHERE t.goal_id=? ORDER BY t.source_revision DESC LIMIT 50
            """,(rs,n)->new Turn(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getString(6),List.of(goals.decode(rs.getString(7),String[].class)),rs.getString(8)),wish);
    }

    public Chat read(Draft draft) {
        SecretaryWishWorkspace.Project project=null;
        String projectError=null;
        var grant=draft.deleted()?null:projects.grant(draft.id(),draft.actor());
        if(!draft.deleted())try {
            var configured=projects.forOperator(draft.actor(),grant);
            if(configured!=null)project=configured.project();
        } catch(IllegalStateException|IllegalArgumentException unavailable) {
            projectError=unavailable.getMessage();
        }
        return new Chat(turns(draft.id()).reversed(),advice.latestSaved(draft.id(),draft.revision()),
                board.wishQuestion(draft),project,projectError,workflows.secretaryExecutionForWish(draft.actor(),draft.id()),grant);
    }

    @Transactional public Chat changeDirectory(String id,String actor,DirectoryChange change) {
        boundary.lock();
        var draft=goals.get(id,actor);
        if(draft.deleted()||draft.revision()!=change.revision())throw new IllegalStateException("The wish changed. Reload the conversation.");
        goals.lock(draft);
        var history=turns(id);
        if(workflows.secretaryExecutionForWish(actor,id)!=null||!history.isEmpty()&&history.getFirst().executionId()!=null
                &&history.getFirst().sourceRevision()+1==draft.revision())
            throw new IllegalStateException("This wish version already has an employee task.");
        projects.changeDirectory(id,actor,change.expectedGrantId(),change.directory());
        return read(draft);
    }

    public Turn send(String id,String actor,Send input) {
        var draft=goals.get(id,actor);
        if(draft.deleted())throw new IllegalStateException("This wish has been deleted.");
        var inline=GoalImages.checked(input.images());
        var ids=input.imageIds()==null?List.<String>of():List.copyOf(input.imageIds());
        boolean withImages=!ids.isEmpty()||!inline.isEmpty();
        String imageDigest=withImages?me.asu.aidev.authority.AuthorityRepository.hash(
                goals.encode(List.of(ids,inline.stream().map(GoalImages.Image::sha256).toList()))):null;
        String message=GoalDiscussionService.bounded(Objects.toString(input.message(),""),"Message",16000,withImages);
        var history=turns(id);
        for(var turn:history) {
            if(turn.sourceRevision()==input.revision()&&message.equals(turn.message())
                    &&Objects.equals(input.projectId(),turn.projectId())&&Objects.equals(imageDigest,turn.imageRequestDigest()))return turn;
        }
        if(draft.revision()!=input.revision())throw new IllegalStateException("The wish changed. Reload the conversation.");
        if(!history.isEmpty()&&history.getFirst().sourceRevision()+1==draft.revision()
                &&history.getFirst().executionId()!=null)
            throw new IllegalStateException("This wish version already has an employee task.");
        if(!withImages&&draft.content().body().isBlank())throw new IllegalArgumentException("Describe your wish before asking the manager.");
        var previous=advice.latestSaved(id,draft.revision());
        var question=board.wishQuestion(draft);
        var submitted=GoalImages.merge(files.images(draft,ids),inline);
        var images=GoalImages.merge(submitted,question==null?List.of():question.answerImages());
        String answers=board.answers(actor,id);
        var project=selectedProject(draft,input.projectId());
        String earlier=previous!=null?previous.advice():history.isEmpty()?"":history.getFirst().reply();
        var context=Map.of("title",draft.title(),"goal",draft.content().body(),"openQuestions",draft.content().missing(),
                "earlierReply",earlier,"clarificationAnswers",answers,"newMessage",message.equals(draft.content().body())?"See goal":message,
                "authorizedProject",project==null?"":project.project().name());
        var result=images.isEmpty()?manager.discussWish(actor,id,input.language(),context):manager.discussWish(actor,id,input.language(),context,images);
        // Model inference finishes before locking. Commit the reply, updated goal and task together.
        return transactions.execute(status->{
            boundary.lock();
            goals.lock(draft);
            var authorized=selectedProject(draft,input.projectId());
            if(workflows.secretaryExecutionForWish(actor,id)!=null)
                throw new IllegalStateException("An employee task already exists. Reload the wish to open it.");
            if(!Objects.equals(previous,advice.latestSaved(id,draft.revision()))||!Objects.equals(question,board.wishQuestion(draft))
                    ||!answers.equals(board.answers(actor,id)))throw new IllegalStateException("The conversation changed. Reload it.");
            if(question!=null&&question.answer()==null)
                board.answerWish(draft,question.questionId(),message,submitted);
            boolean ready=!"NEEDS_CLARIFICATION".equals(result.kind());
            var content=draft.content();
            String goal=result.content()==null?content.body():result.content().strip();
            if(goal.isBlank())goal=message.isBlank()?("zh".equals(input.language())?"按所附图片处理愿望":"Use the attached images as the wish"):message;
            var saved=goals.save(draft,draft.title(),new Content(goal,ready?"":result.advice(),content.backend(),
                    content.knowledgeIds(),content.messages()),false,false);
            advice.record(saved,result,board.answers(actor,id));
            var stored=files.storeImages(saved,images);
            advice.saveImageIds(result.requestId(),stored);
            String execution=null;
            if(ready) {
                String task=goal+"\n\n"+result.advice();
                List<TaskMaterial> materials=List.of();
                if(task.length()>8000) {
                    materials=List.of(new TaskMaterial("knowledge",draft.title(),task,null));
                    task="Read the confirmed wish in the reference material and produce its requested deliverables.";
                }
                List<Command> commands=authorized==null?List.of():authorized.commands();
                execution=images.isEmpty()?workflows.simple(result.requestId(),task,authorized==null?null:authorized.location(),null,
                        WorkflowRuns.Assignment.AUTO,List.of(),materials,authorized!=null,commands,false,
                        null,commands.stream().map(Command::id).toList()).id
                    :workflows.simpleWithImages(result.requestId(),task,authorized==null?null:authorized.location(),null,
                        WorkflowRuns.Assignment.AUTO,List.of(),materials,authorized!=null,commands,false,
                        null,commands.stream().map(Command::id).toList(),null,List.of(),images).id;
            }
            goals.jdbc().update("""
                INSERT INTO goal_manager_turn(goal_id,source_revision,advice_id,message,agreed_goal,project_id,execution_id,image_ids,image_request_digest)
                VALUES(?,?,?,?,?,?,?,?,?)
                """,id,draft.revision(),result.requestId(),message,result.content(),input.projectId(),execution,goals.encode(stored),imageDigest);
            return new Turn(draft.revision(),message,result.advice(),result.content(),input.projectId(),execution,stored,imageDigest);
        });
    }

    private SecretaryWishWorkspace.ApprovedProject selectedProject(Draft draft,String id) {
        if(id==null)return null;
        var project=projects.forOperator(draft.actor(),projects.grant(draft.id(),draft.actor()));
        if(project==null||!project.project().id().equals(id))throw new SecurityException("The selected project authorization changed.");
        return project;
    }
}
