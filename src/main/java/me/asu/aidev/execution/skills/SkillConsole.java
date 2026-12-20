package me.asu.aidev.execution.skills;

import jakarta.servlet.http.HttpSession;
import java.util.List;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;

@RestController
public class SkillConsole {
    private final SkillFiles skills;
    private final ManagerProfileSelection manager;
    private final WebConsoleSecurityService security;

    public SkillConsole(SkillFiles skills, ManagerProfileSelection manager, WebConsoleSecurityService security) {
        this.skills = skills;
        this.manager = manager;
        this.security = security;
    }

    @GetMapping("/ui/skills")
    public ModelAndView page(HttpSession session) {
        security.requireOperator(session);
        return new ModelAndView("ui/platform-skills");
    }

    @GetMapping("/api/skills")
    public List<SkillFiles.CatalogueVersion> catalogue(HttpSession session) {
        return skills.catalogue(actor(session));
    }

    @GetMapping("/api/skills/builtin")
    public List<SkillFiles.BuiltinCatalogueEntry> builtin(HttpSession session) {
        security.requireOperator(session);
        return skills.builtinCatalogue();
    }

    @GetMapping("/api/skills/{ref}/versions")
    public List<SkillFiles.CatalogueVersion> versions(HttpSession session, @PathVariable String ref) {
        return skills.versions(actor(session),ref);
    }

    @PostMapping("/api/skills")
    public SkillFiles.CatalogueVersion save(HttpSession session, @RequestBody SkillFiles.CatalogueEdit edit) {
        return skills.saveCatalogue(actor(session),edit);
    }

    @PostMapping("/api/skills/manager-review")
    public Object review(HttpSession session, @RequestBody ManagerProfileSelection.SkillDraft draft) {
        return manager.reviewSkill(actor(session),draft);
    }

    private String actor(HttpSession session) {
        security.requireOperator(session);
        return security.actor(session);
    }
}
