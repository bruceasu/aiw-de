package me.asu.aidev.worker.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.skills.SkillFileContract;
import me.asu.aidev.execution.skills.SkillFiles;
import me.asu.aidev.worker.application.ManagerPatrol.Issue;
import me.asu.aidev.worker.application.ManagerPatrol.Source;
import org.springframework.stereotype.Service;

/** Only an employee's frozen Skill bindings and operator-rated attempts can become evaluation cases. */
@Service
public class ImprovementCases {
    private final AuthorityRepository db;
    private final SkillFiles skills;
    private final TeamMembers members;
    private final MemberReviews reviews;
    private final ManagerPatrol patrol;

    public ImprovementCases(AuthorityRepository db, SkillFiles skills, TeamMembers members,
                            MemberReviews reviews, ManagerPatrol patrol) {
        this.db=db; this.skills=skills; this.members=members; this.reviews=reviews; this.patrol=patrol;
    }

    public record Sample(Source source, String usedVersion, String usedDigest, String requirements, String report,
                         boolean shortened, boolean trigger) {}
    public record Draft(long memberRevision,String ref,int baseVersion,String baseDigest,String original,
                        String candidate,List<Sample> samples) {}

    private static final String FALSE_PASS = """
            ## Check evidence before reporting a pass

            - Match each required acceptance condition to evidence from this attempt.
            - Do not treat a plan, a claim, or a result from another attempt as proof.
            - If a required check is missing, say what is missing. Ask for repair or wait for human input.
            """;
    private static final String FALSE_REPAIR = """
            ## Separate required repairs from optional advice

            - Compare the result with the agreed acceptance conditions.
            - For each required repair, name the unmet condition and cite the evidence.
            - If all required conditions are met, report a pass. List optional improvements separately.
            """;

    private List<SkillFileContract.Ref> bindings(String actor,String member,Source source) {
        var payload=skills.payload(source.taskId(),source.attemptId());
        if (payload==null) return List.of();
        return payload.references().stream().filter(ref->"member-revision".equals(ref.source())
                && actor.equals(ref.ownerId()) && member.equals(ref.repositoryRef())).toList();
    }

    List<String> available(String actor, TeamMembers.Profile member, Issue issue) {
        if (issue.problem().kind().equals("EXECUTION_FAILURE")) return List.of();
        var names=new ArrayList<>(member.skills());
        names.retainAll(skills.available());
        for (var source:issue.sources()) {
            if (names.isEmpty()) break;
            names.retainAll(bindings(actor,member.id(),source).stream().map(SkillFileContract.Ref::ref).toList());
        }
        return List.copyOf(names);
    }

    private MemberReviews.Case rated(String actor,String member,Source source) {
        var row=reviews.find(actor,member,source.attemptId());
        if (row.review()==null || row.review().revision()!=source.reviewRevision()
                || !row.evidenceDigest().equals(source.evidenceDigest())
                || !row.evidence().taskId().equals(source.taskId()) || !row.evidence().runId().equals(source.runId())
                || !row.review().humanVerdict().equals(source.expected()) || "FAILED".equals(row.evidence().reported()))
            throw new IllegalStateException("A source review changed. Scan again.");
        return row;
    }

    private String requirements(String actor,MemberReviews.Evidence evidence) {
        String json=db.jdbc().queryForObject("SELECT run_json FROM workflow_execution WHERE actor=? AND id=?",
                String.class,actor,evidence.runId());
        var spec=db.decode(json,JsonNode.class).path("spec");
        String goal=spec.path("goal").asText("");
        for (var node:spec.path("nodes")) {
            if (!evidence.node().equals(node.path("key").asText())) continue;
            String acceptance=node.path("acceptance").asText("");
            if (acceptance.isBlank()) acceptance=Objects.toString(members.assigned(evidence.runId(),evidence.node()).settings().acceptance(),"");
            String instruction=node.path("instruction").asText("");
            return (acceptance+"\n"+(instruction.isBlank()?goal:instruction)).strip();
        }
        return goal;
    }

