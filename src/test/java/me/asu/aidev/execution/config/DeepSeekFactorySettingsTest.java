package me.asu.aidev.execution.config;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DeepSeekFactorySettingsTest {
    private AgentFactorySettings.Settings deepseek(String protocol,String effort,String credential) {
        return new AgentFactorySettings.Settings("openai-agents","account-model",effort,true,"python","","",credential,credential==null?null:1L,"deepseek",protocol);
    }
    @Test void existingSettingsRemainOpenAiResponses() {
        var old=new AgentFactorySettings.Settings("openai-agents","account-model","medium",true,"python","","");
        assertThat(old.apiProvider()).isEqualTo("openai");assertThat(old.apiProtocol()).isEqualTo("responses");
    }
    @Test void chatgptCredentialsCannotBeSentToDeepseek() {
        assertThatThrownBy(()->deepseek("responses","none","MC-00000000-0000-0000-0000-000000000000"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ChatGPT OAuth");
    }
    @Test void protocolChangesCreateDifferentWorkerIdentities() {
        var responses=deepseek("responses","none",null);var chat=deepseek("chat-completions","none",null);
        assertThat(responses.workerRuntime()).isNotEqualTo(chat.workerRuntime());
    }
    @Test void unsupportedThinkingSettingsAreRejectedInsteadOfSilentlyChanged() {
        assertThatCode(()->deepseek("responses","max",null)).doesNotThrowAnyException();
        assertThatCode(()->deepseek("chat-completions","high",null)).doesNotThrowAnyException();
        assertThatThrownBy(()->deepseek("responses","medium",null)).isInstanceOf(IllegalArgumentException.class);
    }
}
