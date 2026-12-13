package me.asu.aidev.goal.application;

import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import me.asu.aidev.workflow.application.WorkflowRuns.Assignment;
import me.asu.aidev.workflow.application.WorkflowRuns.Kind;
import me.asu.aidev.workflow.application.WorkflowRuns.Node;
import me.asu.aidev.workflow.application.WorkflowRuns.Spec;

/** Only the reviewed method crosses into the two editors. No customer or execution objects. */
public record GoalMethod(Role role,Spec workflow) {
    public record Role(String name,String purpose,String acceptance) {}

    // Catch common copy/paste mistakes. The author still reviews the wording before saving.
    private static final Pattern PRIVATE=Pattern.compile(
            "(?i)https?://|\\S+@\\S+\\.\\S+|[a-z]:[/\\\\]|\\\\\\\\|(?:^|\\s)/(?:[^\\s/]+/)+"
            +"|\\b(?:api[_-]?key|token|password|secret)\\s*[:=]|\\b(?:sk-|ghp_)[\\w-]{8,}"
            +"|\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}|(?:[$€£¥]|\\b(?:USD|HKD|CNY|RMB|JPY|EUR|GBP))\\s*\\d"
            +"|\\d\\s*(?:元|港币|港元|美元|日元|USD|HKD|CNY|RMB|JPY|EUR|GBP)");

    static void check(Map<String,String> fields,GoalBusiness.Confirmation agreement,GoalDelivery.Entry review,
                      GoalDelivery.Entry reply) {
        var terms=agreement.offer().terms();
        String alias=Normalizer.normalize(terms.clientAlias(),Normalizer.Form.NFKC);
        String prefix=alias.length()==1?"(?:客户|客戶|client|customer)\\s*":"(?<![a-z0-9])";
        var client=Pattern.compile(prefix+Pattern.quote(alias)+"(?![a-z0-9])",Pattern.CASE_INSENSITIVE);
        for(String value:fields.values()) {
            String text=Normalizer.normalize(value,Normalizer.Form.NFKC);
            if(PRIVATE.matcher(text).find() || client.matcher(text).find() || alias.equalsIgnoreCase(text))
                throw new IllegalArgumentException("Remove client details, dates, amounts, paths and secrets from the method.");
            for(String raw:List.of(terms.commitment(),agreement.reference(),review.fields().get("reference"),
                    reply.fields().get("reference"),review.fields().get("artifact"),review.source().excerpt(),
                    review.source().taskId(),review.source().attemptId())){
                if(raw.length()>=8 && text.contains(Normalizer.normalize(raw,Normalizer.Form.NFKC)))
                    throw new IllegalArgumentException("Summarize the method without copying original material or references.");
            }
        }
    }

    public static GoalMethod from(Map<String,String> fields) {
        String name=fields.get("name"),checks=fields.get("checks");
        String input="Provide fresh, approved input for this run.\n"+fields.get("inputs");
        String work=fields.get("purpose")+"\n"+fields.get("steps")+"\n"+fields.get("output")
                +"\n"+fields.get("exceptions")+"\nReturn the result for review. Do not send it to anyone.";
        var role=new Role(name,input+"\n"+work,checks);
        var nodes=List.of(
                new Node("input","New input",Kind.ASK,input,"work",null,null,null,List.of()),
                new Node("work",name,Kind.TASK,work,"review",null,null,Assignment.GENERAL,List.of(),false,List.of(),checks),
                new Node("review","Review",Kind.ASK,checks,null,Map.of("Accept","done","Request changes","changes"),null,null,List.of()),
                new Node("changes","Changes",Kind.ASK,"What should change? Use only material approved for this run.","work",null,null,null,List.of()),
                new Node("done","Done",Kind.END,"",null,Map.of(),null,null,List.of()));
        return new GoalMethod(role,new Spec(name,fields.get("purpose"),"input",nodes,List.of()));
    }
}
