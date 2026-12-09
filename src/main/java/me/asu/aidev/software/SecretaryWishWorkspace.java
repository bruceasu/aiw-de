package me.asu.aidev.software;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary.Principal;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.guard.GuardContract.Command;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** An administrator may grant a directory to one wish. Plane configuration supplies the optional default. */
@Component
public class SecretaryWishWorkspace {
    public record Project(String id,String name,String checkId) {}
    public record DirectoryGrant(String id,String directory) {}
    public static final class ApprovedProject {
        private final String owner,location;
        private final Project project;
        private final List<Command> commands;

        private ApprovedProject(String owner,String location,Project project,List<Command> commands) {
            this.owner=owner;this.location=location;this.project=project;this.commands=commands;
        }
        public String owner(){return owner;}
        public String location(){return location;}
        public Project project(){return project;}
        public List<Command> commands(){return commands;}
    }
    private final AuthorityRepository repo;
    private final String actor,location,name;
    private final List<Command> commands;
    public SecretaryWishWorkspace(AuthorityRepository repo,
            @Value("${aiwde.secretary.wish-actor:}") String actor,
            @Value("${aiwde.secretary.wish-directory:}") String location,
            @Value("${aiwde.secretary.wish-project-name:}") String name,
            @Value("${aiwde.secretary.wish-check-argv:[]}") String check) {
        this.repo=repo;this.actor=actor;this.location=location;this.name=name;
        var argv=List.of(repo.decode(check,String[].class));
        commands=argv.isEmpty()?List.of():List.of(new Command("verify-project",argv,".","workspace",60_000,32_768,268_435_456,12));
    }
    public DirectoryGrant grant(String goal,String operator) {
        return repo.jdbc().query("""
                SELECT p.grant_id,p.directory FROM goal_project_directory p JOIN goal_draft g ON g.id=p.goal_id
                 WHERE g.id=? AND g.actor=? AND g.deleted=FALSE
                """,(rs,n)->new DirectoryGrant(rs.getString(1),rs.getString(2)),goal,operator).stream().findFirst().orElse(null);
    }

    /** The caller holds the wish lock and has checked administrator access and ownership. */
    public void changeDirectory(String goal,String operator,String expectedGrantId,String directory) {
        var previous=grant(goal,operator);
        String canonical=directory==null?null:realDirectory(directory).toString();
        if(Objects.equals(previous==null?null:previous.directory(),canonical))return;
        if(!Objects.equals(expectedGrantId,previous==null?null:previous.id()))
            throw new IllegalStateException("The selected project authorization changed.");
        // Keep the new grant ID on removal so an old add request cannot restore a revoked directory.
        int changed=repo.jdbc().update("""
                INSERT INTO goal_project_directory(goal_id,grant_id,directory)
                SELECT id,?,? FROM goal_draft WHERE id=? AND actor=? AND deleted=FALSE
                ON CONFLICT(goal_id) DO UPDATE SET grant_id=excluded.grant_id,directory=excluded.directory
                """,UUID.randomUUID().toString(),canonical,goal,operator);
        if(changed!=1)throw new SecurityException("Goal is not owned by this operator or is deleted.");
    }

    public ApprovedProject forOwner(Principal principal,String goal) {
        String operator=repo.actor(principal.owner());
        return resolve(principal.owner(),operator,grant(goal,operator));
    }

    public ApprovedProject forOperator(String operator,DirectoryGrant grant) {
        return resolve("console:"+operator,operator,grant);
    }

    private ApprovedProject resolve(String owner,String operator,DirectoryGrant grant) {
        if(grant!=null&&grant.directory()!=null) {
            Path real=realDirectory(grant.directory());
            if(!real.toString().equals(grant.directory()))throw new IllegalStateException("The selected project authorization changed.");
            return new ApprovedProject(owner,real.toString(),new Project(grant.id(),real.getFileName().toString(),null),List.of());
        }
        if(actor.isBlank()||location.isBlank()||!actor.equals(operator))return null;
        Path real=realDirectory(location);
        String label=name.isBlank()?real.getFileName().toString():name;
        String id=AuthorityRepository.hash(owner+"\n"+real+"\n"+label+"\n"+commands);
        return new ApprovedProject(owner,real.toString(),new Project(id,label,commands.isEmpty()?null:commands.getFirst().id()),commands);
    }

    private static Path realDirectory(String location) {
        try {
            if(location.isBlank()||location.length()>4096)throw new IllegalArgumentException("Enter an existing absolute project directory.");
            var directory=Path.of(location);
            if(!directory.isAbsolute())throw new IllegalStateException("Configured project directory must be absolute.");
            var real=directory.toRealPath();
            if(real.getParent()==null||!Files.isDirectory(real))throw new IllegalStateException("Configure a dedicated project directory.");
            return real;
        } catch(java.nio.file.InvalidPathException e) {
            throw new IllegalArgumentException("Enter an existing absolute project directory.");
        } catch(IOException e) {
            throw new IllegalStateException("Configured project directory is unavailable.",e);
        }
    }
}
