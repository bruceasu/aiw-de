package me.asu.aidev.software;

import java.util.Map;
import java.util.List;
import me.asu.aidev.goal.application.GoalAttachments;
import me.asu.aidev.goal.application.GoalImages;
import java.util.NoSuchElementException;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityBoundary.Principal;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.goal.application.DiscussionBoard;
import me.asu.aidev.goal.application.GoalManagerAdvice;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.workflow.application.WorkflowRuns;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access is derived from the original owner/secretary receipt, never a caller-supplied wish ID. */
@Service
public class SecretaryWishes {
    public record Review(long revision,String language,List<String> imageIds) {}
    public record Answer(long revision,String questionId,UUID requestId,String body,java.util.List<me.asu.aidev.goal.application.GoalImages.Image> images) {}
    public record Assign(long revision,String adviceId,String projectId,boolean confirmed) {}
    public record Assignment(String goalId,long revision,String adviceId,SecretaryWishWorkspace.Project project,Map<String,Object> execution) {}
    public record AvailableImage(String id,String filename,String sha256) {}
    public record Progress(String goalId,String title,long revision,boolean deleted,
                           GoalManagerAdvice.Entry advice,DiscussionBoard.WishQuestion question,List<AvailableImage> availableImages) {}

    private final GoalProposals proposals;
    private final AuthorityRepository authority;
    private final AuthorityBoundary boundary;
    private final GoalRepository wishes;
    private final DiscussionBoard board;
    private final ManagerProfileSelection manager;
    private final GoalManagerAdvice advice;
    private final SecretaryWishWorkspace projects;
    private final WorkflowRuns workflows;
    private final GoalAttachments files;

    public SecretaryWishes(GoalProposals proposals,AuthorityRepository authority,AuthorityBoundary boundary,GoalRepository wishes,DiscussionBoard board,
                           ManagerProfileSelection manager,GoalManagerAdvice advice,SecretaryWishWorkspace projects,WorkflowRuns workflows,GoalAttachments files) {
        this.proposals=proposals;
        this.authority=authority;
        this.boundary=boundary;
        this.wishes=wishes;
        this.board=board;
        this.manager=manager;
        this.advice=advice;
        this.projects=projects;
        this.workflows=workflows;
        this.files=files;
    }

    private String goal(Principal principal,String boot,String request) {
        Map<?,?> receipt=proposals.receipt(principal,boot,request);
        return (String)receipt.get("goalId");
    }

    @Transactional(readOnly=true) public Progress progress(Principal principal,String boot,String request) {
        var receipt=proposals.receipt(principal,boot,request);
        String goal=(String)receipt.get("goalId");
        String actor=authority.actor(principal.owner());
        var draft=wishes.get(goal,actor);
        if(draft.deleted())return new Progress(goal,draft.title(),draft.revision(),true,null,null,List.of());
        return new Progress(goal,draft.title(),draft.revision(),false,
            advice.latestSaved(goal,draft.revision()),board.wishQuestion(draft),availableImages(receipt,goal,actor));
    }

    private List<AvailableImage> availableImages(Map<?,?> receipt,String goal,String actor) {
        if(!(receipt.get("attachments") instanceof List<?> manifest)||manifest.isEmpty())return List.of();
        var hashes=manifest.stream().filter(Map.class::isInstance).map(item->((Map<?,?>)item).get("sha256")).toList();
        return wishes.attachments(goal,actor).stream().filter(a->"IMAGE_READY".equals(a.status())&&hashes.contains(a.sha256()))
                .map(a->new AvailableImage(a.id(),a.filename(),a.sha256())).toList();
    }

