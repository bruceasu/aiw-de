package me.asu.aidev.worker.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.execution.config.ManagerProfileSelection.CheckCase;
import me.asu.aidev.execution.config.ManagerProfileSelection.Comparison;
import me.asu.aidev.worker.application.ImprovementCases.Draft;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** A manager proposes and compares. Only a human decision can publish a member Skill here. */
@Service
public class MemberImprovements {
    private final AuthorityRepository db;
    private final AuthorityBoundary boundary;
    private final TeamMembers members;
    private final ImprovementCases cases;
    private final ManagerProfileSelection manager;
    private final TransactionTemplate tx;

    public MemberImprovements(AuthorityRepository db, AuthorityBoundary boundary, TeamMembers members,
                              ImprovementCases cases, ManagerProfileSelection manager, PlatformTransactionManager transactions) {
        this.db=db; this.boundary=boundary; this.members=members; this.cases=cases; this.manager=manager;
        this.tx=new TransactionTemplate(transactions);
    }

    public record Summary(String id,String memberId,String name,boolean archived,ManagerPatrol.Issue issue,
                          String state,long revision,long updatedMs) {}
    public record Page(long pending,List<Summary> items,boolean more) {}
    public record Evaluation(String digest,Comparison ratings,MemberReviews.Counts baseline,
                             MemberReviews.Counts proposed,int improved,int regressed) {}
    public record Detail(Summary item,List<String> skills,Draft draft,String digest,Evaluation evaluation,
                         String decidedBy,String decisionNote,Integer appliedVersion,String notice) {}
    public record Save(long expectedRevision,long memberRevision,String ref,int baseVersion,String baseDigest,String content) {}
    public record Evaluate(long expectedRevision,String digest,String language) {}
    public record Decide(long expectedRevision,String digest,String action,String note) {}
    private record Stored(Summary item,Draft draft,String digest,Evaluation evaluation,
                          String decidedBy,String decisionNote,Integer appliedVersion) {}

    private static final String FROM="""
            FROM worker_team_improvement p JOIN worker_team_member m ON m.id=p.member_id AND m.actor=p.actor
            WHERE p.actor=?
            """;
    private static final String ACTIVE="m.state<>'ARCHIVED' AND p.state IN ('OPEN','DRAFT','EVALUATING','EVALUATED','FAILED')";
    private static final Set<String> EDITABLE=Set.of("OPEN","DRAFT","EVALUATED","FAILED");
    private static final int PAGE_SIZE=20;

    private Summary summary(ResultSet r) throws SQLException {
        return new Summary(r.getString("id"),r.getString("member_id"),r.getString("name"),
                "ARCHIVED".equals(r.getString("member_state")),db.decode(r.getString("issue_json"),ManagerPatrol.Issue.class),
                r.getString("state"),r.getLong("revision"),r.getLong("updated_ms"));
    }

    @Transactional(readOnly=true)
    public Page page(String actor,int page) {
        if(page<0 || page>1_000_000)throw new IllegalArgumentException("Invalid improvement page.");
        long pending=db.jdbc().queryForObject("SELECT COUNT(*) "+FROM+" AND "+ACTIVE,Long.class,actor);
        var items=db.jdbc().query("""
                SELECT p.id,p.member_id,p.issue_json,p.state,p.revision,p.updated_ms,m.name,m.state AS member_state
                """+FROM+" ORDER BY CASE WHEN "+ACTIVE+" THEN 0 ELSE 1 END,p.updated_ms DESC,p.id LIMIT ? OFFSET ?",
                (r,n)->summary(r),actor,PAGE_SIZE+1,page*PAGE_SIZE);
        return new Page(pending,items.stream().limit(PAGE_SIZE).toList(),items.size()>PAGE_SIZE);
    }

    private Stored read(String actor,String id) {
        return db.jdbc().query("SELECT p.*,m.name,m.state AS member_state "+FROM+" AND p.id=?",(r,n)->{
            String draft=r.getString("draft_json"), result=r.getString("result_json");
            return new Stored(summary(r),draft==null?null:db.decode(draft,Draft.class),
                    draft==null?null:AuthorityRepository.hash(draft),result==null?null:db.decode(result,Evaluation.class),
                    r.getString("decided_by"),r.getString("decision_note"),
                    r.getObject("applied_version")==null?null:r.getInt("applied_version"));
        },actor,id).stream().findFirst().orElseThrow(NoSuchElementException::new);
    }

