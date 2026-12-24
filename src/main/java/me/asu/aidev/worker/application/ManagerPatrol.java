package me.asu.aidev.worker.application;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.NoSuchElementException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.skills.SkillFiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

/** Derives recurring issues from task reviews and publishes only explicitly adopted Skill versions. */
@Service
public class ManagerPatrol {
    private static final int PAGE_SIZE = 20;

    public record Source(String attemptId, String taskId, int reviewRevision,
                         String evidenceDigest, String expected, long observedMs) {}
    public record Issue(String id, String memberId, String memberName, String kind, String code,
                        int taskCount, List<Source> sources) {}
    public record Page(List<Issue> items, int total, boolean more) {}
    public record Draft(String ref, long memberRevision, int baseVersion, String baseDigest,
                        String original, String candidate) {}
    public record Detail(Issue issue, List<String> skills, Draft draft) {}
    public record Adopt(String ref, long memberRevision, int baseVersion, String baseDigest, String content) {}
    public record Adoption(String ref, int version) {}
    private record Problem(String contextDigest, String kind, String code) {}
    private record Observation(Problem problem, Source source) {}

    private static final String FALSE_PASS = """
            ## Check evidence before reporting a pass

            - Match each acceptance condition to evidence from this attempt.
            - If a required check is missing, say what is missing and ask for repair or clarification.
            """;
    private static final String FALSE_REPAIR = """
            ## Separate required repairs from optional advice

            - Name each unmet acceptance condition and cite the evidence.
            - If all conditions are met, report a pass and list any optional improvements separately.
            """;

    private final AuthorityRepository db;
    private final AuthorityBoundary boundary;
    private final TeamMembers members;
    private final MemberReviews reviews;
    private final SkillFiles skills;

    public ManagerPatrol(AuthorityRepository db, AuthorityBoundary boundary, TeamMembers members,
                         MemberReviews reviews, SkillFiles skills) {
        this.db=db;
        this.boundary=boundary;
        this.members=members;
        this.reviews=reviews;
        this.skills=skills;
    }

    // Compare only repeated work with the same instructions and role revision.
    private List<Observation> recent(String actor, String member) {
        return db.jdbc().query("""
                SELECT w.instruction,t.profile_json,t.task_id,e.id,e.state,e.completion_verdict,
                       e.failure_category,e.termination_reason,r.revision,r.evidence_digest,r.human_verdict,
                       CASE WHEN e.state='FAILED' THEN e.finished_at_epoch_ms ELSE r.created_ms END AS observed_ms
                """ + MemberReviews.SCOPE + """
                  AND w.instruction_revision=e.instruction_revision AND (r.revision IS NOT NULL OR e.state='FAILED')
                ORDER BY observed_ms DESC,e.id DESC LIMIT 100
                """, (rs, n) -> {
            boolean failed = "FAILED".equals(rs.getString("state"));
            String verdict = rs.getString("completion_verdict");
            String human = rs.getString("human_verdict");
            String kind = failed ? "EXECUTION_FAILURE" : Objects.equals(verdict, human) ? "AGREEMENT"
                    : "PASS".equals(verdict) ? "FALSE_PASS" : "FALSE_REPAIR";
            String code = failed ? Objects.toString(rs.getString("termination_reason"), "") : "";
            if (failed && code.isBlank()) code = Objects.toString(rs.getString("failure_category"), "");
            String instruction=Objects.toString(rs.getString("instruction"),"");
            String taskId=rs.getString("task_id");
            String basis=instruction.isBlank()?taskId:instruction;
            String digest=AuthorityRepository.hash(db.encode(List.of(basis,rs.getString("profile_json"))));
            var problem = new Problem(digest,kind,code);
            return new Observation(problem,new Source(rs.getString("id"),taskId,
                    failed?0:rs.getInt("revision"),failed?null:rs.getString("evidence_digest"),
                    failed?null:human,rs.getLong("observed_ms")));
        },actor,member);
    }

    @Transactional(readOnly = true)
    public Page page(String actor, int page) {
        if (page < 0 || page > 10_000) throw new IllegalArgumentException("Invalid improvement page.");
        var roles = db.jdbc().queryForList("""
                SELECT m.id,m.name FROM worker_team_member m WHERE m.actor=? AND m.state<>'ARCHIVED'
                  AND EXISTS(SELECT 1 FROM task_member_assignment a WHERE a.member_id=m.id)
                ORDER BY m.id
                """,actor);
        var current = roles.stream().flatMap(role -> issues(actor,(String)role.get("id"),(String)role.get("name")).stream())
                .sorted(Comparator.comparingLong((Issue issue) -> issue.sources().getFirst().observedMs())
                        .reversed().thenComparing(Issue::id)).toList();
        int offset = Math.min(current.size(), page*PAGE_SIZE);
        int end = Math.min(current.size(), offset+PAGE_SIZE);
        return new Page(current.subList(offset,end),current.size(),end<current.size());
    }

