package me.asu.aidev.workflow.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.workflow.application.WorkflowRuns.Kind;
import me.asu.aidev.workflow.application.WorkflowRuns.Material;
import me.asu.aidev.workflow.application.WorkflowRuns.Node;
import me.asu.aidev.workflow.application.WorkflowRuns.Run;

/** Check only the frozen evidence. The owner still judges meaning and omissions. */
public record WeeklyBrief(String version,String text) {
    private static final List<String> PARTS=List.of("progress","risk","decision");
    public record Item(String part,String text,String quote,String issue) {}
    public record Check(String version,String issue,List<Item> items) {
        @com.fasterxml.jackson.annotation.JsonProperty("passed")
        public boolean passed() {return issue.isEmpty() && items.stream().allMatch(item->item.issue().isEmpty());}
    }

    private static boolean quotable(String value) {
        return value.codePoints().filter(Character::isLetterOrDigit).limit(4).count()==4;
    }

    static WeeklyBrief source(String input,Material selected) {
        if(selected==null && (input==null || input.isBlank() || input.indexOf(0)>=0 || input.length()>32000))
            throw new IllegalArgumentException("Paste this period's source or select a knowledge document.");
        String text=selected==null?input:WorkflowKnowledge.documentText(selected);
        if(!quotable(text))throw new IllegalArgumentException("The source needs at least four letters or digits for a quote.");
        // Knowledge citations use the sourceId in the employee's material manifest.
        String version=selected==null?AuthorityRepository.hash(text):"knowledge-"+selected.digest();
        return new WeeklyBrief(version,text);
    }

    static WeeklyBrief source(Run run) {
        // Only the server can append the per-run document and its KNOWLEDGE event.
        boolean selected=run.events.stream().anyMatch(e->e.type().equals("KNOWLEDGE"));
        return source(run.events.getFirst().content(),selected?run.spec.sources().getLast():null);
    }

    /** A single text task, followed by an owner decision or a free-text correction. */
    static String correction(String entry,List<Node> nodes) {
        if(nodes.stream().anyMatch(n->n.workspaceTools() || !n.sharedTools().isEmpty()))
            throw new IllegalArgumentException("Brief checks allow text only. Remove file, command and shared tool access.");
        var byKey=new java.util.HashMap<String,Node>();
        for(var node:nodes)byKey.put(node.key(),node);
        Node first=byKey.get(entry);
        Node work=first.kind()==Kind.ASK?byKey.get(first.next()):first;
        if(work!=null && work.kind()==Kind.TASK) {
            Node review=byKey.get(work.next());
            if(review!=null && review.kind()==Kind.ASK && review.branches().size()==2) {
                Node end=null,correction=null;
                for(String target:review.branches().values()) {
                    var next=byKey.get(target);
                    if(next.kind()==Kind.END)end=next;
                    if(next.kind()==Kind.ASK && work.key().equals(next.next()))correction=next;
                }
                if(end!=null && correction!=null && correction!=first && nodes.size()==(work==first?4:5))
                    return correction.key();
            }
        }
        throw new IllegalArgumentException("Use one task followed by owner review, with exits for completion and written revision.");
    }

    String instructions() {
        String evidence=version.startsWith("knowledge-")
                ?"Read the selected document with the sourceId below. Use only its body. The sourceId includes its SHA-256. The workflow records the document ID and revision."
                :"Use only the original input for this run. Do not use task materials or later instructions as evidence.";
        return """
                %s
                Return only one JSON object with these keys: source, progress, risk, decision.
                Copy this citation exactly into "source": %s
                For each of progress, risk and decision use {"text":"one concise finding","quote":"exact words from the source"}.
                Use 1 to 400 characters per field. Each quote must contain at least four letters or digits. Use the source text only, never its header or earlier drafts.
                If essential information or permission is missing, return {"blocked":"input"} or {"blocked":"permission"} and stop. Do not act outside the brief.
                """.formatted(evidence,version);
    }

    public Check check(String report,AuthorityRepository db) {
        Map<?,?> data;
        try {
            data=db.decodeComplete(WorkflowRuns.resultJson(report,true),Map.class);
        } catch(IllegalArgumentException invalid) {
            return new Check(version,"format",List.of());
        }
        if(data==null)return new Check(version,"format",List.of());
        if("permission".equals(data.get("blocked")))return new Check(version,"permission",List.of());
        if("input".equals(data.get("blocked")))return new Check(version,"input",List.of());
        if(!version.equals(data.get("source")))return new Check(version,"source",List.of());
        if(!Set.of("source","progress","risk","decision").containsAll(data.keySet()))
            return new Check(version,"format",List.of());
        var items=new ArrayList<Item>();
        for(String part:PARTS) {
            var row=data.get(part) instanceof Map<?,?> values?values:Map.of();
            String claim=row.get("text") instanceof String value?value.strip():"";
            String quote=row.get("quote") instanceof String value?value.strip():"";
            String issue="";
            if(claim.isEmpty() || quote.isEmpty())issue="missing";
            else if(row.size()!=2 || claim.length()>400 || quote.length()>400)issue="format";
            else if(!quotable(quote))issue="short";
            else if(!text.contains(quote))issue="quote";
            items.add(new Item(part,claim,quote,issue));
        }
        return new Check(version,"",List.copyOf(items));
    }
}
