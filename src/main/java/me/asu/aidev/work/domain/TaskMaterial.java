package me.asu.aidev.work.domain;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import me.asu.aidev.authority.AuthorityRepository;

public record TaskMaterial(String kind, String title, String content, String digest) {
    public TaskMaterial {
        if (!Set.of("skill", "knowledge").contains(kind))
            throw new IllegalArgumentException("Choose a method or reference source");
        if (title == null || title.isBlank() || title.length() > 160 || title.indexOf(0) >= 0)
            throw new IllegalArgumentException("Required text is empty or too long (maximum 160)");
        title = title.strip();
        if (content == null || content.isBlank() || content.indexOf(0) >= 0
                || content.getBytes(StandardCharsets.UTF_8).length > 131_072)
            throw new IllegalArgumentException("A text source must contain 1 to 128 KiB");
        String actual = AuthorityRepository.hash(content);
        if (digest != null && !digest.equals(actual))
            throw new IllegalArgumentException("Source digest differs from content");
        digest = actual;
    }

    public static List<TaskMaterial> validateList(List<TaskMaterial> sources) {
        var result = sources == null ? List.<TaskMaterial>of() : List.copyOf(sources);
        if (result.size() > 8 || result.stream().mapToInt(source -> source.content().getBytes(StandardCharsets.UTF_8).length).sum() > 524_288)
            throw new IllegalArgumentException("Select up to eight text sources totaling 512 KiB");
        return result;
    }
}
