package me.asu.aidev.goal.application;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.pricing.ModelUsageView;
import me.asu.aidev.fleet.port.FleetAdmissionBudgetRepository;
import me.asu.aidev.goal.domain.GoalData.Draft;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.workflow.application.WorkflowRuns;
import me.asu.aidev.workflow.jdbc.JdbcRecommendationRepository;
import me.asu.aidev.worker.domain.WorkerLiveness;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Private records for the wish owner. Skill trial samples enter a separate workflow after approval. */
@Service
public class GoalBusiness {
    private final GoalRepository goals;
    private final WorkflowRuns workflows;
    private final JdbcRecommendationRepository workers;
    private final FleetAdmissionBudgetRepository fleet;
    private final ModelUsageView usage;
    private static final Set<String> ZONES=ZoneId.getAvailableZoneIds();
    private static final int PAGE_SIZE=20;

    public GoalBusiness(GoalRepository goals,WorkflowRuns workflows,JdbcRecommendationRepository workers,
                        FleetAdmissionBudgetRepository fleet,ModelUsageView usage) {
        this.goals=goals;this.workflows=workflows;this.workers=workers;this.fleet=fleet;this.usage=usage;
    }

    public record Terms(String clientAlias,String commitment,String deliveryDate,String zone) {}
    public record Offer(long version,long sourceRevision,Terms terms) {}
    public record Confirmation(Offer offer,String reference,long recordedMs) {}
    public record FollowUp(String nextStep,String followDate,String zone) {}
    public record Snapshot(long lastVersion,Offer draft,Confirmation confirmed,FollowUp followUp) {
        // A proposed change never moves an already agreed deadline.
        Offer effective() { return confirmed==null?draft:confirmed.offer(); }
    }
    public record Change(long revision,long goalRevision,String kind,boolean paused,long createdMs,Snapshot snapshot) {}
    public record Detail(String goalId,String title,long goalRevision,boolean deleted,Change latest) {}
    public record Item(String goalId,String title,boolean deleted,String clientAlias,long version,
                       boolean confirmed,Long pendingVersion,String deliveryDate,String zone,FollowUp followUp) {}
    public record Page<T>(List<T> items,boolean more) {}
    public record Save(Long expectedRevision,Long goalRevision,Terms terms,FollowUp followUp) {}
    public record Decision(Long expectedRevision,Long goalRevision,String action,Long draftVersion,String reference) {}

    static String text(String input,int max,boolean required) {
        String value=Objects.toString(input,"").strip();
        if((required && value.isBlank()) || value.length()>max || value.indexOf(0)>=0)
            throw new IllegalArgumentException("Check the business fields and their length.");
        return value;
    }

    private static String zone(String value) {
        if(value==null || !ZONES.contains(value))
            throw new IllegalArgumentException("Choose a time zone such as Asia/Tokyo or UTC.");
        return value;
    }

    private static String date(String input,String zone) {
        if(input==null || input.isBlank())return null;
        try {
            LocalDate value=LocalDate.parse(input);
            if(value.getYear()>0 && value.getYear()<=9999 &&
                    value.atStartOfDay(ZoneId.of(zone)).toLocalDate().equals(value))return value.toString();
        } catch(DateTimeException ignored) { }
        throw new IllegalArgumentException("Choose a valid date in the selected time zone.");
    }

    private static Long start(String date,String zone) {
        return date==null?null:LocalDate.parse(date).atStartOfDay(ZoneId.of(zone)).toInstant().toEpochMilli();
    }

    private static Long nextDate(Snapshot snapshot) {
        var terms=snapshot.effective().terms();
        var follow=snapshot.followUp();
        Long delivery=start(terms.deliveryDate(),terms.zone());
        Long action=start(follow.followDate(),follow.zone());
        if(delivery==null)return action;
        if(action==null)return delivery;
        return Math.min(delivery,action);
    }

    private Change change(ResultSet row,int index) throws SQLException {
        return new Change(row.getLong("revision"),row.getLong("goal_revision"),row.getString("change_kind"),
                row.getBoolean("paused"),row.getLong("created_ms"),goals.decode(row.getString("snapshot_json"),Snapshot.class));
    }

    private Change latest(Draft wish) {
        return goals.jdbc().query("""
                SELECT * FROM goal_business_revision WHERE goal_id=? AND actor=? ORDER BY revision DESC LIMIT 1
                """,this::change,wish.id(),wish.actor()).stream().findFirst().orElse(null);
    }