    private static String excerpt(String text,int limit) {
        if (text.length()<=limit) return text;
        int end=Character.isHighSurrogate(text.charAt(limit-1))?limit-1:limit;
        return text.substring(0,end)+"…";
    }

    private Sample sample(String actor,String member,Source source,String ref,boolean trigger) {
        var binding=bindings(actor,member,source).stream().filter(b->b.ref().equals(ref)).findFirst().orElse(null);
        if (binding==null) {
            if (!trigger) return null;
            throw new IllegalStateException("This Skill was not attached to the source tasks.");
        }
        var evidence=rated(actor,member,source).evidence();
        String goal=requirements(actor,evidence);
        String report=evidence.summary();
        return new Sample(source,binding.assetVersion(),binding.assetDigest(),excerpt(goal,320),excerpt(report,620),
                goal.length()>320 || report.length()>620,trigger);
    }

    Draft prepare(String actor, TeamMembers.Profile member, Issue issue, String ref, String content) {
        if ("EXECUTION_FAILURE".equals(issue.problem().kind()))
            throw new IllegalArgumentException("Execution failures need diagnosis, not a Skill evaluation.");
        var base=members.currentSkill(actor,member.id(),ref);
        String suggestion=issue.problem().kind().equals("FALSE_PASS")?FALSE_PASS:FALSE_REPAIR;
        if (content==null) {
            content=base.content().contains(suggestion.strip())?base.content():base.content().stripTrailing()+"\n\n"+suggestion;
        } else {
            if (content.isBlank() || content.indexOf(0)>=0 || content.getBytes(StandardCharsets.UTF_8).length>16_384
                    || content.strip().split("\\R",-1).length>200)
                throw new IllegalArgumentException("Use a nonempty Skill of at most 200 lines and 16 KiB.");
            if (base.content().strip().equals(content.strip())) throw new IllegalArgumentException("Change the draft before saving.");
        }
        var samples=new ArrayList<Sample>();
        var tasks=new HashSet<String>();
        for (var source:issue.sources()) {
            samples.add(sample(actor,member.id(),source,ref,true));
            tasks.add(source.taskId());
        }
        // Add agreed outcomes from the same workflow step to reveal regressions. Prefer the opposite label.
        var controls=patrol.recent(actor,member.id()).stream()
                .filter(o->o.problem().kind().equals("AGREEMENT") && o.problem().node().equals(issue.problem().node())
                        && Objects.equals(o.problem().definition(),issue.problem().definition()))
                .map(ManagerPatrol.Observation::source)
                .sorted(Comparator.comparing(s->s.expected().equals(issue.sources().getFirst().expected())))
                .limit(12).toList();
        for (var source:controls) {
            if (samples.size()>=6) break;
            if (!tasks.add(source.taskId())) continue;
            var control=sample(actor,member.id(),source,ref,false);
            if (control!=null) samples.add(control);
        }
        // The position must not tell the judge which cases triggered the proposal.
        samples.sort(Comparator.comparing(s->AuthorityRepository.hash(s.source().attemptId())));
        return new Draft(member.revision(),ref,base.version(),base.digest(),base.content(),content,List.copyOf(samples));
    }

    void verify(String actor,TeamMembers.Profile member,Draft draft) {
        if (member.revision()!=draft.memberRevision() || member.state().equals("ARCHIVED"))
            throw new IllegalStateException("Member changed. Prepare a new draft.");
        var current=members.currentSkill(actor,member.id(),draft.ref());
        if (current.version()!=draft.baseVersion() || !current.digest().equals(draft.baseDigest())
                || !current.content().equals(draft.original()))
            throw new IllegalStateException("The base Skill changed. Prepare a new draft.");
        for (var original:draft.samples()) {
            try {
                if (original.equals(sample(actor,member.id(),original.source(),draft.ref(),original.trigger()))) continue;
            } catch (NoSuchElementException ignored) { /* The original attempt is no longer available. */ }
            throw new IllegalStateException("A source review changed. Scan again.");
        }
    }
}
