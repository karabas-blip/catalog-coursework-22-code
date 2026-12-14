package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanProgress;
import ru.coursework.catalog.model.ScanResult;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ScanServiceTest {
    @TempDir
    Path temporary;

    private final ScanService service = new ScanService();

    @Test
    void aggregatesNestedFilesAndCountsDirectoriesWithoutEscapingTheChosenRoot() throws IOException {
        Path root = Files.createDirectory(temporary.resolve("root"));
        Files.write(root.resolve("обычный файл.bin"), new byte[17]);
        Files.write(root.resolve(".hidden"), new byte[31]);
        Files.createFile(root.resolve("zero.bin"));
        Path nested = Files.createDirectory(root.resolve("nested"));
        Files.write(nested.resolve("deep.bin"), new byte[4096]);
        Path inner = Files.createDirectory(nested.resolve("ещё глубже"));
        Files.write(inner.resolve("данные с пробелом.bin"), new byte[5]);
        Path empty = Files.createDirectory(root.resolve("empty"));

        ScanResult result = scan(root);

        assertFalse(result.cancelled());
        assertTrue(result.issues().isEmpty());
        assertEquals(9, result.nodes().size());
        assertNode(result, root, 4149L, 5, 3, true);
        assertNode(result, nested, 4101L, 2, 1, true);
        assertNode(result, inner, 5L, 1, 0, true);
        assertNode(result, empty, 0L, 0, 0, true);
        assertNode(result, root.resolve("zero.bin"), 0L, 1, 0, true);
        assertTrue(result.nodes().keySet().stream().allMatch(path -> path.startsWith(root)));
        assertFalse(result.nodes().containsKey(root.getParent()));
        assertEquals(Set.of(root.resolve("обычный файл.bin"), root.resolve(".hidden"),
                        root.resolve("zero.bin"), nested, empty),
                Set.copyOf(node(result, root).children()));
        result.nodes().forEach((path, entry) -> assertTrue(entry.children().stream()
                .allMatch(child -> child.getParent().equals(path)), "Only direct children for " + path));
    }

    @Test
    void preservesAnEmptyRootAndMakesTheResultCollectionsImmutable() throws IOException {
        ScanResult result = scan(temporary);
        ScanNode root = node(result, temporary);

        assertEquals(1, result.nodes().size());
        assertNode(result, temporary, 0L, 0, 0, true);
        assertTrue(root.children().isEmpty());
        assertTrue(root.entry().isDirectory());
        assertThrows(UnsupportedOperationException.class, () -> result.nodes().put(temporary, root));
        assertThrows(UnsupportedOperationException.class, () -> root.children().add(temporary));
        assertThrows(UnsupportedOperationException.class,
                () -> result.issues().add(new ScanIssue(temporary, "test")));
    }

    @Test
    void keepsLogicalTotalsLargerThanTwoGiBWithoutWritingLargeContents() throws IOException {
        long largeSize = 3_221_225_472L;
        Path nested = Files.createDirectory(temporary.resolve("nested"));
        Path large = nested.resolve("sparse.bin");
        try (RandomAccessFile sparse = new RandomAccessFile(large.toFile(), "rw")) {
            sparse.setLength(largeSize);
        }
        Files.write(temporary.resolve("small.bin"), new byte[17]);

        ScanResult result = scan(temporary);

        assertNode(result, temporary, largeSize + 17, 2, 1, true);
        assertNode(result, nested, largeSize, 1, 0, true);
        assertNode(result, large, largeSize, 1, 0, true);
    }

    @Test
    void doesNotFollowFileDirectoryBrokenOrCyclicSymbolicLinks() throws IOException {
        Path root = Files.createDirectory(temporary.resolve("root"));
        Files.write(root.resolve("own.bin"), new byte[13]);
        Path outside = Files.createDirectory(temporary.resolve("outside"));
        Files.write(outside.resolve("external.bin"), new byte[500]);
        List<Path> links = List.of(root.resolve("file-link"), root.resolve("directory-link"),
                root.resolve("broken-link"), root.resolve("parent-link"));
        try {
            Files.createSymbolicLink(links.get(0), outside.resolve("external.bin"));
            Files.createSymbolicLink(links.get(1), outside);
            Files.createSymbolicLink(links.get(2), temporary.resolve("missing-target"));
            Files.createSymbolicLink(links.get(3), root);
        } catch (UnsupportedOperationException | IOException | SecurityException error) {
            assumeTrue(false, "Символические ссылки недоступны: " + error);
        }

        ScanResult result = scan(root);

        assertNode(result, root, 13L, 1, 0, true);
        assertEquals(6, result.nodes().size());
        assertTrue(result.issues().isEmpty());
        for (Path link : links) {
            ScanNode entry = node(result, link);
            assertEquals(EntryType.SYMBOLIC_LINK, entry.entry().type());
            assertNull(entry.sizeBytes());
            assertEquals(0, entry.fileCount());
            assertEquals(0, entry.directoryCount());
            assertTrue(entry.children().isEmpty());
        }
        assertFalse(result.nodes().containsKey(outside.resolve("external.bin")));
        assertThrows(IOException.class, () -> scan(links.get(1)));
    }

    @Test
    void reportsMissingAndRegularFileRootsAsErrorsInsteadOfZeroByteSuccesses() throws IOException {
        Path regular = Files.write(temporary.resolve("file.bin"), new byte[17]);

        assertThrows(IOException.class, () -> scan(temporary.resolve("missing")));
        assertThrows(IOException.class, () -> scan(regular));
    }

    @Test
    void countsHardLinkedNamesAccordingToTheDeclaredLogicalSizePolicy() throws IOException {
        Path original = Files.write(temporary.resolve("original.bin"), new byte[41]);
        Path alias = temporary.resolve("alias.bin");
        try {
            Files.createLink(alias, original);
        } catch (UnsupportedOperationException | IOException | SecurityException error) {
            assumeTrue(false, "Жёсткие ссылки недоступны: " + error);
        }
        assertTrue(Files.isSameFile(original, alias));

        ScanResult result = scan(temporary);

        assertNode(result, temporary, 82L, 2, 0, true);
        assertEquals(41L, node(result, original).sizeBytes());
        assertEquals(41L, node(result, alias).sizeBytes());
    }

    @Test
    void returnsAnExplicitlyIncompleteRootWhenCancellationWasAlreadyRequested() throws IOException {
        Files.write(temporary.resolve("not-read.bin"), new byte[100]);

        ScanResult result = service.scan(temporary, () -> true, progress -> { });

        assertTrue(result.cancelled());
        ScanNode root = node(result, temporary);
        assertTrue(root.entry().isDirectory());
        assertFalse(root.complete());
        assertEquals(0L, root.sizeBytes());
        assertEquals(0, root.fileCount());
        assertEquals(0, root.directoryCount());
        assertTrue(root.children().isEmpty());
    }

    @Test
    void returnsUsablePartialTotalsWhenCancelledDuringProgress() throws IOException {
        int totalFiles = 600;
        for (int index = 0; index < totalFiles; index++) {
            Files.write(temporary.resolve("file-" + index + ".bin"), new byte[1]);
        }
        AtomicBoolean cancelled = new AtomicBoolean();
        List<ScanProgress> progress = new ArrayList<>();

        ScanResult result = service.scan(temporary, cancelled::get, update -> {
            progress.add(update);
            if (update.fileCount() > 0) cancelled.set(true);
        });

        ScanNode root = node(result, temporary);
        assertTrue(result.cancelled());
        assertFalse(root.complete());
        assertTrue(root.fileCount() > 0 && root.fileCount() < totalFiles,
                "Some files should be retained and the rest should remain unscanned");
        assertEquals(root.fileCount(), root.sizeBytes());
        assertTrue(root.children().stream().allMatch(result.nodes()::containsKey));
        assertTrue(progress.size() >= 2, "Progress contains start and a non-empty observation");
        for (int index = 1; index < progress.size(); index++) {
            assertTrue(progress.get(index).fileCount() >= progress.get(index - 1).fileCount());
            assertTrue(progress.get(index).knownBytes() >= progress.get(index - 1).knownBytes());
        }
    }

    @Test
    void marksEveryAncestorPartialWhenANestedDirectoryCannotBeRead() throws IOException {
        assumeTrue(Files.getFileStore(temporary).supportsFileAttributeView("posix"),
                "Тест отказа доступа требует POSIX-права");
        Files.write(temporary.resolve("readable.bin"), new byte[5]);
        Path parent = Files.createDirectory(temporary.resolve("parent"));
        Files.write(parent.resolve("visible.bin"), new byte[7]);
        Path blocked = Files.createDirectory(parent.resolve("restricted"));
        Path secret = Files.write(blocked.resolve("secret.bin"), new byte[89]);
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(blocked);
        try {
            Files.setPosixFilePermissions(blocked, Set.of());
            assumeTrue(permissionDenialIsEnforced(blocked),
                    "Процесс может читать каталог вопреки установленным правам");

            ScanResult result = scan(temporary);

            assertFalse(result.cancelled());
            assertNode(result, temporary, 12L, 2, null, false);
            assertNode(result, parent, 7L, 1, null, false);
            assertFalse(node(result, blocked).complete());
            assertFalse(result.nodes().containsKey(secret));
            assertTrue(result.issues().stream().anyMatch(issue -> issue.path().equals(blocked)));
            assertTrue(node(result, parent).children().contains(blocked));
        } finally {
            Files.setPosixFilePermissions(blocked, original);
        }
    }

    @Test
    void reportsAnUnreadableRootAsAnError() throws IOException {
        assumeTrue(Files.getFileStore(temporary).supportsFileAttributeView("posix"),
                "Тест отказа доступа требует POSIX-права");
        Path blocked = Files.createDirectory(temporary.resolve("restricted-root"));
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(blocked);
        try {
            Files.setPosixFilePermissions(blocked, Set.of());
            assumeTrue(permissionDenialIsEnforced(blocked),
                    "Процесс может читать каталог вопреки установленным правам");

            assertThrows(IOException.class, () -> scan(blocked));
        } finally {
            Files.setPosixFilePermissions(blocked, original);
        }
    }

    private ScanResult scan(Path root) throws IOException {
        return service.scan(root, () -> false, progress -> { });
    }

    private ScanNode node(ScanResult result, Path path) {
        ScanNode node = result.nodes().get(path.toAbsolutePath().normalize());
        assertNotNull(node, "Expected scan node " + path);
        return node;
    }

    private void assertNode(ScanResult result, Path path, Long size, long files,
                            Integer directories, boolean complete) {
        ScanNode node = node(result, path);
        assertEquals(size, node.sizeBytes(), "Size of " + path);
        assertEquals(files, node.fileCount(), "File count of " + path);
        if (directories != null) assertEquals(directories.longValue(), node.directoryCount(), "Directory count of " + path);
        assertEquals(complete, node.complete(), "Completeness of " + path);
    }

    private boolean permissionDenialIsEnforced(Path directory) throws IOException {
        try (DirectoryStream<Path> ignored = Files.newDirectoryStream(directory)) {
            return false;
        } catch (AccessDeniedException expected) {
            return true;
        }
    }
}