    private Detail detail(Draft wish,Change latest) {
        return new Detail(wish.id(),wish.title(),wish.revision(),wish.deleted(),latest);
    }

    @Transactional(readOnly=true)
    public Detail read(String actor,String id) {
        var wish=goals.get(id,actor);
        return detail(wish,latest(wish));
    }

    private GoalDelivery.Source source(Draft wish) {
        String execution=workflows.secretaryExecutionForWish(wish.actor(),wish.id());
        if(execution==null)execution=goals.jdbc().queryForList("""
                SELECT execution_id FROM goal_manager_turn WHERE goal_id=? AND execution_id IS NOT NULL
                ORDER BY source_revision DESC LIMIT 1
                """,String.class,wish.id()).stream().findFirst().orElse(null);
        if(execution==null)return null;
        String task=workflows.completedTaskForDelivery(execution).orElse(null);
        if(task==null)return null;
        // Resolve the actual last attempt, never a successful report left by an earlier attempt.
        return goals.jdbc().query("""
                SELECT t.subject_id,a.id,a.attempt_no,a.result_revision,a.completion_verdict,a.completion_summary,b.manifest_json
                FROM work_task t JOIN execution_attempt a ON a.task_id=t.id AND a.attempt_no=t.attempt_no
                LEFT JOIN task_output_bundle b ON b.attempt_id=a.id AND b.task_id=t.id
                WHERE t.id=? AND t.subject_id=? AND t.state='COMPLETED' AND a.state='COMPLETED'
                  AND a.completion_verdict IN ('PASS','REPAIR_REQUIRED') AND a.completion_summary IS NOT NULL
                """,(row,n)->{
            String run=row.getString("subject_id"),attempt=row.getString("id"),result=row.getString("result_revision");
            String verdict=row.getString("completion_verdict"),report=row.getString("completion_summary");
            String digest=AuthorityRepository.hash(goals.encode(new Object[]{
                run,task,attempt,result,verdict,report,row.getString("manifest_json")}));
            String excerpt=report.codePointCount(0,report.length())>480?report.substring(0,report.offsetByCodePoints(0,480))+"…":report;
            return new GoalDelivery.Source(run,task,attempt,row.getInt("attempt_no"),result,verdict,excerpt,digest);
        },task,execution).stream().findFirst().orElse(null);
    }

    private GoalDelivery delivery(Draft wish,Change current) {
        if(current==null || current.snapshot().confirmed()==null)
            throw new IllegalStateException("Record the agreed terms first.");
        var entries=goals.jdbc().query("""
                SELECT d.entry_json FROM goal_delivery d JOIN goal_business_revision b
                  ON b.goal_id=d.goal_id AND b.revision=d.business_revision
                WHERE d.goal_id=? AND b.actor=? ORDER BY d.entry_no
                """,(row,n)->goals.decode(row.getString(1),GoalDelivery.Entry.class),wish.id(),wish.actor());
        return GoalDelivery.view(detail(wish,current),wish.deleted()?null:source(wish),entries);
    }

    @Transactional(readOnly=true)
    public GoalDelivery delivery(String actor,String id) {
        var wish=goals.get(id,actor);
        return delivery(wish,latest(wish));
    }

    public record ModelEstimate(String currency,String amount,long calls) {}
    public record Economics(Long recordedMinutes,Map<String,String> directExpenses,
                            long internalRepairs,long clientRepairs,List<ModelEstimate> modelEstimates,
                            long callsWithoutEstimate) {}

