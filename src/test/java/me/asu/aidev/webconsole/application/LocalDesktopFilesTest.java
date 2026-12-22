package me.asu.aidev.webconsole.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class LocalDesktopFilesTest {
    @TempDir Path scratch;

    @Test
    void editsVirtualFilesAndRejectsAStaleVersion() throws Exception {
        var files = new LocalDesktopFiles(scratch.resolve("desktop").toString());
        files.prepare("admin");
        assertEquals(7, files.list("/").size());
        assertEquals("terminals.json", files.list("/proc").getFirst().name());
        assertEquals("admin", files.list("/home").getFirst().name());

        String path = "/workspace/notes.txt";
        files.upload(path, new ByteArrayInputStream("original\r\n".getBytes(StandardCharsets.UTF_8)));
        var original = files.readText(path);
        files.saveText(path, original.version(), "revised\r\n");
        assertEquals("revised\r\n", Files.readString(scratch.resolve("desktop/workspace/notes.txt")));
        var conflict = assertThrows(ResponseStatusException.class, () -> files.saveText(path, original.version(), "stale"));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        assertEquals("revised\r\n", files.readText(path).text());

        files.change("copy", path, "/share/notes.txt");
        files.change("move", "/share/notes.txt", "/tmp/notes.txt");
        assertEquals("revised\r\n", files.readText("/tmp/notes.txt").text());
        files.change("delete", "/tmp/notes.txt", null);
        assertFalse(Files.exists(scratch.resolve("desktop/tmp/notes.txt")));
    }

    @Test
    void rejectsTraversalAndReservedMounts() throws Exception {
        var files = new LocalDesktopFiles(scratch.resolve("desktop").toString());
        files.prepare("admin");
        assertThrows(ResponseStatusException.class, () -> files.list("/workspace/../../"));
        assertThrows(ResponseStatusException.class, () -> files.list("/workspace/C:\\"));
        assertThrows(ResponseStatusException.class, () -> files.change("delete", "/workspace", null));
        assertThrows(ResponseStatusException.class, () -> files.upload("/proc/terminals.json", new ByteArrayInputStream(new byte[0])));
    }

    @Test
    void copiesAndMovesDirectoryTreesWithoutOverwritingOrNestingThem() throws Exception {
        var files = new LocalDesktopFiles(scratch.resolve("desktop").toString());
        files.prepare("admin");
        files.change("mkdir", null, "/workspace/project");
        files.change("mkdir", null, "/workspace/project/docs");
        files.change("mkdir", null, "/workspace/project/empty");
        files.upload("/workspace/project/docs/readme.txt", new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)));
        files.change("mkdir", null, "/share/destination");

        var child = "/workspace/project/docs/project";
        for (String action : new String[]{"copy", "move"}) {
            var invalid = assertThrows(ResponseStatusException.class, () -> files.change(action, "/workspace/project", child));
            assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatusCode());
        }

        var copy = "/share/destination/project";
        files.change("copy", "/workspace/project", copy);
        assertEquals("hello", files.readText(copy + "/docs/readme.txt").text());
        assertEquals("hello", files.readText("/workspace/project/docs/readme.txt").text());
        assertEquals(2, files.list(copy).size());
        assertEquals(0, files.list(copy + "/empty").size());
        assertThrows(FileAlreadyExistsException.class, () -> files.change("copy", "/workspace/project", copy));
        assertEquals("hello", files.readText(copy + "/docs/readme.txt").text());

        files.change("move", copy, "/tmp/project");
        assertFalse(Files.exists(scratch.resolve("desktop/share/destination/project")));
        assertEquals("hello", files.readText("/tmp/project/docs/readme.txt").text());
        try (var remaining = Files.list(scratch.resolve("desktop/share/destination"))) {
            assertEquals(0, remaining.count());
        }
    }

    @Test
    void savesANewDocumentWithoutReplacingAnExistingFile() throws Exception {
        var files = new LocalDesktopFiles(scratch.resolve("desktop").toString());
        files.prepare("admin");
        var path = "/workspace/new.md";
        var saved = files.createText(path, "# Draft\r\n");
        assertEquals(saved, files.readText(path));
        assertThrows(ResponseStatusException.class, () -> files.createText(path, "replacement"));
        assertEquals("# Draft\r\n", files.readText(path).text());
    }
}
