package me.asu.aidev.worker.application;

import java.util.*;
import me.asu.aidev.ai.application.AiProfileCatalog;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskMaterial;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TeamMemberSettingsTest {
    private AiProfileCatalog.NamedProfile model(String id,String name) {
        return new AiProfileCatalog.NamedProfile(id,new AiProfileCatalog.Profile("openai","openai-agents",name,"low",false,1));
    }
    @Test void frozenSourcesKeepTheirContentAndProvenanceOutsideInstructions() {
        var material=new TaskMaterial("knowledge","System guide","Confirmed system facts",null);
        var original=new ArrayList<>(List.of(material));
        var settings=new TeamMembers.Settings(null,null,null,original,List.of(new TeamMembers.Experience("source-task","Review assumptions",new TeamMembers.ReviewSource("attempt",1))));
        var member=new TeamMembers.Profile("member-test",1,"Reviewer","Review changes",List.of(),"A human note","ACTIVE",settings);
        original.clear();var members=new TeamMembers(null,null,null);
        assertThat(members.materials(member)).hasSize(3);
        assertThat(members.materials(member).getLast().content()).contains("source-task","Review assumptions");
        assertThat(members.context(member)).doesNotContain("Confirmed system facts","Review assumptions","A human note");
    }
    @Test void aFixedDefaultDoesNotTurnIntoAnAutomaticSwitchingRange() {
        var db=mock(AuthorityRepository.class);
        var members=spy(new TeamMembers(db,null,null));var task=mock(WorkTask.class);when(task.id()).thenReturn(new TaskId("task-member-test"));
        var settings=new TeamMembers.Settings("model-a","low",null,null,null);
        doReturn(new TeamMembers.Profile("member-test",1,"Member","Work",List.of(),"","ACTIVE",settings)).when(members).forTask("task-member-test");
        var first=model("first","model-a");var second=model("second","model-b");
        var normal=new AiProfileCatalog.Guidance("v1",List.of(first,second),null,"second");
        assertThat(members.guidance(task,normal,false).allowedProfiles()).containsExactly(first);
        assertThat(members.guidance(task,normal,false).version()).isEqualTo("v1");
        assertThat(members.guidance(task,normal,true)).isSameAs(normal);
    }
    @Test void anAllowedRangeFreezesValuesRatherThanOnlyMutableProfileNames() {
        var db=mock(AuthorityRepository.class);
        var members=spy(new TeamMembers(db,null,null));var task=mock(WorkTask.class);when(task.id()).thenReturn(new TaskId("task-member-test"));
        var saved=model("registered","original-model");
        var settings=new TeamMembers.Settings(null,null,List.of(saved),null,null);
        doReturn(new TeamMembers.Profile("member-test",1,"Member","Work",List.of(),"","ACTIVE",settings)).when(members).forTask("task-member-test");
        var changed=new AiProfileCatalog.Guidance("v2",List.of(model("registered","replacement-model")),null,"registered");
        assertThatThrownBy(()->members.guidance(task,changed,false)).isInstanceOf(IllegalStateException.class);
    }
    @Test void actualStartRejectsModelsOutsideTheFrozenMemberRange() {
        var members=spy(new TeamMembers(mock(AuthorityRepository.class),null,null));
        var settings=new TeamMembers.Settings("model-a","low",null,null,null);
        var task=mock(WorkTask.class);when(task.id()).thenReturn(new TaskId("task-member-test"));when(task.type()).thenReturn(TaskType.EXTERNAL_WORK);
        doReturn(new TeamMembers.Profile("member-test",1,"Member","Work",List.of(),"","ACTIVE",settings)).when(members).forTask("task-member-test");
        var candidates=new AiProfileCatalog.Guidance("v1",List.of(model("first","model-a"),model("second","model-b")),null,"");
        members.verifySelection(task,candidates,false,"first","v1");
        assertThatThrownBy(()->members.verifySelection(task,candidates,false,"second","v1")).isInstanceOf(IllegalStateException.class);
    }
}