    @Transactional(readOnly=true)
    public Economics economics(String actor,String id) {
        var wish=goals.get(id,actor);
        var view=delivery(wish,latest(wish));
        var voided=new HashSet<Integer>();
        for(var entry:view.entries()) {
            if("VOID".equals(entry.kind()))voided.add(entry.target());
        }
        long minutes=0;
        var expenses=new TreeMap<String,BigDecimal>();
        long internalRepairs=0;
        var clientRepairs=new HashSet<Integer>();
        for(var entry:view.entries()) {
            if(voided.contains(entry.id()))continue;
            var fields=entry.fields();
            switch(entry.kind()) {
                case "EFFORT" -> minutes+=Long.parseLong(fields.get("minutes"));
                case "EXPENSE" -> expenses.merge(fields.get("currency"),new BigDecimal(fields.get("amount")),
                        BigDecimal::add);
                case "REVIEW" -> { if("REPAIR".equals(fields.get("result")))internalRepairs++; }
                case "REPLY" -> { if("REPAIR".equals(fields.get("result")))clientRepairs.add(entry.target()); }
            }
        }
        var directExpenses=new LinkedHashMap<String,String>();
        expenses.forEach((currency,amount)->directExpenses.put(currency,amount.toPlainString()));
        // Include older assignments and all attempts. The latest estimate supersedes earlier revisions.
        var modelCosts=goals.jdbc().query("""
                SELECT e.currency,SUM(e.cost_micros) AS total,COUNT(*) AS calls
                FROM workflow_execution r
                JOIN work_task t ON t.subject_id=r.id AND t.subject_type='flexible-plan'
                JOIN model_usage_request u ON u.task_id=t.id
                LEFT JOIN model_usage_estimate e ON e.attempt_id=u.attempt_id AND e.request_id=u.request_id
                    AND e.estimate_revision=(SELECT MAX(previous.estimate_revision) FROM model_usage_estimate previous
                        WHERE previous.attempt_id=u.attempt_id AND previous.request_id=u.request_id)
                WHERE r.actor=? AND (r.id=? OR EXISTS (
                    SELECT 1 FROM goal_manager_turn turn WHERE turn.goal_id=? AND turn.execution_id=r.id))
                GROUP BY e.currency ORDER BY e.currency
                """,(row,n)->{
            String currency=row.getString("currency");
            String amount=currency==null?null:row.getBigDecimal("total").movePointLeft(6).stripTrailingZeros().toPlainString();
            return new ModelEstimate(currency,amount,row.getLong("calls"));
        },actor,workflows.secretaryExecutionForWish(actor,id),id);
        long missing=modelCosts.stream().filter(cost->cost.currency()==null).mapToLong(ModelEstimate::calls).sum();
        return new Economics(minutes==0?null:minutes,directExpenses,internalRepairs,clientRepairs.size(),
                modelCosts.stream().filter(cost->cost.currency()!=null).toList(),missing);
    }

    @Transactional(readOnly=true)
    public GoalMethod method(String actor,String id,int entry) {
        var wish=goals.get(id,actor);
        var current=latest(wish);
        if(wish.deleted() || current==null || current.paused())
            throw new IllegalStateException("Open an active business record first.");
        return GoalMethod.from(delivery(wish,current).savedMethod(entry).fields());
    }

    public record TrialRole(String name,String purpose,String acceptance,List<String> requiredCapabilities) {}

    @Transactional(readOnly=true)
    public TrialRole trialRole(String actor,String id,int proposal) {
        var wish=goals.get(id,actor);
        var current=latest(wish);
        if(wish.deleted() || current==null || current.paused())
            throw new IllegalStateException("Open an active business record first.");
        var fields=delivery(wish,current).passedTrial(proposal).fields();
        return new TrialRole(fields.get("name"),fields.get("duties"),fields.get("checks"),
                List.of(fields.get("capabilities").split(",")));
    }

