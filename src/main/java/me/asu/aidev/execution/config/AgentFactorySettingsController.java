package me.asu.aidev.execution.config;

import java.util.Map;
import me.asu.aidev.modelauth.FactoryModelCatalog;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import me.asu.aidev.authority.AuthorityRepository;

@RestController
@RequestMapping("/api/r1/authority/agent-factory")
public class AgentFactorySettingsController {
    private final AgentFactorySettings settings;private final AuthorityRepository repo;
    private final FactoryModelCatalog catalog;
    public AgentFactorySettingsController(AgentFactorySettings settings,AuthorityRepository repo,FactoryModelCatalog catalog) {
        this.settings=settings;this.repo=repo;this.catalog=catalog;
    }
    @PostMapping("/state") public Object state(@RequestBody String raw) {
        if(!repo.decode(raw,Map.class).isEmpty())throw new IllegalArgumentException();
        return settings.state();
    }
    @PostMapping("/manager-runtime") public Object saveManagerRuntime(@RequestBody String raw) {
        if(raw.length()>16384)throw new IllegalArgumentException("运行配置过长。");
        return settings.saveManagerRuntime(repo.decode(raw,AgentFactorySettings.ManagerRuntimeChange.class));
    }
    @PostMapping("/catalog-context") public ResponseEntity<?> catalogContext() {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(catalog.context());
    }
    @PostMapping("/models") public ResponseEntity<?> models(@RequestBody String raw) {
        if(raw.length()>1024)throw new IllegalArgumentException("MODEL_DIRECTORY_SELECTION_REQUIRED");
        var input=repo.decode(raw,FactoryModelCatalog.Query.class);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(catalog.models(input));
    }
    @ExceptionHandler(SecurityException.class) public ResponseEntity<?> denied() {return ResponseEntity.status(403).body(Map.of("message","请使用有管理员权限的账号保存工厂运行配置。"));}
    @ExceptionHandler({IllegalArgumentException.class,IllegalStateException.class}) public ResponseEntity<?> invalid(RuntimeException error) {return ResponseEntity.unprocessableContent().body(Map.of("message",error.getMessage()==null?"请检查工厂设置。":error.getMessage()));}
}