    private List<Issue> issues(String actor, String member, String name) {
        var groups = new LinkedHashMap<Problem,Map<String,Source>>();
        for (var observation : recent(actor,member)) {
            var problem = observation.problem();
            if (problem.kind().equals("AGREEMENT") || problem.kind().equals("EXECUTION_FAILURE") && problem.code().isBlank()) continue;
            var source = observation.source();
            groups.computeIfAbsent(problem,key -> new LinkedHashMap<>()).putIfAbsent(source.taskId(),source);
        }
        var result = new ArrayList<Issue>();
        for (var entry : groups.entrySet()) {
            var sources = entry.getValue();
            if (sources.size()<2) continue;
            var problem = entry.getKey();
            var evidence = sources.values().stream().limit(4).toList();
            String id = AuthorityRepository.hash(db.encode(List.of(member,problem,sources.values())));
            result.add(new Issue(id,member,name,problem.kind(),problem.code(),sources.size(),evidence));
        }
        return List.copyOf(result);
    }

    private Issue find(String actor, TeamMembers.Profile member, String id) {
        if (member.state().equals("ARCHIVED")) throw new IllegalStateException("Archived members are read-only.");
        return issues(actor,member.id(),member.name()).stream().filter(issue -> issue.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalStateException("The task reviews changed. Refresh the recurring issues."));
    }

    @Transactional(readOnly = true)
    public Detail detail(String actor, String memberId, String id, String ref) {
        var member = members.get(actor,memberId);
        var issue = find(actor,member,id);
        var available = availableSkills(actor,member,issue);
        if (ref!=null && !available.containsKey(ref))
            throw new IllegalArgumentException("Select a current Skill used by the source tasks.");
        if (available.isEmpty()) return new Detail(issue,List.of(),null);
        String selected = ref==null ? available.keySet().iterator().next() : ref;
        var current = available.get(selected);
        String rule = issue.kind().equals("FALSE_PASS") ? FALSE_PASS : FALSE_REPAIR;
        String candidate = current.content().contains(rule.strip()) ? current.content()
                : current.content().stripTrailing()+"\n\n"+rule;
        return new Detail(issue,List.copyOf(available.keySet()),
                new Draft(selected,member.revision(),current.version(),current.digest(),current.content(),candidate));
    }

    private Map<String,TeamMembers.SkillContent> availableSkills(String actor, TeamMembers.Profile member, Issue issue) {
        var available = new LinkedHashMap<String,TeamMembers.SkillContent>();
        if (issue.kind().equals("EXECUTION_FAILURE")) return available;
        var supported = skills.available();
        for (String ref : member.skills()) {
            if (supported.contains(ref) && !SkillFiles.platformReference(ref))
                available.put(ref,members.currentSkill(actor,member.id(),ref));
        }
        for (Source source : issue.sources()) {
            if (available.isEmpty()) break;
            var payload = skills.payload(source.taskId(),source.attemptId());
            if (payload==null) return Map.of();
            available.entrySet().removeIf(entry -> payload.references().stream().noneMatch(binding ->
                    binding.ref().equals(entry.getKey()) && "member-revision".equals(binding.source())
                    && actor.equals(binding.ownerId()) && member.id().equals(binding.repositoryRef())
                    && Integer.toString(entry.getValue().version()).equals(binding.assetVersion())
                    && entry.getValue().digest().equals(binding.assetDigest())));
        }
        return available;
    }

    @Transactional
    public Adoption adopt(String actor, String memberId, String id, Adopt input) {
        if (input==null || input.ref()==null || input.content()==null)
            throw new IllegalArgumentException("Enter a Skill revision.");
        String content = input.content().strip();
        if (content.isEmpty() || content.indexOf(0)>=0 || content.getBytes(StandardCharsets.UTF_8).length>16_384
                || content.split("\\R",-1).length>200)
            throw new IllegalArgumentException("Use a nonempty Skill of at most 200 lines and 16 KiB.");
        boundary.lock();
        var member = members.get(actor,memberId);
        var issue = find(actor,member,id);
        var current = availableSkills(actor,member,issue).get(input.ref());
        if (current==null || input.memberRevision()!=member.revision() || input.baseVersion()!=current.version()
                || !current.digest().equals(input.baseDigest()))
            throw new IllegalStateException("The role or Skill changed. Refresh the recurring issue.");
        for (Source source : issue.sources()) {
            var evidence = reviews.find(actor,memberId,source.attemptId());
            if (!evidence.evidenceDigest().equals(source.evidenceDigest()) || evidence.review()==null
                    || evidence.review().revision()!=source.reviewRevision())
                throw new IllegalStateException("The task reviews changed. Refresh the recurring issue.");
        }
        if (content.equals(current.content().strip())) throw new IllegalArgumentException("Change the Skill before adopting.");
        int version = members.adoptImprovement(actor,memberId,member.revision(),input.ref(),current.version(),
                current.digest(),content,id);
        db.audit("MEMBER:"+memberId,null,id,actor,"MEMBER_IMPROVEMENT_ADOPTED",input.ref()+" v"+version);
        return new Adoption(input.ref(),version);
    }
}