    public Progress review(Principal principal,String boot,String request,Review input) {
        if(input==null)throw new IllegalArgumentException("Review input required.");
        var receipt=proposals.receipt(principal,boot,request);
        String goal=(String)receipt.get("goalId");
        String actor=authority.actor(principal.owner());
        var draft=wishes.get(goal,actor);
        if(draft.deleted()||draft.revision()!=input.revision())
            throw new IllegalStateException("The wish changed. Refresh before asking the manager.");
        var question=board.wishQuestion(draft);
        if(question!=null&&question.answer()==null)
            throw new IllegalStateException("Answer the manager's current question first.");
        String answers=board.answers(actor,goal);
        var selected=input.imageIds()==null?List.<String>of():input.imageIds();
        if(!selected.isEmpty()&&!availableImages(receipt,goal,actor).stream().map(AvailableImage::id).toList().containsAll(selected))
            throw new SecurityException("Choose an image from the submitted wish.");
        var images=GoalImages.merge(files.images(draft,selected),question==null?List.of():question.answerImages());
        var assessment=manager.assessWish(actor,goal,draft.title(),draft.content().body(),draft.content().missing(),answers,input.language(),images);
        goal(principal,boot,request);
        advice.recordWithImages(draft,assessment,answers,images,files);
        return progress(principal,boot,request);
    }

    @Transactional public Progress answer(Principal principal,String boot,String request,Answer input) {
        boundary.lock();
        String goal=goal(principal,boot,request);
        if(input==null||input.requestId()==null||input.questionId()==null)throw new IllegalArgumentException("Missing reply identity.");
        var draft=wishes.get(goal,authority.actor(principal.owner()));
        if(draft.deleted())throw new NoSuchElementException();
        if(draft.revision()!=input.revision())throw new IllegalStateException("The wish changed. Refresh the current question.");
        board.answerSecretaryWish(wishes,draft,principal.worker(),input.questionId(),input.requestId(),input.body(),input.images());
        return progress(principal,boot,request);
    }

    @Transactional public Assignment assignment(Principal principal,String boot,String request) {
        var draft=progress(principal,boot,request);
        var execution=boundary.as(principal,()->workflows.wishDelegation(principal,request));
        if(draft.deleted()||!execution.isEmpty()||draft.advice()==null||!"TASK".equals(draft.advice().kind()))
            return new Assignment(draft.goalId(),draft.revision(),null,null,execution);
        var project=projects.forOwner(principal,draft.goalId());
        return new Assignment(draft.goalId(),draft.revision(),draft.advice().id(),project==null?null:project.project(),execution);
    }

    @Transactional public Assignment assign(Principal principal,String boot,String request,Assign input) {
        boundary.lock();
        String goal=goal(principal,boot,request);
        var existing=boundary.as(principal,()->workflows.wishDelegation(principal,request));
        var draft=wishes.get(goal,authority.actor(principal.owner()));
        if(!existing.isEmpty())return new Assignment(goal,draft.revision(),null,null,existing);
        if(input==null||!input.confirmed())throw new IllegalArgumentException("Confirm the exact project before assigning work.");
        if(draft.deleted()||input.revision()!=draft.revision())throw new IllegalStateException("The wish changed. Review its current version.");
        wishes.lock(draft);
        var saved=advice.latestSaved(goal,draft.revision());
        var question=board.wishQuestion(draft);
        if(saved==null||!"TASK".equals(saved.kind())||!saved.id().equals(input.adviceId())||question!=null&&question.answer()==null)
            throw new IllegalStateException("A current task recommendation with resolved clarifications is required.");
        var project=projects.forOwner(principal,goal);
        if(project==null||!project.project().id().equals(input.projectId()))
            throw new SecurityException("No matching writable project was authorized.");
        String instruction=draft.content().body()+"\n\nManager recommendation:\n"+saved.advice();
        String answers=board.answers(draft.actor(),goal);
        if(!answers.isEmpty())instruction+="\n\nConfirmed clarification:\n"+answers;
        String task=instruction;
        var execution=boundary.as(principal,()->{
            workflows.delegateWish(principal,request,task,project,files.images(draft,advice.imageIds(saved)));
            return workflows.wishDelegation(principal,request);
        });
        return new Assignment(goal,draft.revision(),null,null,execution);
    }
}
