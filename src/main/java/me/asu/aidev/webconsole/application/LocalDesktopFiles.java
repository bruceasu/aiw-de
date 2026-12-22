package me.asu.aidev.webconsole.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class LocalDesktopFiles {
    private static final Set<String> MOUNTS = Set.of("home", "root", "opt", "workspace", "share", "tmp", "proc");
    private static final long MAX_UPLOAD = 32 * 1024 * 1024;
    private static final int MAX_TEXT = 2 * 1024 * 1024;
    private final String configuredRoot;
    private Path root;

    public record Entry(String name, boolean directory, long size) {}
    public record TextFile(String text, String version) {}

    public LocalDesktopFiles(@Value("${aiwde.local-desktop.root:}") String configuredRoot) {
        this.configuredRoot = configuredRoot;
    }

    public boolean enabled() { return !configuredRoot.isBlank(); }

    public synchronized void prepare(String username) throws IOException {
        if (root == null) {
            Path candidate = Files.createDirectories(Path.of(configuredRoot).toAbsolutePath()).toRealPath();
            for (String name : MOUNTS) {
                if (!"proc".equals(name)) createDirectory(candidate, candidate.resolve(name));
            }
            root = candidate;
        }
        checkName(username);
        createDirectory(root, root.resolve("home"));
        createDirectory(root, root.resolve("home").resolve(username));
    }

    private static void createDirectory(Path root, Path candidate) throws IOException {
        verify(root, candidate);
        if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(candidate);
    }

    public List<Entry> list(String name) throws IOException {
        if ("/".equals(name)) return MOUNTS.stream().sorted().map(n -> new Entry(n, true, 0)).toList();
        if ("/proc".equals(name)) return List.of(new Entry("terminals.json", false, 0));
        Path directory = directory(name);
        List<Entry> items = new ArrayList<>();
        try (var children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                String namePart = child.getFileName().toString();
                if (!validName(namePart) || temporary(namePart) || Files.isSymbolicLink(child)) continue;
                try {
                    if (!child.toRealPath().startsWith(root)) continue;
                    var attrs = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (attrs.isDirectory() || attrs.isRegularFile()) {
                        items.add(new Entry(namePart, attrs.isDirectory(), attrs.isDirectory() ? 0 : attrs.size()));
                    }
                } catch (java.nio.file.NoSuchFileException ignored) { /* Entry removed while listing. */ }
            }
        }
        items.sort(Comparator.comparing(Entry::directory).reversed().thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
        return items;
    }

    public Path directory(String name) throws IOException {
        Path path = resolve(name);
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw error(HttpStatus.NOT_FOUND, "desktop.error.directoryMissing");
        return path;
    }

    public Path file(String name) throws IOException {
        Path path = resolve(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw error(HttpStatus.NOT_FOUND, "desktop.error.fileMissing");
        return path;
    }

    public void change(String action, String source, String target) throws IOException {
        if ("copy".equals(action)) {
            copy(writable(source), writable(target));
            return;
        }
        synchronized (this) {
            switch (action) {
                case "mkdir" -> Files.createDirectory(writable(target));
                case "move" -> {
                    Path from = writable(source), to = writable(target);
                    rejectDescendant(from, to);
                    Files.move(from, to);
                }
                case "delete" -> Files.delete(writable(source));
                default -> throw error(HttpStatus.BAD_REQUEST, "desktop.error.operation");
            }
        }
    }

    private void copy(Path source, Path target) throws IOException {
        rejectDescendant(source, target);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(target.toString());
        Path staging = Files.createTempDirectory(target.getParent().toRealPath(), ".aiw-copy-");
        Path staged = staging.resolve("entry");
        try {
            Files.walkFileTree(source, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                    verifyCopySource(directory);
                    if (!directory.equals(source) && temporary(directory.getFileName().toString())) return FileVisitResult.SKIP_SUBTREE;
                    Files.createDirectory(staged.resolve(source.relativize(directory)));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    if (!file.equals(source) && temporary(file.getFileName().toString())) return FileVisitResult.CONTINUE;
                    verifyCopySource(file);
                    if (!attributes.isRegularFile()) throw error(HttpStatus.FORBIDDEN, "desktop.error.protected");
                    Path copied = Files.copy(file, staged.resolve(source.relativize(file)), LinkOption.NOFOLLOW_LINKS);
                    if (!Files.isRegularFile(copied, LinkOption.NOFOLLOW_LINKS)) throw error(HttpStatus.FORBIDDEN, "desktop.error.protected");
                    return FileVisitResult.CONTINUE;
                }
            });
            publish(staged, target);
        } finally {
            removeStaging(staging);
        }
    }

    private static void rejectDescendant(Path source, Path target) throws IOException {
        if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) && target.getParent().toRealPath().startsWith(source.toRealPath())) {
            throw error(HttpStatus.BAD_REQUEST, "desktop.error.descendant");
        }
    }

    private static void verifyCopySource(Path path) throws IOException {
        if (!path.toRealPath().equals(path)) throw error(HttpStatus.FORBIDDEN, "desktop.error.protected");
    }

    private synchronized void publish(Path staged, Path target) throws IOException {
        verify(root, target.getParent());
        Files.move(staged, target);
    }

    private static boolean temporary(String name) {
        return name.startsWith(".aiw-upload-") || name.startsWith(".aiw-editor-") || name.startsWith(".aiw-copy-");
    }

    private static void removeStaging(Path staging) throws IOException {
        Files.walkFileTree(staging, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                if (directory.toRealPath().equals(directory)) return FileVisitResult.CONTINUE;
                Files.delete(directory);
                return FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                try { Files.delete(file); }
                catch (java.nio.file.AccessDeniedException error) {
                    var dos = Files.getFileAttributeView(file, java.nio.file.attribute.DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                    if (dos == null || !attributes.isRegularFile() || !dos.readAttributes().isReadOnly()) throw error;
                    dos.setReadOnly(false);
                    Files.delete(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public void upload(String name, InputStream input) throws IOException {
        Path target = writable(name);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw error(HttpStatus.CONFLICT, "desktop.error.exists");
        Path pending = Files.createTempFile(target.getParent(), ".aiw-upload-", ".part");
        try {
            try (var output = Files.newOutputStream(pending)) {
                long copied = 0;
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = input.read(buffer)) != -1;) {
                    copied += read;
                    if (copied > MAX_UPLOAD) throw error(HttpStatus.PAYLOAD_TOO_LARGE, "desktop.error.uploadSize");
                    output.write(buffer, 0, read);
                }
            }
            publish(pending, target);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    public TextFile readText(String name) throws IOException {
        byte[] bytes;
        try (var input = Files.newInputStream(file(name))) { bytes = input.readNBytes(MAX_TEXT + 1); }
        if (bytes.length > MAX_TEXT) throw error(HttpStatus.PAYLOAD_TOO_LARGE, "desktop.error.textSize");
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (text.indexOf(0) >= 0) throw error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "desktop.error.textEncoding");
            return new TextFile(text, version(bytes));
        } catch (CharacterCodingException error) {
            throw error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "desktop.error.textEncoding");
        }
    }

    public synchronized TextFile saveText(String name, String expected, String text) throws IOException {
        Path target = file(name);
        if (!Files.isWritable(target)) throw error(HttpStatus.FORBIDDEN, "desktop.error.denied");
        byte[] bytes = textBytes(text);
        Path pending = Files.createTempFile(target.getParent(), ".aiw-editor-", ".part");
        try {
            Files.write(pending, bytes);
            if (!readText(name).version().equals(expected)) throw error(HttpStatus.CONFLICT, "desktop.error.textChanged");
            var posix = Files.getFileAttributeView(target, PosixFileAttributeView.class);
            if (posix != null) Files.setPosixFilePermissions(pending, posix.readAttributes().permissions());
            var acl = Files.getFileAttributeView(target, AclFileAttributeView.class);
            if (acl != null) Files.getFileAttributeView(pending, AclFileAttributeView.class).setAcl(acl.getAcl());
            Files.move(pending, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
        return new TextFile(text, version(bytes));
    }

    public TextFile createText(String name, String text) throws IOException {
        byte[] bytes = textBytes(text);
        upload(name, new ByteArrayInputStream(bytes));
        return new TextFile(text, version(bytes));
    }

    private static byte[] textBytes(String text) {
        if (text == null || text.indexOf(0) >= 0) throw error(HttpStatus.BAD_REQUEST, "desktop.error.textEncoding");
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT) throw error(HttpStatus.PAYLOAD_TOO_LARGE, "desktop.error.textSize");
        return bytes;
    }

    private static String version(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private Path writable(String name) throws IOException {
        Path path = resolve(name);
        if (path.getNameCount() - root.getNameCount() < 2) throw error(HttpStatus.FORBIDDEN, "desktop.error.protected");
        return path;
    }

    private Path resolve(String name) throws IOException {
        if (name == null || !name.startsWith("/") || name.length() > 4096) throw error(HttpStatus.BAD_REQUEST, "desktop.error.path");
        if ("/".equals(name)) return root;
        String[] segments = name.substring(1).split("/", -1);
        if (!MOUNTS.contains(segments[0]) || "proc".equals(segments[0])) throw error(HttpStatus.FORBIDDEN, "desktop.error.protected");
        Path path = root;
        for (String part : segments) {
            checkName(part);
            path = path.resolve(part);
            verify(root, path);
        }
        return path;
    }

    private static void verify(Path root, Path path) throws IOException {
        if (Files.isSymbolicLink(path) || Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !path.toRealPath().startsWith(root)) {
            throw error(HttpStatus.FORBIDDEN, "desktop.error.protected");
        }
    }

    private static void checkName(String name) {
        if (!validName(name)) throw error(HttpStatus.BAD_REQUEST, "desktop.error.path");
    }

    private static boolean validName(String name) {
        if (name.isBlank() || name.endsWith(".") || name.endsWith(" ") || name.length() > 255
                || name.chars().anyMatch(c -> c < 32 || "\\/:*?\"<>|".indexOf(c) >= 0)) return false;
        return !name.split("\\.", 2)[0].toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³]");
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