    @Transactional
    public GoalDelivery recordDelivery(String actor,String id,GoalDelivery.Add input) {
        if(input==null)throw new IllegalArgumentException("Choose a delivery action.");
        var wish=lock(actor,id,input.goalRevision());
        var current=check(wish,input.expectedRevision());
        if(current!=null && current.paused())throw new IllegalStateException("Resume follow-up before editing.");
        var before=delivery(wish,current);
        var entry=before.next(input,GoalRepository.now());
        if(entry.id()<=before.entries().size())return before;
        if(entry.kind().equals("TRIAL_PROPOSAL") || entry.kind().equals("TRIAL_START")){
            var proposal=entry.kind().equals("TRIAL_START")?before.entries().get(entry.target()-1):entry;
            var gap=assignments(actor,"",0,Instant.now()).hiringGaps().stream()
                    .filter(g->String.join(",",g.capabilities()).equals(proposal.fields().get("capabilities"))
                            && g.sources().stream().anyMatch(s->s.goalId().equals(id)))
                    .findFirst().orElseThrow(()->new IllegalStateException("The repeated capability gap is no longer confirmed."));
            String evidence=goals.encode(gap.sources());
            if(entry.kind().equals("TRIAL_START")){
                if(!evidence.equals(proposal.fields().get("evidence")))
                    throw new IllegalStateException("The trial evidence changed. Review a new proposal.");
                var trialInput=proposal.fields().get("trialInput");
                if(trialInput!=null) {
                    var execution=workflows.startSkillTrial(proposal.fields().get("name"),proposal.fields().get("duties"),
                            proposal.fields().get("sample"),trialInput,proposal.fields().get("checks"));
                    var fields=new LinkedHashMap<>(entry.fields());
                    fields.put("executionId",execution.id);
                    entry=new GoalDelivery.Entry(entry.id(),entry.version(),entry.createdMs(),entry.kind(),entry.target(),fields,null);
                }
            } else {
                var fields=new LinkedHashMap<>(entry.fields());
                fields.put("evidence",evidence);
                entry=new GoalDelivery.Entry(entry.id(),entry.version(),entry.createdMs(),entry.kind(),entry.target(),fields,null);
            }
        }
        if(Set.of("TRIAL_REVIEW","TRIAL_EXIT").contains(entry.kind())) {
            String execution=before.trialExecution(entry.target());
            if(execution!=null) {
                var run=workflows.view(execution).run();
                boolean finished=Set.of("COMPLETED","FAILED","STOPPED").contains(run.state);
                if(entry.kind().equals("TRIAL_REVIEW") && !finished)
                    throw new IllegalStateException("Wait for the skill trial to finish before recording its result.");
                if(entry.kind().equals("TRIAL_REVIEW") && "PASS".equals(entry.fields().get("result"))
                        && (!"COMPLETED".equals(run.state) || !run.events.stream().filter(e->e.type().equals("RESULT"))
                        .map(WorkflowRuns.Event::node).collect(java.util.stream.Collectors.toSet()).containsAll(Set.of("draft","trial"))))
                    throw new IllegalStateException("A passed skill trial needs both the draft and the work product.");
                if(entry.kind().equals("TRIAL_EXIT") && !Set.of("COMPLETED","STOPPED","STOPPING").contains(run.state))
                    workflows.control(run.id,run.version,"stop",null);
            }
        }
        if(entry.kind().equals("METHOD") || entry.kind().equals("CASE_DRAFT")){
            var grant=entry.kind().equals("CASE_DRAFT")?before.entries().get(entry.target()-1):null;
            int reply=grant==null?entry.target():grant.target();
            var review=before.acceptedReview(reply);
            // Use the agreement at review time. A later amendment may even have changed the alias.
            String saved=goals.jdbc().queryForObject("""
                    SELECT b.snapshot_json FROM goal_delivery d JOIN goal_business_revision b
                      ON b.goal_id=d.goal_id AND b.revision=d.business_revision
                    WHERE d.goal_id=? AND d.entry_no=? AND b.actor=?
                    """,String.class,id,review.id(),actor);
            GoalMethod.check(entry.fields(),goals.decode(saved,Snapshot.class).confirmed(),review,
                    before.entries().get(reply-1));
            if(grant!=null) {
                String reference=grant.fields().get("reference");
                if(entry.fields().values().stream().anyMatch(value->value.equalsIgnoreCase(reference)
                        || reference.length()>=8 && value.contains(reference)))
                    throw new IllegalArgumentException("Remove the permission reference from the case study.");
            }
        }
        goals.jdbc().update("INSERT INTO goal_delivery(goal_id,entry_no,business_revision,entry_json) VALUES(?,?,?,?)",
                id,entry.id(),current.revision(),goals.encode(entry));
        var entries=new java.util.ArrayList<>(before.entries());
        entries.add(entry);
        return GoalDelivery.view(before.business(),before.source(),entries);
    }

    private static int offset(int page) {
        if(page<0 || page>1_000_000)throw new IllegalArgumentException("Invalid page.");
        return page*PAGE_SIZE;
    }

    private static <T> Page<T> page(List<T> items) {
        return new Page<>(items.stream().limit(PAGE_SIZE).toList(),items.size()>PAGE_SIZE);
    }

    @Transactional(readOnly=true)
    public Page<Change> history(String actor,String id,int page) {
        goals.get(id,actor);
        return page(goals.jdbc().query("""
                SELECT * FROM goal_business_revision WHERE goal_id=? AND actor=?
                ORDER BY revision DESC LIMIT ? OFFSET ?
                """,this::change,id,actor,PAGE_SIZE+1,offset(page)));
    }

