package me.asu.aidev.work.application;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import me.asu.aidev.execution.guard.GuardContract.Command;
import me.asu.aidev.execution.guard.TaskChecks.ApprovalMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskContentTest {
    @Test
    void riskModeOnlyPreauthorizesKnownVersionQueries() {
        var version = new Command("version", List.of("python", "--version"), ".", "workspace", 1000, 512, 16777216, 1);
        var tests = new Command("tests", List.of("python", "-m", "unittest"), ".", "workspace", 1000, 512, 16777216, 1);
        var otherProgram = new Command("local", List.of("./python", "--version"), ".", "workspace", 1000, 512, 16777216, 1);
        var commands = List.of(version, tests, otherProgram);

        assertThat(ApprovalMode.ALWAYS.automaticCommands(commands)).isEmpty();
        assertThat(ApprovalMode.RISK.automaticCommands(commands)).containsExactly("version");
        assertThat(ApprovalMode.NEVER.automaticCommands(commands)).containsExactly("version", "tests", "local");
    }

    @Test
    void sharesTheUtf8BudgetBetweenInstructionAndAcceptance() {
        String instruction = "Implement";
        String heading = "\n\nAcceptance criteria:\n";
        String criteria = "验".repeat(21_000) + "x".repeat(65_536 - instruction.length() - heading.length() - 63_000);

        String content = TaskController.taskContent(instruction, criteria);

        assertThat(content.getBytes(StandardCharsets.UTF_8)).hasSize(65_536);
        assertThat(TaskController.taskContent(content, null)).isEqualTo(content);
        assertThatThrownBy(() -> TaskController.taskContent(instruction, criteria + "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
