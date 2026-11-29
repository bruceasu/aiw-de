package me.asu.aidev.software;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityBoundary.Principal;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.goal.application.DiscussionBoard;
import me.asu.aidev.goal.application.GoalManagerAdvice;
import me.asu.aidev.goal.jdbc.GoalRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access is derived from the original owner/secretary receipt, never a caller-supplied wish ID. */
@Service
public class SecretaryWishes {
    public record Review(long revision,String language) {}
    public record Answer(long revision,String questionId,UUID requestId,String body) {}
    public record Progress(String goalId,String title,long revision,boolean deleted,
                           GoalManagerAdvice.Entry advice,DiscussionBoard.WishQuestion question) {}

    private final GoalProposals proposals;
    private final AuthorityRepository authority;
    private final AuthorityBoundary boundary;
    private final GoalRepository wishes;
    private final DiscussionBoard board;
    private final ManagerProfileSelection manager;
    private final GoalManagerAdvice advice;

    public SecretaryWishes(GoalProposals proposals,AuthorityRepository authority,AuthorityBoundary boundary,GoalRepository wishes,DiscussionBoard board,
                           ManagerProfileSelection manager,GoalManagerAdvice advice) {
        this.proposals=proposals;
        this.authority=authority;
        this.boundary=boundary;
        this.wishes=wishes;
        this.board=board;
        this.manager=manager;
        this.advice=advice;
    }

    private String goal(Principal principal,String boot,String request) {
        Map<?,?> receipt=proposals.receipt(principal,boot,request);
        return (String)receipt.get("goalId");
    }

    @Transactional(readOnly=true) public Progress progress(Principal principal,String boot,String request) {
        String goal=goal(principal,boot,request);
        String actor=authority.actor(principal.owner());
        var draft=wishes.get(goal,actor);
        if(draft.deleted())return new Progress(goal,draft.title(),draft.revision(),true,null,null);
        return new Progress(goal,draft.title(),draft.revision(),false,
            advice.latestSaved(goal,draft.revision()),board.wishQuestion(draft));
    }

    public Progress review(Principal principal,String boot,String request,Review input) {
        if(input==null)throw new IllegalArgumentException("Review input required.");
        String goal=goal(principal,boot,request);
        String actor=authority.actor(principal.owner());
        var draft=wishes.get(goal,actor);
        if(draft.deleted()||draft.revision()!=input.revision())
            throw new IllegalStateException("The wish changed. Refresh before asking the manager.");
        var question=board.wishQuestion(draft);
        if(question!=null&&question.answer()==null)
            throw new IllegalStateException("Answer the manager's current question first.");
        String answers=board.answers(actor,goal);
        var assessment=manager.assessWish(actor,goal,draft.title(),draft.content().body(),draft.content().missing(),answers,input.language());
        goal(principal,boot,request);
        advice.record(draft,assessment,answers);
        return progress(principal,boot,request);
    }

    @Transactional public Progress answer(Principal principal,String boot,String request,Answer input) {
        boundary.lock();
        String goal=goal(principal,boot,request);
        if(input==null||input.requestId()==null||input.questionId()==null)throw new IllegalArgumentException("Missing reply identity.");
        var draft=wishes.get(goal,authority.actor(principal.owner()));
        if(draft.deleted())throw new NoSuchElementException();
        if(draft.revision()!=input.revision())throw new IllegalStateException("The wish changed. Refresh the current question.");
        board.answerSecretaryWish(wishes,draft,principal.worker(),input.questionId(),input.requestId(),input.body());
        return progress(principal,boot,request);
    }
}
