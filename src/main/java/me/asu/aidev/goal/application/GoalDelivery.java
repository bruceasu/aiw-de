package me.asu.aidev.goal.application;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One wish, in recording order. A target always names an earlier entry in this same list. */
public record GoalDelivery(GoalBusiness.Detail business, Source source, List<Entry> entries, Balance balance,
                           List<Integer> acceptedReplies, List<Reuse> reuse, List<QualityVersion> quality, List<HiringTrial> hiringTrials) {
    public record Source(String executionId,String taskId,String attemptId,int attemptNo,String resultRevision,
                         String verdict,String excerpt,String digest) {}
    public record Add(Long goalRevision,Long expectedRevision,Integer expectedCount,String kind,Integer target,
                      Map<String,String> fields,String sourceDigest) {}
    public record Entry(int id,long version,long createdMs,String kind,Integer target,Map<String,String> fields,Source source) {}
    public record Balance(Entry due,List<Integer> receipts,int pending,String verified,String remaining) {}
    public record Reuse(int replyId, String purpose, int permissionId, Integer draftId, boolean done) {}
    public record QualityVersion(int reviewId,Integer sentId,Integer currentReplyId,List<Integer> repairReplyIds) {}
    public record HiringTrial(int proposalId,String state,Integer decisionId) {}

    static GoalDelivery view(GoalBusiness.Detail business,Source source,List<Entry> entries) {
        // A corrected receipt supersedes its earlier reading. Both stay in the history.
        Entry due=null;
        var receipts=new LinkedHashMap<Integer,Entry>();
        var replies=new LinkedHashMap<Integer,Entry>();
        var sent=new HashMap<Integer,Integer>();
        var repairs=new HashMap<Integer,List<Integer>>();
        for(var entry:entries) {
            if(entry.kind.equals("DUE"))due=entry;
            if(entry.kind.equals("RECEIPT") || entry.kind.equals("VOID"))receipts.remove(entry.target);
            if(entry.kind.equals("RECEIPT"))receipts.put(entry.id,entry);
            // A late entry can describe an earlier reply. Equal times use recording order.
            if(entry.kind.equals("SENT"))sent.put(entry.target,entry.id);
            if(entry.kind.equals("REPLY")) {
                if("REPAIR".equals(entry.fields.get("result")))
                    repairs.computeIfAbsent(entry.target,ignored->new ArrayList<>()).add(entry.id);
                replies.merge(entry.target,entry,(previous,next)->
                    Instant.parse(previous.fields.get("occurredAt")).isAfter(Instant.parse(next.fields.get("occurredAt")))
                            ?previous:next);
            }
        }
        BigDecimal verified=BigDecimal.ZERO;
        int pending=0;
        for(var row:receipts.values()) {
            if("VERIFIED".equals(row.fields.get("result")))verified=verified.add(new BigDecimal(row.fields.get("amount")));
            else pending++;
        }
        long version=business.latest().snapshot().confirmed().offer().version();
        String remaining=due==null || due.version!=version ? null
                :new BigDecimal(due.fields.get("amount")).subtract(verified).toPlainString();
        var balance=new Balance(due,List.copyOf(receipts.keySet()),pending,verified.toPlainString(),remaining);
        var accepted=replies.values().stream().filter(e->"ACCEPTED".equals(e.fields.get("result"))).map(Entry::id).toList();
        var active=new LinkedHashMap<Integer,Reuse>();
        var trials=new LinkedHashMap<Integer,HiringTrial>();
        for(var entry:entries) {
            switch(entry.kind) {
                case "REUSE_GRANT" -> {
                    if(accepted.contains(entry.target))
                        active.put(entry.id,new Reuse(entry.target,entry.fields.get("purpose"),entry.id,null,false));
                }
                case "REUSE_REVOKE" -> active.remove(entry.target);
                case "CASE_DRAFT","RENEWAL_DRAFT" -> active.computeIfPresent(entry.target,(id,prior)->
                        new Reuse(prior.replyId,prior.purpose,id,entry.id,false));
                case "RENEWAL_DONE" -> {
                    int grant=entries.get(entry.target-1).target;
                    active.computeIfPresent(grant,(id,prior)->Objects.equals(prior.draftId,entry.target)
                            ?new Reuse(prior.replyId,prior.purpose,id,prior.draftId,true):prior);
                }
                case "TRIAL_PROPOSAL" -> trials.put(entry.id,new HiringTrial(entry.id,"DRAFT",null));
                case "TRIAL_START","TRIAL_REJECT","TRIAL_EXIT","TRIAL_REVIEW" -> {
                    String state=switch(entry.kind) {
                        case "TRIAL_START" -> "ACTIVE";
                        case "TRIAL_REJECT" -> "REJECTED";
                        case "TRIAL_EXIT" -> "EXITED";
                        default -> "PASS".equals(entry.fields.get("result"))?"PASSED":"FAILED";
                    };
                    trials.put(entry.target,new HiringTrial(entry.target,state,entry.id));
                }
            }
        }
        var quality=entries.stream().filter(e->"REVIEW".equals(e.kind)).map(e->{
            var reply=replies.get(e.id);
            return new QualityVersion(e.id,sent.get(e.id),reply==null?null:reply.id,
                    List.copyOf(repairs.getOrDefault(e.id,List.of())));
        }).toList();
        return new GoalDelivery(business,source,List.copyOf(entries),balance,accepted,List.copyOf(active.values()),quality,
                List.copyOf(trials.values()));
    }

    private Entry target(Integer id,String kind) {
        if(id==null || id<1 || id>entries.size() || !entries.get(id-1).kind.equals(kind))
            throw new IllegalArgumentException("Select a valid record from this wish.");
        return entries.get(id-1);
    }

    private Entry related(String kind,Integer id) {
        return entries.stream().filter(e->e.kind.equals(kind) && Objects.equals(e.target,id)).findFirst().orElse(null);
    }

    Entry acceptedReview(Integer replyId) {
        var reply=target(replyId,"REPLY");
        if(!acceptedReplies.contains(replyId))throw new IllegalStateException("This version is no longer accepted.");
        return target(reply.target,"REVIEW");
    }

    Entry savedMethod(int id) {
        var method=target(id,"METHOD");
        acceptedReview(method.target);
        if(entries.stream().anyMatch(e->e.id>id && e.kind.equals("METHOD") && e.target.equals(method.target)))
            throw new IllegalStateException("The draft changed. Open the latest draft.");
        return method;
    }

    Entry passedTrial(int id) {
        var proposal=target(id,"TRIAL_PROPOSAL");
        if(hiringTrials.stream().noneMatch(trial->trial.proposalId==id && "PASSED".equals(trial.state)))
            throw new IllegalStateException("Open a passed trial that is still available.");
        return proposal;
    }

    String trialExecution(int proposalId) {
        var start=related("TRIAL_START",proposalId);
        return start==null?null:start.fields.get("executionId");
    }

    private static void choice(String value,String... allowed) {
        if(!List.of(allowed).contains(value))throw new IllegalArgumentException("Choose one of the listed options.");
    }

    private static Map<String,String> fields(Add add,long now) {
        var keys=switch(add.kind) {
            case "REVIEW" -> Set.of("artifact","result","reference");
            case "SENT" -> Set.of("occurredAt","reference");
            case "REPLY" -> Set.of("occurredAt","reference","result");
            case "DUE" -> Set.of("amount","currency","reference");
            case "RECEIPT" -> Set.of("amount","currency","reference","result","occurredAt");
            case "EFFORT" -> Set.of("minutes","reference");
            case "EXPENSE" -> Set.of("amount","currency","reference");
            case "SUPPORT" -> Set.of("feedback","owner","nextStep","scope");
            case "METHOD" -> Set.of("name","purpose","inputs","steps","output","checks","exceptions");
            case "REUSE_GRANT" -> Set.of("purpose","reference");
            case "REUSE_REVOKE","RENEWAL_DONE" -> Set.of("reference");
            case "CASE_DRAFT" -> Set.of("name","problem","approach","outcome");
            case "RENEWAL_DRAFT" -> Set.of("date","zone","message");
            case "TRIAL_PROPOSAL" -> Set.of("capabilities","name","duties","sample","checks","limit","currency");
            case "TRIAL_START","TRIAL_REJECT","TRIAL_EXIT" -> Set.of("reference");
            case "TRIAL_REVIEW" -> Set.of("result","sampleResult","assessment","cost");
            case "CLOSE","VOID" -> Set.of("reference");
            default -> throw new IllegalArgumentException("Unknown delivery action.");
        };
        boolean hasReason=Set.of("REVIEW","REPLY").contains(add.kind) && add.fields!=null && add.fields.containsKey("reason");
        boolean hasTrialInput=add.kind.equals("TRIAL_PROPOSAL") && add.fields!=null && add.fields.containsKey("trialInput");
        if(add.fields==null || !add.fields.keySet().containsAll(keys) || add.fields.size()!=keys.size()+(hasReason||hasTrialInput?1:0))
            throw new IllegalArgumentException("Check the fields for this action.");
        var fields=new LinkedHashMap<String,String>();
        for(String key:keys) {
            boolean optional=add.kind.equals("RECEIPT") && (key.equals("reference") || key.equals("occurredAt"));
            int max=switch(key) {
                case "owner","name" -> 80;
                case "steps","checks","message","sample","sampleResult" -> 1500;
                case "capabilities" -> 1000;
                case "duties","assessment" -> 500;
                case "feedback","nextStep","purpose","inputs","output","exceptions","problem","approach","outcome" -> 500;
                default -> 240;
            };
            fields.put(key,GoalBusiness.text(add.fields.get(key),max,!optional));
        }
        if(hasReason) {
            if(!"REPAIR".equals(fields.get("result")))throw new IllegalArgumentException("A reason is only used for a repair.");
            fields.put("reason",GoalBusiness.text(add.fields.get("reason"),500,true));
        }
        if(!fields.getOrDefault("occurredAt","").isEmpty()) {
            try {
                Instant time=Instant.parse(fields.get("occurredAt"));
                if(time.isAfter(Instant.ofEpochMilli(now)) || time.isBefore(Instant.EPOCH))throw new DateTimeException("date");
                fields.put("occurredAt",time.toString());
            } catch(DateTimeException invalid) {
                throw new IllegalArgumentException("Enter a valid time that has already passed.");
            }
        }
        if(fields.containsKey("amount")) {
            String amount=fields.get("amount");
            if(!amount.matches("[0-9]{1,18}(\\.[0-9]{1,6})?") || new BigDecimal(amount).signum()<=0)
                throw new IllegalArgumentException("Enter a positive amount with up to six decimal places.");
            String currency=fields.get("currency").toUpperCase(Locale.ROOT);
            try { Currency.getInstance(currency); }
            catch(IllegalArgumentException invalid) { throw new IllegalArgumentException("Enter a valid currency code."); }
            fields.put("currency",currency);
            fields.put("amount",new BigDecimal(amount).toPlainString());
        }
        if(add.kind.equals("TRIAL_PROPOSAL")) {
            if(hasTrialInput) {
                String trialInput=GoalBusiness.text(add.fields.get("trialInput"),1500,false);
                if(trialInput.equals(fields.get("sample")))
                    throw new IllegalArgumentException("Use a different sample for the trial.");
                if(!trialInput.isEmpty())fields.put("trialInput",trialInput);
            }
            trialMoney(fields.get("limit"));
            String currency=fields.get("currency").toUpperCase(Locale.ROOT);
            try { Currency.getInstance(currency); }
            catch(IllegalArgumentException invalid) { throw new IllegalArgumentException("Enter a valid currency code."); }
            fields.put("currency",currency);
        }
        if(fields.containsKey("minutes") && !fields.get("minutes").matches("[1-9][0-9]{0,5}"))
            throw new IllegalArgumentException("Enter a positive whole number of minutes (up to 999999).");
        if(add.kind.equals("RENEWAL_DRAFT")) {
            try {
                var zone=ZoneId.of(fields.get("zone"));
                var date=LocalDate.parse(fields.get("date"));
                if(date.getYear()>9999 || date.isBefore(LocalDate.ofInstant(Instant.ofEpochMilli(now),zone))
                        || !date.atStartOfDay(zone).toLocalDate().equals(date))throw new DateTimeException("date");
                fields.put("date",date.toString());
                fields.put("zone",zone.getId());
            } catch(DateTimeException invalid) {
                throw new IllegalArgumentException("Choose a valid reminder date from today onward and a valid time zone.");
            }
        }
        return fields;
    }

    private static BigDecimal trialMoney(String value) {
        if(!value.matches("[0-9]{1,12}(\\.[0-9]{1,6})?"))
            throw new IllegalArgumentException("Enter a nonnegative trial amount with up to six decimals.");
        return new BigDecimal(value);
    }

    private void receipt(Integer prior,Map<String,String> fields) {
        if(prior!=null && !balance.receipts.contains(prior))throw new IllegalStateException("This receipt has changed.");
        choice(fields.get("result"),"VERIFIED","PENDING","DISPUTED");
        String ref=fields.get("reference");
        if(!ref.isEmpty())for(int id:balance.receipts) {
            if(!Objects.equals(id,prior) && ref.equalsIgnoreCase(target(id,"RECEIPT").fields.get("reference")))
                throw new IllegalStateException("This receipt reference is already recorded. Recheck the original entry.");
        }
        // Entering an amount or later changing the terms cannot itself confirm a payment.
        if("VERIFIED".equals(fields.get("result")) && (ref.isEmpty() || fields.get("occurredAt").isEmpty() || balance.remaining==null
                || !fields.get("currency").equals(balance.due.fields.get("currency"))))fields.put("result","PENDING");
    }

    Entry next(Add add,long now) {
        if(add.kind==null)throw new IllegalArgumentException("Choose a delivery action.");
        var fields=fields(add,now);
        // A lost response can be retried with the original count, without changing which reply is current.
        if("REPLY".equals(add.kind)) {
            var duplicate=entries.stream().filter(e->e.kind.equals("REPLY") && Objects.equals(e.target,add.target)
                    && e.fields.equals(fields)).findFirst();
            if(duplicate.isPresent())return duplicate.get();
        }
        if(add.expectedCount==null || add.expectedCount!=entries.size())
            throw new IllegalStateException("Delivery records changed. Check the latest entries.");
        long version=business.latest().snapshot().confirmed().offer().version();
        Integer id=add.target;
        if(id!=null && Set.of("DUE","EFFORT","EXPENSE").contains(add.kind))
            throw new IllegalArgumentException("This action does not take a target.");
        if(add.kind.equals("REVIEW") || add.kind.equals("SENT")) {
            if(source==null || !source.digest.equals(add.sourceDigest))
                throw new IllegalStateException("The employee report changed or is unavailable. Review the task again.");
        }
        switch(add.kind) {
            case "REVIEW" -> {
                choice(fields.get("result"),"PASS","REPAIR");
                if(id!=null) {
                    if(id<1 || id>entries.size())throw new IllegalArgumentException("Select a valid repair record.");
                    var repair=entries.get(id-1);
                    if(!Set.of("REVIEW","REPLY").contains(repair.kind) || !"REPAIR".equals(repair.fields.get("result")))
                        throw new IllegalArgumentException("Select a valid repair record.");
                    if(repair.version!=version)
                        throw new IllegalStateException("This repair belongs to a different agreement version.");
                }
            }
            case "METHOD" -> version=acceptedReview(id).version;
            case "REUSE_GRANT" -> {
                version=acceptedReview(id).version;
                String purpose=fields.get("purpose");
                choice(purpose,"CASE","RENEWAL");
                if(reuse.stream().anyMatch(r->r.replyId==id && r.purpose.equals(purpose)))
                    throw new IllegalStateException("A permission for this purpose is already recorded.");
            }
            case "REUSE_REVOKE" -> {
                version=target(id,"REUSE_GRANT").version;
                if(related("REUSE_REVOKE",id)!=null)throw new IllegalStateException("This permission was already withdrawn.");
            }
            case "CASE_DRAFT","RENEWAL_DRAFT" -> {
                version=target(id,"REUSE_GRANT").version;
                String purpose=add.kind.equals("CASE_DRAFT")?"CASE":"RENEWAL";
                if(reuse.stream().noneMatch(r->r.permissionId==id && r.purpose.equals(purpose)))
                    throw new IllegalStateException("Record an active permission for this version and purpose first.");
            }
            case "RENEWAL_DONE" -> {
                version=target(id,"RENEWAL_DRAFT").version;
                if(reuse.stream().noneMatch(r->Objects.equals(r.draftId,id) && !r.done))
                    throw new IllegalStateException("This reminder is no longer active.");
            }
            case "TRIAL_PROPOSAL" -> {
                if(id!=null)throw new IllegalArgumentException("This action does not take a target.");
                if(hiringTrials.stream().anyMatch(trial->Set.of("DRAFT","ACTIVE","PASSED").contains(trial.state)
                        && entries.get(trial.proposalId-1).fields.get("capabilities").equals(fields.get("capabilities"))))
                    throw new IllegalStateException("There is already an open trial for this capability gap.");
            }
            case "TRIAL_START","TRIAL_REJECT","TRIAL_EXIT","TRIAL_REVIEW" -> {
                var proposal=target(id,"TRIAL_PROPOSAL");
                var state=hiringTrials.stream().filter(trial->trial.proposalId==id).findFirst().orElseThrow().state;
                boolean allowed=switch(add.kind) {
                    case "TRIAL_START","TRIAL_REJECT" -> state.equals("DRAFT");
                    case "TRIAL_EXIT" -> Set.of("ACTIVE","PASSED").contains(state);
                    default -> state.equals("ACTIVE");
                };
                if(!allowed)throw new IllegalStateException("The trial state has changed.");
                if(add.kind.equals("TRIAL_REVIEW")) {
                    String result=fields.get("result");
                    choice(result,"PASS","FAIL");
                    var cost=trialMoney(fields.get("cost"));
                    if("PASS".equals(result) && cost.compareTo(trialMoney(proposal.fields.get("limit")))>0)
                        throw new IllegalArgumentException("A trial over the agreed cost cannot pass.");
                }
                version=proposal.version;
            }
            case "SENT" -> {
                var review=target(id,"REVIEW");
                var latest=entries.reversed().stream().filter(e->e.kind.equals("REVIEW")).findFirst().orElseThrow();
                if(review.id!=latest.id || review.version!=version || !review.source.digest.equals(source.digest)
                        || !"PASS".equals(review.fields.get("result")))
                    throw new IllegalStateException("Check this delivery version against the current agreement and report first.");
                if(related("SENT",id)!=null)throw new IllegalStateException("This version was already recorded as sent.");
            }
            case "REPLY","SUPPORT" -> {
                version=target(id,"REVIEW").version;
                var sent=related("SENT",id);
                if(sent==null)throw new IllegalStateException("Record the actual delivery first.");
                if(add.kind.equals("REPLY")) {
                    choice(fields.get("result"),"ACCEPTED","REPAIR");
                    if(Instant.parse(fields.get("occurredAt")).isBefore(Instant.parse(sent.fields.get("occurredAt"))))
                        throw new IllegalArgumentException("A reply cannot precede the delivery.");
                } else choice(fields.get("scope"),"AGREED","NEW");
            }
            case "DUE" -> {
                if(new BigDecimal(balance.verified).signum()>0 && !fields.get("currency").equals(balance.due.fields.get("currency")))
                    throw new IllegalStateException("The currency must match the verified receipts.");
            }
            case "RECEIPT" -> receipt(id,fields);
            case "VOID" -> {
                if(id==null || id<1 || id>entries.size())throw new IllegalArgumentException("Select a valid record from this wish.");
                var prior=entries.get(id-1);
                if("RECEIPT".equals(prior.kind)) {
                    if(!balance.receipts.contains(id))throw new IllegalStateException("This receipt has changed.");
                } else {
                    if(!Set.of("EFFORT","EXPENSE").contains(prior.kind))
                        throw new IllegalArgumentException("Select a valid record from this wish.");
                    if(related("VOID",id)!=null)throw new IllegalStateException("This entry was already voided.");
                    version=prior.version;
                }
            }
            case "CLOSE" -> {
                version=target(id,"SUPPORT").version;
                if(related("CLOSE",id)!=null)throw new IllegalStateException("This support request is already closed.");
            }
        }
        return new Entry(entries.size()+1,version,now,add.kind,id,fields,add.kind.equals("REVIEW")?source:null);
    }
}
