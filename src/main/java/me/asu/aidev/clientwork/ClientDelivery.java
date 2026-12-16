package me.asu.aidev.clientwork;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One commission, in recording order. A target always names an earlier entry in this same list. */
public record ClientDelivery(ClientWork.Detail business, Source source, List<Entry> entries, Balance balance,
                           List<QualityVersion> quality) {
    public record Source(String taskId,String attemptId,int attemptNo,String resultRevision,
                         String verdict,String excerpt,String digest) {}
    public record Add(Long expectedRevision,Integer expectedCount,String kind,Integer target,
                      Map<String,String> fields,String sourceDigest) {}
    public record Entry(int id,long version,long createdMs,String kind,Integer target,Map<String,String> fields,Source source) {}
    public record Balance(Entry due,List<Integer> receipts,int pending,String verified,String remaining) {}
    public record QualityVersion(int reviewId,Integer sentId,Integer currentReplyId,List<Integer> repairReplyIds) {}

    static ClientDelivery view(ClientWork.Detail business,Source source,List<Entry> entries) {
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
        var quality=entries.stream().filter(e->"REVIEW".equals(e.kind)).map(e->{
            var reply=replies.get(e.id);
            return new QualityVersion(e.id,sent.get(e.id),reply==null?null:reply.id,
                    List.copyOf(repairs.getOrDefault(e.id,List.of())));
        }).toList();
        return new ClientDelivery(business,source,List.copyOf(entries),balance,quality);
    }

    private Entry target(Integer id,String kind) {
        if(id==null || id<1 || id>entries.size() || !entries.get(id-1).kind.equals(kind))
            throw new IllegalArgumentException("Select a valid record from this commission.");
        return entries.get(id-1);
    }

    private Entry related(String kind,Integer id) {
        return entries.stream().filter(e->e.kind.equals(kind) && Objects.equals(e.target,id)).findFirst().orElse(null);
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
            case "CLOSE","VOID" -> Set.of("reference");
            default -> throw new IllegalArgumentException("Unknown delivery action.");
        };
        boolean hasReason=Set.of("REVIEW","REPLY").contains(add.kind) && add.fields!=null && add.fields.containsKey("reason");
        if(add.fields==null || !add.fields.keySet().containsAll(keys) || add.fields.size()!=keys.size()+(hasReason?1:0))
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
            fields.put(key,ClientWork.text(add.fields.get(key),max,!optional));
        }
        if(hasReason) {
            if(!"REPAIR".equals(fields.get("result")))throw new IllegalArgumentException("A reason is only used for a repair.");
            fields.put("reason",ClientWork.text(add.fields.get("reason"),500,true));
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
        if(fields.containsKey("minutes") && !fields.get("minutes").matches("[1-9][0-9]{0,5}"))
            throw new IllegalArgumentException("Enter a positive whole number of minutes (up to 999999).");
        return fields;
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
        if(add==null || add.kind()==null || !Set.of("REVIEW","SENT","REPLY","DUE","RECEIPT",
                "EFFORT","EXPENSE","SUPPORT","CLOSE","VOID").contains(add.kind()))
            throw new IllegalArgumentException("Choose a delivery action.");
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
                if(id==null || id<1 || id>entries.size())throw new IllegalArgumentException("Select a valid record from this commission.");
                var prior=entries.get(id-1);
                if("RECEIPT".equals(prior.kind)) {
                    if(!balance.receipts.contains(id))throw new IllegalStateException("This receipt has changed.");
                } else {
                    if(!Set.of("EFFORT","EXPENSE").contains(prior.kind))
                        throw new IllegalArgumentException("Select a valid record from this commission.");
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