    @Transactional(readOnly=true)
    public Detail detail(String actor,String id,String ref) {
        Stored row=read(actor,id);
        Summary item=row.item();
        List<String> options=List.of();
        Draft draft=row.draft();
        String notice=null;
        boolean preview=ref!=null || draft==null;
        if(!item.archived() && EDITABLE.contains(item.state())) {
            var member=members.get(actor,item.memberId());
            options=cases.available(actor,member,item.issue());
            if(ref!=null && !options.contains(ref))throw new IllegalArgumentException("Select a shared employee Skill.");
            try {
                if(!preview)cases.verify(actor,member,draft);
                else if(!options.isEmpty())
                    draft=cases.prepare(actor,member,item.issue(),ref==null?options.getFirst():ref,null);
            } catch(IllegalStateException | NoSuchElementException changed) {
                // Preserve access to historical decisions and to dismissal even after a review changes.
                notice="CHANGED";
            }
        } else if(ref!=null)throw new IllegalStateException("This proposal is read-only.");
        if(notice==null && draft!=null && draft.samples().stream().anyMatch(s->s.requirements().isBlank()))
            notice="INCOMPLETE";
        return new Detail(item,options,draft,preview?null:row.digest(),preview?null:row.evaluation(),
                row.decidedBy(),row.decisionNote(),row.appliedVersion(),notice);
    }

    private Stored lock(String actor,String id,long revision,Set<String> allowed) {
        boundary.lock();
        var row=read(actor,id);
        if(row.item().archived() || row.item().revision()!=revision || !allowed.contains(row.item().state()))
            throw new IllegalStateException("Proposal changed or is read-only. Reload before continuing.");
        return row;
    }

    private static void changed(int count) {
        if(count!=1)throw new IllegalStateException("Proposal changed. Reload before continuing.");
    }

    @Transactional
    public Detail save(String actor,String id,Save input) {
        if(input==null || input.content()==null)throw new IllegalArgumentException("Enter the candidate Skill.");
        var row=lock(actor,id,input.expectedRevision(),EDITABLE);
        var member=members.get(actor,row.item().memberId());
        var draft=cases.prepare(actor,member,row.item().issue(),input.ref(),input.content());
        if(input.memberRevision()!=member.revision() || draft.baseVersion()!=input.baseVersion()
                || !draft.baseDigest().equals(input.baseDigest()))
            throw new IllegalStateException("Member or base Skill changed. Prepare a new draft.");
        if(!draft.equals(row.draft())) {
            changed(db.jdbc().update("""
                    UPDATE worker_team_improvement SET draft_json=?,result_json=NULL,state='DRAFT',revision=revision+1,updated_ms=?
                    WHERE actor=? AND id=? AND revision=?
                    """,db.encode(draft),System.currentTimeMillis(),actor,id,input.expectedRevision()));
        }
        return detail(actor,id,null);
    }

    private void verify(String actor,Stored row,String digest) {
        if(row.draft()==null || !row.digest().equals(digest))
            throw new IllegalStateException("The draft does not match. Reload before continuing.");
        cases.verify(actor,members.get(actor,row.item().memberId()),row.draft());
    }