    /** Include an archived wish so deleting a wish cannot silently hide an existing commitment. */
    @Transactional(readOnly=true)
    public Page<Item> list(String actor,boolean paused,int page) {
        return page(goals.jdbc().query("""
                SELECT r.goal_id,g.title,g.deleted,r.snapshot_json
                FROM goal_business_revision r JOIN goal_draft g ON g.id=r.goal_id AND g.actor=r.actor
                WHERE r.actor=? AND r.paused=? AND r.revision=(
                    SELECT MAX(v.revision) FROM goal_business_revision v WHERE v.goal_id=r.goal_id)
                ORDER BY CASE WHEN r.next_date_ms IS NULL THEN 1 ELSE 0 END,r.next_date_ms,r.created_ms DESC,r.goal_id
                LIMIT ? OFFSET ?
                """,(row,index)->item(row.getString("goal_id"),row.getString("title"),row.getBoolean("deleted"),
                        goals.decode(row.getString("snapshot_json"),Snapshot.class)),actor,paused,PAGE_SIZE+1,offset(page)));
    }

    static Item item(String id,String title,boolean deleted,Snapshot snapshot) {
        Offer effective=snapshot.effective();
        Terms terms=effective.terms();
        return new Item(id,title,deleted,terms.clientAlias(),effective.version(),snapshot.confirmed()!=null,
                snapshot.draft()==null?null:snapshot.draft().version(),terms.deliveryDate(),terms.zone(),snapshot.followUp());
    }

    @Transactional(readOnly=true)
    public BusinessBriefing briefing(String actor,String view,int page,Instant now) {
        var active=active(actor,now);
        return BusinessBriefing.page(active.lines(),active.paused(),view,page,now);
    }

    @Transactional(readOnly=true)
    public BusinessAssignments assignments(String actor,String first,int page,Instant now) {
        if(page<0 || page>1_000_000)throw new IllegalArgumentException("Invalid page.");
        var active=active(actor,now);
        var online=workers.online(now.minus(WorkerLiveness.HEARTBEAT_WINDOW));
        return BusinessAssignments.plan(active,goals,usage,online,fleet.snapshot().availableSlots(),first,page);
    }

    record Active(String actor,Instant now,List<BusinessBriefing.Line> lines,int paused,
                  Map<String,WorkflowRuns.WishExecution> executions) {}

    /** Both views use the same agreement, effective replies and current execution before paging. */
    private Active active(String actor,Instant now) {
        var executions=workflows.wishExecutions(actor,now.toEpochMilli());
        return goals.jdbc().query("""
                SELECT r.*,g.title,g.deleted,g.revision AS wish_revision,d.entry_json
                FROM goal_business_revision r JOIN goal_draft g ON g.id=r.goal_id AND g.actor=r.actor
                LEFT JOIN goal_delivery d ON d.goal_id=r.goal_id AND r.paused=FALSE
                  AND EXISTS (SELECT 1 FROM goal_business_revision b
                              WHERE b.goal_id=d.goal_id AND b.revision=d.business_revision AND b.actor=r.actor)
                WHERE r.actor=? AND r.revision=(
                    SELECT MAX(v.revision) FROM goal_business_revision v WHERE v.goal_id=r.goal_id)
                ORDER BY r.goal_id,d.entry_no
                """,rs->{
            var lines=new java.util.ArrayList<BusinessBriefing.Line>();
            int paused=0;
            boolean more=rs.next();
            while(more) {
                if(rs.getBoolean("paused")) {
                    paused++;
                    more=rs.next();
                    continue;
                }
                String id=rs.getString("goal_id");
                var detail=new Detail(id,rs.getString("title"),rs.getLong("wish_revision"),rs.getBoolean("deleted"),change(rs,0));
                var entries=new java.util.ArrayList<GoalDelivery.Entry>();
                do {
                    String json=rs.getString("entry_json");
                    if(json!=null)entries.add(goals.decode(json,GoalDelivery.Entry.class));
                    more=rs.next();
                } while(more && id.equals(rs.getString("goal_id")));
                var execution=executions.get(id);
                lines.add(BusinessBriefing.line(detail,execution==null?null:execution.state(),entries,now));
            }
            return new Active(actor,now,lines,paused,executions);
        },actor);
    }

