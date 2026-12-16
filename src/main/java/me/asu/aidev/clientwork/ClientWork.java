package me.asu.aidev.clientwork;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.UUID;

@Service
public class ClientWork {
    private static final int PAGE_SIZE=12;
    private static final Set<String> ZONES=ZoneId.getAvailableZoneIds();
    private final AuthorityRepository db;

    public ClientWork(AuthorityRepository db) { this.db=db; }

    private record Record(String id,String actor,String title,String taskId) {}
    public record Create(String title,Terms terms,FollowUp followUp) {}
    public record Link(String taskId,String expectedTaskId) {}

    public record Terms(String clientAlias,String commitment,String deliveryDate,String zone) {}
    public record Offer(long version,Terms terms) {}
    public record Confirmation(Offer offer,String reference,long recordedMs) {}
    public record FollowUp(String nextStep,String followDate,String zone) {}
    public record Snapshot(long lastVersion,Offer draft,Confirmation confirmed,FollowUp followUp) {
        // A proposed change never moves an already agreed deadline.
        Offer effective() { return confirmed==null?draft:confirmed.offer(); }
    }
    public record Change(long revision,String kind,boolean paused,long createdMs,Snapshot snapshot) {}
    public record Detail(String id,String title,String taskId,Change latest) {}
    public record Item(String id,String title,String clientAlias,long version,
                       boolean confirmed,Long pendingVersion,String deliveryDate,String zone,FollowUp followUp) {}
    public record Page<T>(List<T> items,boolean more) {}
    public record Save(Long expectedRevision,Terms terms,FollowUp followUp) {}
    public record Decision(Long expectedRevision,String action,Long draftVersion,String reference) {}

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
        return new Change(row.getLong("revision"),row.getString("change_kind"),
                row.getBoolean("paused"),row.getLong("created_ms"),db.decode(row.getString("snapshot_json"),Snapshot.class));
    }

    private Change latest(Record record) {
        return db.jdbc().query("""
                SELECT * FROM client_work_revision WHERE client_work_id=? AND actor=? ORDER BY revision DESC LIMIT 1
                """,this::change,record.id(),record.actor()).stream().findFirst().orElse(null);
    }

    private Detail detail(Record record,Change latest) {
        return new Detail(record.id(),record.title(),record.taskId(),latest);
    }

    @Transactional(readOnly=true)
    public Detail read(String actor,String id) {
        var record=readRecord(actor,id);
        return detail(record,latest(record));
    }

    private boolean ownsTask(String actor,String id) {
        return !db.jdbc().queryForList("""
                SELECT t.id FROM work_task t
                WHERE t.id=? AND ((t.subject_type='user-task' AND t.subject_id=?)
                   OR (t.subject_type='goal-task' AND EXISTS
                       (SELECT 1 FROM goal_draft g WHERE g.id=t.subject_id AND g.actor=?)))
                """,String.class,id,actor,actor).isEmpty();
    }

    private ClientDelivery.Source source(Record record) {
        String task=record.taskId();
        if(task==null || !ownsTask(record.actor(),task))return null;
        return db.jdbc().query("""
                SELECT a.id,a.attempt_no,a.result_revision,a.completion_verdict,a.completion_summary,b.manifest_json
                FROM work_task t JOIN execution_attempt a ON a.task_id=t.id AND a.attempt_no=t.attempt_no
                LEFT JOIN task_output_bundle b ON b.attempt_id=a.id AND b.task_id=t.id
                WHERE t.id=? AND t.state='COMPLETED' AND a.state='COMPLETED'
                  AND a.completion_verdict IN ('PASS','REPAIR_REQUIRED') AND a.completion_summary IS NOT NULL
                """,(row,n)->{
            String attempt=row.getString("id"),result=row.getString("result_revision");
            String verdict=row.getString("completion_verdict"),report=row.getString("completion_summary");
            String digest=AuthorityRepository.hash(db.encode(new Object[]{task,attempt,result,verdict,report,row.getString("manifest_json")}));
            String excerpt=report.codePointCount(0,report.length())>480?report.substring(0,report.offsetByCodePoints(0,480))+"…":report;
            return new ClientDelivery.Source(task,attempt,row.getInt("attempt_no"),result,verdict,excerpt,digest);
        },task).stream().findFirst().orElse(null);
    }

    private ClientDelivery delivery(Record record,Change current) {
        if(current==null || current.snapshot().confirmed()==null)
            throw new IllegalStateException("Record the agreed terms first.");
        var entries=db.jdbc().query("""
                SELECT d.entry_json FROM client_work_delivery d JOIN client_work_revision b
                  ON b.client_work_id=d.client_work_id AND b.revision=d.business_revision
                WHERE d.client_work_id=? AND b.actor=? ORDER BY d.entry_no
                """,(row,n)->db.decode(row.getString(1),ClientDelivery.Entry.class),record.id(),record.actor());
        return ClientDelivery.view(detail(record,current),source(record),entries);
    }

    @Transactional(readOnly=true)
    public ClientDelivery delivery(String actor,String id) {
        var record=readRecord(actor,id);
        return delivery(record,latest(record));
    }

    public record ModelEstimate(String currency,String amount,long calls) {}
    public record Economics(Long recordedMinutes,Map<String,String> directExpenses,
                            long internalRepairs,long clientRepairs,List<ModelEstimate> modelEstimates,
                            long callsWithoutEstimate) {}

    @Transactional(readOnly=true)
    public Economics economics(String actor,String id) {
        var record=readRecord(actor,id);
        var view=delivery(record,latest(record));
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
        var modelCosts=db.jdbc().query("""
                SELECT e.currency,SUM(e.cost_micros) AS total,COUNT(*) AS calls
                FROM model_usage_request u
                LEFT JOIN model_usage_estimate e ON e.attempt_id=u.attempt_id AND e.request_id=u.request_id
                    AND e.estimate_revision=(SELECT MAX(previous.estimate_revision) FROM model_usage_estimate previous
                        WHERE previous.attempt_id=u.attempt_id AND previous.request_id=u.request_id)
                WHERE u.task_id=?
                GROUP BY e.currency ORDER BY e.currency
                """,(row,n)->{
            String currency=row.getString("currency");
            String amount=currency==null?null:row.getBigDecimal("total").movePointLeft(6).stripTrailingZeros().toPlainString();
            return new ModelEstimate(currency,amount,row.getLong("calls"));
        },record.taskId()!=null && ownsTask(actor,record.taskId())?record.taskId():null);
        long missing=modelCosts.stream().filter(cost->cost.currency()==null).mapToLong(ModelEstimate::calls).sum();
        return new Economics(minutes==0?null:minutes,directExpenses,internalRepairs,clientRepairs.size(),
                modelCosts.stream().filter(cost->cost.currency()!=null).toList(),missing);
    }

    @Transactional
    public ClientDelivery recordDelivery(String actor,String id,ClientDelivery.Add input) {
        if(input==null)throw new IllegalArgumentException("Choose a delivery action.");
        var record=lock(actor,id);
        var current=check(record,input.expectedRevision());
        if(current!=null && current.paused())throw new IllegalStateException("Resume follow-up before editing.");
        var before=delivery(record,current);
        var entry=before.next(input,System.currentTimeMillis());
        if(entry.id()<=before.entries().size())return before;
        db.jdbc().update("INSERT INTO client_work_delivery(client_work_id,entry_no,business_revision,entry_json) VALUES(?,?,?,?)",
                id,entry.id(),current.revision(),db.encode(entry));
        var entries=new java.util.ArrayList<>(before.entries());
        entries.add(entry);
        return ClientDelivery.view(before.business(),before.source(),entries);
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
        readRecord(actor,id);
        return page(db.jdbc().query("""
                SELECT * FROM client_work_revision WHERE client_work_id=? AND actor=?
                ORDER BY revision DESC LIMIT ? OFFSET ?
                """,this::change,id,actor,PAGE_SIZE+1,offset(page)));
    }

    @Transactional(readOnly=true)
    public Page<Item> list(String actor,boolean paused,int page) {
        return page(db.jdbc().query("""
                SELECT r.client_work_id,g.title,r.snapshot_json
                FROM client_work_revision r JOIN client_work g ON g.id=r.client_work_id AND g.actor=r.actor
                WHERE r.actor=? AND r.paused=? AND r.revision=(
                    SELECT MAX(v.revision) FROM client_work_revision v WHERE v.client_work_id=r.client_work_id)
                ORDER BY CASE WHEN r.next_date_ms IS NULL THEN 1 ELSE 0 END,r.next_date_ms,r.created_ms DESC,r.client_work_id
                LIMIT ? OFFSET ?
                """,(row,index)->item(row.getString("client_work_id"),row.getString("title"),
                        db.decode(row.getString("snapshot_json"),Snapshot.class)),actor,paused,PAGE_SIZE+1,offset(page)));
    }

    static Item item(String id,String title,Snapshot snapshot) {
        Offer effective=snapshot.effective();
        Terms terms=effective.terms();
        return new Item(id,title,terms.clientAlias(),effective.version(),snapshot.confirmed()!=null,
                snapshot.draft()==null?null:snapshot.draft().version(),terms.deliveryDate(),terms.zone(),snapshot.followUp());
    }

    private Record readRecord(String actor,String id) {
        return db.jdbc().query("SELECT id,actor,title,task_id FROM client_work WHERE id=? AND actor=?",
                (row,n)->new Record(row.getString("id"),row.getString("actor"),row.getString("title"),row.getString("task_id")),
                id,actor).stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Client work not found."));
    }

    private Record lock(String actor,String id) {
        int count=db.jdbc().update("UPDATE client_work SET id=id WHERE id=? AND actor=?",id,actor);
        if(count!=1)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Client work not found.");
        return readRecord(actor,id);
    }

    @Transactional
    public Detail create(String actor,Create input) {
        if(input==null)throw new IllegalArgumentException("Enter a title and agreement.");
        String id=UUID.randomUUID().toString();
        db.jdbc().update("INSERT INTO client_work(id,actor,title) VALUES(?,?,?)",id,actor,text(input.title(),160,true));
        return save(actor,id,new Save(0L,input.terms(),input.followUp()));
    }

    @Transactional
    public Detail link(String actor,String id,Link input) {
        if(input==null)throw new IllegalArgumentException("Choose a task.");
        var record=lock(actor,id);
        if(!Objects.equals(record.taskId(),input.expectedTaskId()))
            throw new IllegalStateException("The linked task changed. Reload the record.");
        String task=text(input.taskId(),64,false);
        if(!task.isEmpty() && !ownsTask(actor,task))throw new IllegalArgumentException("Choose one of your tasks.");
        db.jdbc().update("UPDATE client_work SET task_id=? WHERE id=? AND actor=?",task.isEmpty()?null:task,id,actor);
        return read(actor,id);
    }

    private Change check(Record record,Long expected) {
        var current=latest(record);
        if(expected==null || expected!=(current==null?0L:current.revision()))
            throw new IllegalStateException("The business record changed. Check the latest version.");
        return current;
    }

    private Detail append(Record record,long revision,String action,boolean paused,Snapshot value,long now) {
        db.jdbc().update("""
                INSERT INTO client_work_revision(client_work_id,revision,actor,change_kind,
                    snapshot_json,paused,next_date_ms,created_ms) VALUES(?,?,?,?,?,?,?,?)
                """,record.id(),revision,record.actor(),action,db.encode(value),paused,nextDate(value),now);
        return detail(record,new Change(revision,action,paused,now,value));
    }

    @Transactional
    public Detail save(String actor,String id,Save input) {
        if(input==null || input.terms()==null || input.followUp()==null)
            throw new IllegalArgumentException("Enter an agreement and follow-up details.");
        var record=lock(actor,id);
        var current=check(record,input.expectedRevision());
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
            draft=new Offer(++version,terms);
        } else if(follow.equals(previous.followUp()))return detail(record,current);
        return append(record,input.expectedRevision()+1,changed?"DRAFT":"FOLLOW_UP",false,
                new Snapshot(version,draft,confirmed,follow),System.currentTimeMillis());
    }

    @Transactional
    public Detail decide(String actor,String id,Decision input) {
        if(input==null || input.action()==null)throw new IllegalArgumentException("Select a business action.");
        var record=lock(actor,id);
        var current=check(record,input.expectedRevision());
        if(current==null)throw new IllegalStateException("Save a business record first.");
        var snapshot=current.snapshot();
        var draft=snapshot.draft();
        var confirmed=snapshot.confirmed();
        long now=System.currentTimeMillis();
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
        return append(record,current.revision()+1,input.action(),input.action().equals("PAUSE"),
                new Snapshot(snapshot.lastVersion(),draft,confirmed,snapshot.followUp()),now);
    }
}