    /** Never keep the single SQLite connection or the authority lock while waiting for inference. */
    public Detail evaluate(String actor,String id,Evaluate input) {
        if(input==null)throw new IllegalArgumentException("Select a saved draft.");
        long reservation=input.expectedRevision()+1;
        Stored saved=tx.execute(status->{
            var row=lock(actor,id,input.expectedRevision(),Set.of("DRAFT","FAILED"));
            verify(actor,row,input.digest());
            if(row.draft().samples().stream().anyMatch(s->s.requirements().isBlank()))
                throw new IllegalStateException("Missing requirements. A comparison would be incomplete.");
            changed(db.jdbc().update("""
                    UPDATE worker_team_improvement SET state='EVALUATING',revision=?,result_json=NULL,updated_ms=?
                    WHERE actor=? AND id=? AND revision=?
                    """,reservation,System.currentTimeMillis(),actor,id,input.expectedRevision()));
            return row;
        });
        try {
            var draft=saved.draft();
            var inputs=new ArrayList<CheckCase>();
            for(var sample:draft.samples())
                inputs.add(new CheckCase("c"+(inputs.size()+1),sample.requirements(),sample.report()));
            var ratings=manager.compareSkill(actor,id,draft.original(),draft.candidate(),List.copyOf(inputs),input.language());
            var evaluation=score(saved,ratings);
            return tx.execute(status->{
                var row=lock(actor,id,reservation,Set.of("EVALUATING"));
                verify(actor,row,input.digest());
                changed(db.jdbc().update("""
                        UPDATE worker_team_improvement SET state='EVALUATED',revision=revision+1,result_json=?,updated_ms=?
                        WHERE actor=? AND id=? AND revision=?
                        """,db.encode(evaluation),System.currentTimeMillis(),actor,id,reservation));
                return detail(actor,id,null);
            });
        } catch(RuntimeException failure) {
            db.jdbc().update("""
                    UPDATE worker_team_improvement SET state='FAILED',revision=revision+1,result_json=NULL,updated_ms=?
                    WHERE actor=? AND id=? AND revision=? AND state='EVALUATING'
                    """,System.currentTimeMillis(),actor,id,reservation);
            throw failure;
        }
    }

    private Evaluation score(Stored row,Comparison result) {
        var samples=row.draft().samples();
        if(result==null || result.baseline()==null || result.proposed()==null
                || result.baseline().size()!=samples.size() || result.proposed().size()!=samples.size())
            throw new IllegalStateException("Incomplete comparison.");
        var baseline=new MemberReviews.Tally();
        var proposed=new MemberReviews.Tally();
        int improved=0, regressed=0;
        for(int i=0;i<samples.size();i++) {
            var before=result.baseline().get(i);
            var after=result.proposed().get(i);
            String expected=samples.get(i).source().expected();
            if(!("c"+(i+1)).equals(before.id()) || !before.id().equals(after.id()))
                throw new IllegalStateException("Unexpected comparison case.");
            baseline.add(before.verdict(),expected,1);
            proposed.add(after.verdict(),expected,1);
            if(expected.equals(before.verdict()) && !expected.equals(after.verdict()))regressed++;
            if(!expected.equals(before.verdict()) && expected.equals(after.verdict()))improved++;
        }
        return new Evaluation(row.digest(),result,baseline.counts(),proposed.counts(),improved,regressed);
    }

    @Transactional
    public Detail decide(String actor,String id,Decide input) {
        if(input==null || !("APPROVE".equals(input.action()) || "DISMISS".equals(input.action())))
            throw new IllegalArgumentException("Choose approve or dismiss.");
        String note=Objects.toString(input.note(),"").strip();
        if(note.length()>1000 || note.indexOf(0)>=0)throw new IllegalArgumentException("Check the decision note.");
        boolean approve=input.action().equals("APPROVE");
        String state=approve?"APPROVED":"DISMISSED";
        var row=lock(actor,id,input.expectedRevision(),approve?Set.of("EVALUATED"):EDITABLE);
        Integer version=null;
        if(approve) {
            verify(actor,row,input.digest());
            if(row.evaluation()==null || !row.evaluation().equals(score(row,row.evaluation().ratings())))
                throw new IllegalStateException("A complete comparison of this draft is required.");
            var draft=row.draft();
            version=members.adoptImprovement(actor,row.item().memberId(),draft.memberRevision(),draft.ref(),
                    draft.baseVersion(),draft.baseDigest(),draft.candidate(),id);
        }
        changed(db.jdbc().update("""
                UPDATE worker_team_improvement SET state=?,revision=revision+1,decided_by=?,decision_note=?,applied_version=?,updated_ms=?
                WHERE actor=? AND id=? AND revision=?
                """,state,actor,note,version,System.currentTimeMillis(),actor,id,input.expectedRevision()));
        db.audit("IMPROVEMENT:"+id,null,id,actor,"MEMBER_IMPROVEMENT_"+state,
                approve?row.draft().ref()+" v"+version+" "+row.digest():"Closed without a Skill change.");
        return detail(actor,id,null);
    }
}
