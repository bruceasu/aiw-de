package me.asu.aidev.work.application;

import java.util.Base64;
import java.util.List;
import me.asu.aidev.execution.skills.SkillFileContract;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ImageAttachmentsTest {
    private ImageAttachments.Image png(String id,int size) {
        byte[] bytes=new byte[size];
        byte[] header={(byte)137,80,78,71,13,10,26,10};
        System.arraycopy(header,0,bytes,0,header.length);
        return new ImageAttachments.Image(id,"image/png",SkillFileContract.hash(bytes),Base64.getEncoder().encodeToString(bytes));
    }
    @Test void acceptsAndDeduplicatesValidatedImages() {
        var first=png("one",32);
        assertThat(ImageAttachments.checked(List.of(first))).containsExactly(first);
        assertThat(ImageAttachments.merge(List.of(first),List.of(png("other",32)))).containsExactly(first);
    }
    @Test void rejectsChangedContentsAndOversizedSets() {
        var first=png("one",300000);
        assertThatThrownBy(()->ImageAttachments.checked(List.of(first,png("two",300000)))).hasMessageContaining("512 KiB");
        var changed=new ImageAttachments.Image("one","image/png",first.sha256(),png("one",33).base64());
        assertThatThrownBy(()->ImageAttachments.checked(List.of(changed))).isInstanceOf(IllegalArgumentException.class);
    }
}
