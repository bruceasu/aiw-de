package me.asu.aidev.goal.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/** One row per wish. Only the operator sees it. No task reports, agreement text or receipt references. */
public record BusinessBriefing(long observedMs,int total,int paused,int overdue,int today,int decisions,
                               int soon,int aftercare,List<Line> items,boolean more) {
    private static final int PAGE_SIZE=6;

    public record Renewal(String date,String zone,int days) {}

    public record Line(GoalBusiness.Item item,String execution,String delivery,String payment,int openSupport,
                       List<String> decisions,Integer deliveryDays,Integer followDays,Renewal renewal) {
        private int nearest() {
            return Math.min(renewal==null?Integer.MAX_VALUE:renewal.days,
                    Math.min(deliveryDays==null?Integer.MAX_VALUE:deliveryDays,followDays==null?Integer.MAX_VALUE:followDays));
        }

        private int upcoming() {
            return Math.min(renewal!=null && renewal.days>0?renewal.days:Integer.MAX_VALUE,
                    Math.min(deliveryDays!=null && deliveryDays>0?deliveryDays:Integer.MAX_VALUE,
                            followDays!=null && followDays>0?followDays:Integer.MAX_VALUE));
        }

        private boolean aftercare() {
            return renewal!=null || openSupport>0 || delivery.equals("AWAITING_REPLY") || delivery.equals("CLIENT_REPAIR")
                    || !payment.equals("NONE") && !payment.equals("SETTLED");
        }

        private int priority() {
            if(nearest()<=0)return 0;
            if(!decisions.isEmpty())return 1;
            if(upcoming()<=7)return 2;
            if(aftercare())return 3;
            if(delivery.equals("ACCEPTED") && item.followUp().nextStep().isEmpty())return 5;
            return 4;
        }
    }

    private static Integer days(Instant now,String date,String zone) {
        return date==null?null:(int)ChronoUnit.DAYS.between(LocalDate.ofInstant(now,ZoneId.of(zone)),LocalDate.parse(date));
    }

    private static String delivery(GoalDelivery data,long version) {
        var review=data.entries().reversed().stream()
                .filter(e->e.kind().equals("REVIEW") && e.version()==version).findFirst().orElse(null);
        if(review==null)return "NO_REVIEW";
        if(review.fields().get("result").equals("REPAIR"))return "INTERNAL_REPAIR";
        var related=data.entries().stream().filter(e->Integer.valueOf(review.id()).equals(e.target())).toList();
        if(related.stream().noneMatch(e->e.kind().equals("SENT")))return "REVIEWED";
        if(related.stream().anyMatch(e->data.acceptedReplies().contains(e.id())))return "ACCEPTED";
        if(related.stream().anyMatch(e->e.kind().equals("REPLY")))return "CLIENT_REPAIR";
        return "AWAITING_REPLY";
    }

    private static String payment(GoalDelivery data,boolean sent) {
        var balance=data.balance();
        if(balance.pending()>0) {
            for(int id:balance.receipts())
                if("DISPUTED".equals(data.entries().get(id-1).fields().get("result")))return "DISPUTED";
            return "PENDING";
        }
        if(balance.due()==null)return sent?"UNKNOWN":"NONE";
        if(balance.remaining()==null)return "RECHECK";
        return switch(new BigDecimal(balance.remaining()).signum()) {
            case -1 -> "EXCESS";
            case 0 -> "SETTLED";
            default -> "OUTSTANDING";
        };
    }

    static Line line(GoalBusiness.Detail detail,String execution,List<GoalDelivery.Entry> entries,Instant now) {
        var item=GoalBusiness.item(detail.goalId(),detail.title(),detail.deleted(),detail.latest().snapshot());
        var follow=item.followUp();
        var decisions=new ArrayList<String>();
        if(execution!=null)switch(execution) {
            case "WAITING_USER","WAITING_MEMBER","INTERRUPTED","FAILED","PAUSED","STOPPED" -> decisions.add(execution);
        }
        String stage="DRAFT",payment="NONE";
        Integer deliveryDays=null;
        Renewal renewal=null;
        var support=new HashSet<Integer>();
        if(item.confirmed()) {
            // Reuse the same effective replies, corrected receipts and amounts as the delivery ledger.
            var data=GoalDelivery.view(detail,null,entries);
            if(!item.deleted()) {
                renewal=data.reuse().stream().filter(r->"RENEWAL".equals(r.purpose()) && r.draftId()!=null && !r.done())
                        .map(r->entries.get(r.draftId()-1).fields())
                        .map(f->new Renewal(f.get("date"),f.get("zone"),days(now,f.get("date"),f.get("zone"))))
                        .min(Comparator.comparingInt(Renewal::days)).orElse(null);
            }
            stage=delivery(data,item.version());
            boolean sent=entries.stream().anyMatch(e->e.kind().equals("SENT") && e.version()==item.version());
            if(!sent)deliveryDays=days(now,item.deliveryDate(),item.zone());
            if(item.pendingVersion()!=null)decisions.add("CHANGE");
            if(stage.equals("NO_REVIEW") && "COMPLETED".equals(execution))decisions.add("CHECK_RESULT");
            switch(stage) {
                case "INTERNAL_REPAIR","REVIEWED","CLIENT_REPAIR" -> decisions.add(stage);
            }
            for(var entry:entries) {
                if(entry.kind().equals("SUPPORT"))support.add(entry.id());
                if(entry.kind().equals("CLOSE"))support.remove(entry.target());
            }
            if(support.stream().anyMatch(id->"NEW".equals(entries.get(id-1).fields().get("scope"))))
                decisions.add("NEW_SCOPE");
            payment=payment(data,sent);
            switch(payment) {
                case "DISPUTED","PENDING","EXCESS","RECHECK" -> decisions.add(payment);
            }
        }
        return new Line(item,execution,stage,payment,support.size(),List.copyOf(decisions),
                deliveryDays,days(now,follow.followDate(),follow.zone()),renewal);
    }

    static BusinessBriefing page(List<Line> lines,int paused,String view,int page,Instant now) {
        if(page<0 || page>1_000_000)throw new IllegalArgumentException("Invalid page.");
        java.util.function.Predicate<Line> include=switch(view) {
            case "all" -> line->true;
            case "due" -> line->line.nearest()<=0;
            case "decisions" -> line->!line.decisions().isEmpty();
            case "soon" -> line->line.upcoming()<=7;
            case "aftercare" -> Line::aftercare;
            default -> throw new IllegalArgumentException("Invalid business view.");
        };
        int overdue=0,today=0,decisions=0,soon=0,aftercare=0;
        for(var line:lines) {
            if(line.nearest()<0)overdue++;
            if(line.nearest()==0)today++;
            if(!line.decisions().isEmpty())decisions++;
            if(line.upcoming()<=7)soon++;
            if(line.aftercare())aftercare++;
        }
        var order=view.equals("soon")?Comparator.comparingInt(Line::upcoming)
                :Comparator.comparingInt(Line::priority).thenComparingInt(Line::nearest);
        order=order.thenComparing(line->line.decisions().isEmpty()).thenComparing(line->line.item().goalId());
        var rows=lines.stream().filter(include).sorted(order).skip((long)page*PAGE_SIZE).limit(PAGE_SIZE+1).toList();
        return new BusinessBriefing(now.toEpochMilli(),lines.size(),paused,overdue,today,decisions,soon,aftercare,
                rows.subList(0,Math.min(PAGE_SIZE,rows.size())),rows.size()>PAGE_SIZE);
    }
}
