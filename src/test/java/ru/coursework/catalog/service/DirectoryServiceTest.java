package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.coursework.catalog.model.DirectoryListing;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.FileEntry;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class DirectoryServiceTest {
    @TempDir
    Path temporary;

    private final DirectoryService service = new DirectoryService();

    @Test
    void listsOnlyDirectChildrenAndPreservesFileSizesAndEmptyDirectories() throws IOException {
        Path root = Files.createDirectory(temporary.resolve("root"));
        Files.write(root.resolve("обычный файл.bin"), new byte[17]);
        Files.write(root.resolve(".hidden"), new byte[31]);
        Files.createFile(root.resolve("zero.bin"));
        Path nested = Files.createDirectory(root.resolve("nested"));
        Files.write(nested.resolve("deep.bin"), new byte[100]);
        Files.createDirectory(root.resolve("empty"));

        DirectoryListing listing = service.list(root);

        assertEquals(5, listing.entries().size());
        assertEquals(root.toAbsolutePath(), listing.directory().path());
        assertTrue(listing.entries().stream().allMatch(entry -> entry.path().getParent().equals(root)));
        assertEquals(17L, named(listing, "обычный файл.bin").sizeBytes());
        assertEquals(31L, named(listing, ".hidden").sizeBytes());
        assertEquals(0L, named(listing, "zero.bin").sizeBytes());
        assertTrue(named(listing, "empty").isDirectory());
        assertNull(named(listing, "nested").sizeBytes());
        assertNotNull(named(listing, "обычный файл.bin").creationTime());
    }

    @Test
    void placesDirectoriesFirstAndUsesDeterministicNameOrdering() throws IOException {
        Files.createDirectory(temporary.resolve("zeta"));
        Files.createDirectory(temporary.resolve("alpha"));
        Files.createFile(temporary.resolve("b.txt"));
        Files.createFile(temporary.resolve("A-first.txt"));
        Files.createFile(temporary.resolve("a-second.TXT"));

        List<String> names = service.list(temporary).entries().stream().map(FileEntry::name).toList();

        assertEquals(List.of("alpha", "zeta", "A-first.txt", "a-second.TXT", "b.txt"), names);
    }

    @Test
    void representsAnEmptyDirectoryAndReturnsAnImmutableResult() throws IOException {
        DirectoryListing listing = service.list(temporary);

        assertTrue(listing.directory().isDirectory());
        assertEquals(temporary.toAbsolutePath(), listing.directory().path());
        assertTrue(listing.entries().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> listing.entries().add(listing.directory()));
    }

    @Test
    void reportsMissingAndNonDirectoryRootsInsteadOfReturningAnEmptySuccess() throws IOException {
        Path regular = Files.createFile(temporary.resolve("file.bin"));

        assertThrows(NoSuchFileException.class, () -> service.list(temporary.resolve("missing")));
        assertThrows(NotDirectoryException.class, () -> service.list(regular));
    }

    @Test
    void showsASymbolicLinkWithoutFollowingItsTarget() throws IOException {
        Path root = Files.createDirectory(temporary.resolve("root"));
        Path outside = Files.createDirectory(temporary.resolve("outside"));
        Files.write(outside.resolve("outside.bin"), new byte[43]);
        Path link = root.resolve("link");
        Path broken = root.resolve("broken");
        try {
            Files.createSymbolicLink(link, outside);
            Files.createSymbolicLink(broken, temporary.resolve("not-present"));
        } catch (UnsupportedOperationException | IOException | SecurityException error) {
            assumeTrue(false, "Символические ссылки недоступны в этой среде: " + error);
        }

        DirectoryListing listing = service.list(root);
        FileEntry entry = named(listing, "link");

        assertEquals(2, listing.entries().size());
        assertEquals(EntryType.SYMBOLIC_LINK, entry.type());
        assertFalse(entry.isDirectory());
        assertNull(entry.sizeBytes());
        assertEquals(link.toAbsolutePath(), entry.path());
        assertThrows(NotDirectoryException.class, () -> service.list(link));
        assertEquals(EntryType.SYMBOLIC_LINK, named(listing, "broken").type());
        assertNull(named(listing, "broken").sizeBytes());
        assertThrows(NotDirectoryException.class, () -> service.list(broken));
    }

    @Test
    void keepsLogicalSizesLargerThanTwoGiBWithoutAllocatingTheirContents() throws IOException {
        Path large = temporary.resolve("sparse.bin");
        long length = 3_221_225_472L;
        try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(length);
        }

        assertEquals(length, service.readEntry(large).sizeBytes());
        assertEquals(length, service.list(temporary).entries().getFirst().sizeBytes());
    }

    @Test
    void honorsCancellationBeforeReadingAndKeepsTheInterruptFlag() {
        assertFalse(Thread.currentThread().isInterrupted());
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> service.list(temporary));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private FileEntry named(DirectoryListing listing, String name) {
        return listing.entries().stream().filter(entry -> entry.name().equals(name))
                .findFirst().orElseThrow();
    }
}
