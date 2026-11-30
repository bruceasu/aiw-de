package me.asu.aidev.software;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import me.asu.aidev.authority.AuthorityBoundary.Principal;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.guard.GuardContract.Command;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** One operator-configured workspace grant. Paths and commands only come from Plane configuration. */
@Component
public class SecretaryWishWorkspace {
    public record Project(String id,String name,String checkId) {}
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
            @Value("${aidev.secretary.wish-actor:}") String actor,
            @Value("${aidev.secretary.wish-directory:}") String location,
            @Value("${aidev.secretary.wish-project-name:}") String name,
            @Value("${aidev.secretary.wish-check-argv:[]}") String check) {
        this.repo=repo;this.actor=actor;this.location=location;this.name=name;
        var argv=List.of(repo.decode(check,String[].class));
        commands=argv.isEmpty()?List.of():List.of(new Command("verify-project",argv,".","workspace",60_000,32_768,268_435_456,12));
    }
    public ApprovedProject forOwner(Principal principal) {
        if(actor.isBlank()||location.isBlank()||!actor.equals(repo.actor(principal.owner())))return null;
        return resolve(principal.owner());
    }

    public ApprovedProject forOperator(String operator) {
        if(actor.isBlank()||location.isBlank()||!actor.equals(operator))return null;
        return resolve("console:"+operator);
    }

    private ApprovedProject resolve(String owner) {
        try {
            var directory=Path.of(location);
            if(!directory.isAbsolute())throw new IllegalStateException("Configured project directory must be absolute.");
            var real=directory.toRealPath();
            if(real.getParent()==null||!Files.isDirectory(real))throw new IllegalStateException("Configure a dedicated project directory.");
            String label=name.isBlank()?real.getFileName().toString():name;
            String id=AuthorityRepository.hash(owner+"\n"+real+"\n"+label+"\n"+commands);
            return new ApprovedProject(owner,real.toString(),new Project(id,label,commands.isEmpty()?null:commands.getFirst().id()),commands);
        } catch(IOException e) {
            throw new IllegalStateException("Configured project directory is unavailable.",e);
        }
    }
}
