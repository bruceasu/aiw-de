package me.asu.aidev.modelauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import me.asu.aidev.execution.config.AgentFactorySettings;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityGrantService;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FactoryModelCatalogTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void deepseekDirectoryUsesOnlyDeepseekKeyAndOfficialEndpoint() throws Exception {
        var boundary=mock(AuthorityBoundary.class);when(boundary.human()).thenReturn("web:admin");
        var settings=mock(AgentFactorySettings.class);
        when(settings.managerRuntime()).thenReturn(new AgentFactorySettings.ManagerRuntime("v1",1,null));
        var catalog=spy(new FactoryModelCatalog(boundary,mock(AuthorityGrantService.class),settings,null,null));
        doReturn("deepseek-test-key").when(catalog).environment("DEEPSEEK_API_KEY");
        doReturn("https://another-provider.invalid").when(catalog).environment("OPENAI_BASE_URL");
        doReturn(json.readTree("{\"data\":[{\"id\":\"account-model\"}]}")).when(catalog).apiModels("deepseek-test-key","https://api.deepseek.com");
        var result=catalog.models(new FactoryModelCatalog.Query("openai-agents","deepseek",false));
        assertThat(result.source()).isEqualTo("DEEPSEEK_API_ACCOUNT");
        assertThat(result.models()).extracting(FactoryModelCatalog.Model::id).containsExactly("account-model");
        verify(catalog,never()).environment("OPENAI_API_KEY");verify(catalog).apiModels("deepseek-test-key","https://api.deepseek.com");
    }
    @Test void missingDeepseekKeyCannotFallBackToOpenAi() {
        var boundary=mock(AuthorityBoundary.class);when(boundary.human()).thenReturn("web:admin");
        var settings=mock(AgentFactorySettings.class);
        when(settings.managerRuntime()).thenReturn(new AgentFactorySettings.ManagerRuntime("v1",1,null));
        var catalog=spy(new FactoryModelCatalog(boundary,mock(AuthorityGrantService.class),settings,null,null));
        doReturn("").when(catalog).environment("DEEPSEEK_API_KEY");doReturn("other-key").when(catalog).environment("OPENAI_API_KEY");
        assertThatThrownBy(()->catalog.models(new FactoryModelCatalog.Query("openai-agents","deepseek",false)))
            .hasMessage("MODEL_DIRECTORY_DEEPSEEK_KEY_NOT_CONFIGURED");
        verify(catalog,never()).apiModels(anyString(),anyString());
    }
    @Test void codexDirectoryUsesReturnedEffortsAndFiltersHiddenOrUnsupportedIds() throws Exception {
        var rows=json.readTree("""
                {"data":[{"model":"model-a","displayName":"Coding","defaultReasoningEffort":"high",
                  "supportedReasoningEfforts":[{"reasoningEffort":"low"},{"reasoningEffort":"high"},{"reasoningEffort":"invented"}]},
                  {"model":"hidden","hidden":true},{"model":"unsupported model"}]}
                """);
        var models=FactoryModelCatalog.parse(rows,"CODEX_RPC");
        assertThat(models).hasSize(1);assertThat(models.getFirst().efforts()).containsExactly("low","high");assertThat(models.getFirst().defaultEffort()).isEqualTo("high");
    }
    @Test void apiKeyDirectoryDoesNotPretendToKnowResponsesOrEffortCapabilities() throws Exception {
        var models=FactoryModelCatalog.parse(json.readTree("{\"data\":[{\"id\":\"model-a\"},{\"id\":\"embedding-model\"}]}"),"OPENAI_API_ACCOUNT");
        assertThat(models).extracting(FactoryModelCatalog.Model::id).containsExactly("model-a","embedding-model");
        assertThat(models).allMatch(model->model.efforts().isEmpty()&&model.defaultEffort()==null);
    }
    @Test void compatibleModelNamesCanContainProviderPathsAndVersions() throws Exception {
        var models=FactoryModelCatalog.parse(json.readTree("{\"data\":[{\"id\":\"vendor/model:release\"}]}"),"OPENAI_API_ACCOUNT");
        assertThat(models).extracting(FactoryModelCatalog.Model::id).containsExactly("vendor/model:release");
        assertThat(ModelAuthContract.modelName("vendor/model:release")).isTrue();
        assertThat(ModelAuthContract.modelName("model\nother")).isFalse();
    }
    @Test void unsupportedProviderCannotFallBack() {
        for(var query:List.of(new FactoryModelCatalog.Query("codex-app-server","deepseek",false),
                new FactoryModelCatalog.Query("openai-agents","other",false)))
            assertThatThrownBy(()->FactoryModelCatalog.validate(query)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void unrecognizedDirectoryCannotBecomeAnInventedModelList() throws Exception {
        var root=json.readTree("{\"unexpected\":[]}");
        assertThatThrownBy(()->FactoryModelCatalog.parse(root,"OPENAI_API_ACCOUNT")).hasMessage("MODEL_DIRECTORY_FORMAT_UNSUPPORTED");
    }
    @Test void catalogReadRequiresAHumanBeforeAnyCredentialOrNetworkAccess() {
        var boundary=mock(AuthorityBoundary.class);
        var catalog=new FactoryModelCatalog(boundary,null,null,null,null);
        assertThatThrownBy(()->catalog.models(new FactoryModelCatalog.Query("openai-agents","openai",false))).isInstanceOf(SecurityException.class);
    }
    @Test void lateDirectoryFromAnOldSavedEnvironmentIsNotCachedAsTheNewSource() throws Exception {
        var boundary=mock(AuthorityBoundary.class);when(boundary.human()).thenReturn("web:admin");
        var settings=mock(AgentFactorySettings.class);
        var config=new AgentFactorySettings.Settings("openai-agents","model-a","medium",true,"python","","");
        when(settings.managerRuntime()).thenReturn(new AgentFactorySettings.ManagerRuntime("source-a",1,config),
                new AgentFactorySettings.ManagerRuntime("source-b",2,config));
        var catalog=spy(new FactoryModelCatalog(boundary,mock(AuthorityGrantService.class),settings,null,null));doReturn("test-api-key").when(catalog).environment("OPENAI_API_KEY");
        doReturn(json.readTree("{\"data\":[{\"id\":\"old-source-model\"}]}")).when(catalog).apiModels(anyString(),anyString());
        var query=new FactoryModelCatalog.Query("openai-agents","openai",false);
        assertThatThrownBy(()->catalog.models(query)).hasMessage("MODEL_DIRECTORY_SOURCE_CHANGED");
        doReturn(json.readTree("{\"data\":[{\"id\":\"new-source-model\"}]}")).when(catalog).apiModels(anyString(),anyString());
        assertThat(catalog.models(query).models()).extracting(FactoryModelCatalog.Model::id).containsExactly("new-source-model");
        verify(catalog,times(2)).apiModels(anyString(),anyString());
    }
}