    private Draft lock(String actor,String id,Long goalRevision) {
        var wish=goals.get(id,actor);
        if(wish.deleted())throw new IllegalStateException("Restore this wish before editing its business record.");
        if(goalRevision==null || wish.revision()!=goalRevision)
            throw new IllegalStateException("The wish changed. Reload the wish before saving.");
        // Serializes business edits with each other and with deletion/restore, without revising the wish.
        goals.lock(wish);
        return wish;
    }

    private Change check(Draft wish,Long expected) {
        var current=latest(wish);
        if(expected==null || expected!=(current==null?0L:current.revision()))
            throw new IllegalStateException("The business record changed. Check the latest version.");
        return current;
    }

    private Detail append(Draft wish,long revision,String action,boolean paused,Snapshot value,long now) {
        goals.jdbc().update("""
                INSERT INTO goal_business_revision(goal_id,revision,actor,goal_revision,change_kind,
                    snapshot_json,paused,next_date_ms,created_ms) VALUES(?,?,?,?,?,?,?,?,?)
                """,wish.id(),revision,wish.actor(),wish.revision(),action,goals.encode(value),paused,nextDate(value),now);
        return detail(wish,new Change(revision,wish.revision(),action,paused,now,value));
    }

    @Transactional
    public Detail save(String actor,String id,Save input) {
        if(input==null || input.terms()==null || input.followUp()==null)
            throw new IllegalArgumentException("Enter an agreement and follow-up details.");
        var wish=lock(actor,id,input.goalRevision());
        var current=check(wish,input.expectedRevision());
        if(current!=null && current.paused())throw new IllegalStateException("Resume follow-up before editing.");
        var t=input.terms();
        String zone=zone(t.zone());
        var terms=new Terms(text(t.clientAlias(),80,true),text(t.commitment(),3000,true),date(t.deliveryDate(),zone),zone);
        var next=input.followUp();
        String followZone=zone(next.zone());
        String followDate=date(next.followDate(),followZone);
        var follow=new FollowUp(text(next.nextStep(),500,followDate!=null),followDate,followZone);
        var previous=current==null?new Snapshot(0,null,null,null):current.snapshot();
        var draft=previous.draft();
        var confirmed=previous.confirmed();
        long version=previous.lastVersion();
        var editing=draft!=null?draft:previous.effective();
        boolean changed=editing==null || !terms.equals(editing.terms());
        if(changed) {
            if(confirmed!=null && terms.equals(confirmed.offer().terms()))
                throw new IllegalArgumentException("Withdraw the pending change to keep the confirmed agreement.");
            draft=new Offer(++version,wish.revision(),terms);
        } else if(follow.equals(previous.followUp()))return detail(wish,current);
        return append(wish,input.expectedRevision()+1,changed?"DRAFT":"FOLLOW_UP",false,
                new Snapshot(version,draft,confirmed,follow),GoalRepository.now());
    }

    @Transactional
    public Detail decide(String actor,String id,Decision input) {
        if(input==null || input.action()==null)throw new IllegalArgumentException("Select a business action.");
        var wish=lock(actor,id,input.goalRevision());
        var current=check(wish,input.expectedRevision());
        if(current==null)throw new IllegalStateException("Save a business record first.");
        var snapshot=current.snapshot();
        var draft=snapshot.draft();
        var confirmed=snapshot.confirmed();
        long now=GoalRepository.now();
        if(current.paused() && !input.action().equals("RESUME"))
            throw new IllegalStateException("Resume follow-up before editing.");
        switch(input.action()) {
            case "CONFIRM","WITHDRAW" -> {
                if(draft==null || input.draftVersion()==null || input.draftVersion()!=draft.version())
                    throw new IllegalStateException("The draft version changed. Check the latest version.");
                if(input.action().equals("CONFIRM")) {
                    String reference=text(input.reference(),240,true);
                    confirmed=new Confirmation(draft,reference,now);
                } else if(confirmed==null)throw new IllegalStateException("There is no confirmed agreement to keep.");
                draft=null;
            }
            case "PAUSE" -> { }
            case "RESUME" -> {
                if(!current.paused())throw new IllegalStateException("Follow-up is already active.");
            }
            default -> throw new IllegalArgumentException("Select a business action.");
        }
        return append(wish,current.revision()+1,input.action(),input.action().equals("PAUSE"),
                new Snapshot(snapshot.lastVersion(),draft,confirmed,snapshot.followUp()),now);
    }
}
