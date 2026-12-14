package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MacAllocatedSpaceReaderTest {
    @TempDir
    Path temporary;

    @Test
    void parsesOctalModeAndConvertsStatBlocksUsing512Bytes() {
        MacAllocatedSpaceReader.Metadata metadata = MacAllocatedSpaceReader.parseLine("100644 17 8");

        assertEquals(Integer.parseInt("100644", 8), metadata.mode());
        assertEquals(17L, metadata.logicalBytes());
        assertEquals(4096L, metadata.allocatedBytes());
        assertEquals(0L, MacAllocatedSpaceReader.parseLine("40755 64 0").allocatedBytes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "100644 17", "100644 17 8 extra", "100644 -1 0",
            "100644 17 -1", "100648 17 8", "100644 17 abc", "100644 17 18014398509481984",
            "100644 9223372036854775808 0", "99999999999999999 17 8"})
    void rejectsMalformedNegativeAndOverflowingMetadata(String line) {
        assertThrows(IllegalArgumentException.class, () -> MacAllocatedSpaceReader.parseLine(line));
    }

    @Test
    void unsupportedPlatformAndPreRequestedCancellationNeverStartACommand() {
        AtomicInteger calls = new AtomicInteger();
        MacAllocatedSpaceReader.CommandRunner unexpected = (paths, cancelled) -> {
            calls.incrementAndGet();
            throw new AssertionError("Native command must not be started");
        };
        ScanNode file = file("normal.bin", 17);

        AllocatedSpaceService.ReadResult unsupported = new MacAllocatedSpaceReader(false, unexpected)
                .read(List.of(file), () -> false, progress -> { });
        AllocatedSpaceService.ReadResult cancelled = new MacAllocatedSpaceReader(true, unexpected)
                .read(List.of(file), () -> true, progress -> { });

        assertFalse(unsupported.supported());
        assertTrue(unsupported.ownBytes().isEmpty());
        assertTrue(cancelled.cancelled());
        assertTrue(cancelled.ownBytes().isEmpty());
        assertEquals(0, calls.get());
    }

    @Test
    void separatesARejectedBatchToKeepSuccessfulSiblingsWithoutMisassigningPartialOutput() {
        ScanNode first = file("a.bin", 17);
        ScanNode missing = file("b-missing.bin", 31);
        ScanNode last = file("c.bin", 73);
        List<List<Path>> commands = new ArrayList<>();
        MacAllocatedSpaceReader reader = new MacAllocatedSpaceReader(true, (paths, cancelled) -> {
            commands.add(List.copyOf(paths));
            if (paths.size() != 1) return command(1, "100644 73 100\n");
            if (paths.getFirst().equals(missing.entry().path())) return command(1, "");
            long bytes = paths.getFirst().equals(first.entry().path()) ? 17 : 73;
            return command(0, "100644 " + bytes + " 8\n");
        });

        AllocatedSpaceService.ReadResult result = reader.read(List.of(first, missing, last),
                () -> false, progress -> { });

        assertEquals(4096L, result.ownBytes().get(first.entry().path()));
        assertEquals(4096L, result.ownBytes().get(last.entry().path()));
        assertFalse(result.ownBytes().containsKey(missing.entry().path()));
        assertTrue(result.issues().stream().anyMatch(issue -> issue.path().equals(missing.entry().path())));
        assertTrue(commands.size() > 1);
    }

    @Test
    void rejectsChangedFileTypeAndLogicalLengthRatherThanReportingTheirBlocks() {
        ScanNode typeChanged = file("changed-type.bin", 17);
        ScanNode sizeChanged = file("changed-size.bin", 31);
        MacAllocatedSpaceReader reader = new MacAllocatedSpaceReader(true, (paths, cancelled) ->
                command(0, "120777 17 8\n100644 32 8\n"));

        AllocatedSpaceService.ReadResult result = reader.read(List.of(typeChanged, sizeChanged),
                () -> false, progress -> { });

        assertTrue(result.ownBytes().isEmpty());
        assertEquals(2, result.issues().size());
    }

    @Test
    void systemicRunnerFailureStopsInsteadOfLaunchingOneCommandPerFile() {
        AtomicInteger calls = new AtomicInteger();
        List<ScanNode> files = new ArrayList<>();
        for (int index = 0; index < 130; index++) files.add(file("f-" + index, index));
        MacAllocatedSpaceReader reader = new MacAllocatedSpaceReader(true, (paths, cancelled) -> {
            calls.incrementAndGet();
            return new MacAllocatedSpaceReader.CommandResult(-1, "", false, "stat timeout");
        });

        AllocatedSpaceService.ReadResult result = reader.read(files, () -> false, progress -> { });

        assertEquals(1, calls.get());
        assertTrue(result.ownBytes().isEmpty());
        assertFalse(result.issues().isEmpty());
        assertFalse(result.cancelled(), "A timeout must be reported as a failure, not user cancellation");
    }

    @Test
    void nativeCancellationRetainsCompletedEarlierBatchesAndDoesNotLaunchLaterOnes() {
        AtomicInteger calls = new AtomicInteger();
        List<ScanNode> files = new ArrayList<>();
        for (int index = 0; index < 130; index++) files.add(file("f-" + index, 17));
        MacAllocatedSpaceReader reader = new MacAllocatedSpaceReader(true, (paths, cancelled) -> {
            if (calls.incrementAndGet() == 2) {
                return new MacAllocatedSpaceReader.CommandResult(-1, "", true, null);
            }
            return command(0, "100644 17 8\n".repeat(paths.size()));
        });

        AllocatedSpaceService.ReadResult result = reader.read(files, () -> false, progress -> { });

        assertTrue(result.cancelled());
        assertEquals(2, calls.get());
        assertEquals(64, result.ownBytes().size());
        assertEquals(4096L, result.ownBytes().get(files.getFirst().entry().path()));
        assertFalse(result.ownBytes().containsKey(files.get(64).entry().path()));
        assertTrue(result.issues().isEmpty());
    }

    @Test
    void pathsWithUnicodeQuotesNewlinesAndLeadingMinusRemainSeparateAbsoluteArguments() {
        List<ScanNode> files = List.of(file("Юникод, \"кавычки\".bin", 1),
                file("строка\nперенос.bin", 2), file("--help", 3));
        MacAllocatedSpaceReader reader = new MacAllocatedSpaceReader(true, (paths, cancelled) -> {
            assertEquals(files.stream().map(node -> node.entry().path()).toList(), paths);
            assertTrue(paths.stream().allMatch(Path::isAbsolute));
            return command(0, "100644 1 0\n100644 2 8\n100644 3 8\n");
        });

        AllocatedSpaceService.ReadResult result = reader.read(files, () -> false, progress -> { });

        assertEquals(3, result.ownBytes().size());
        assertEquals(0L, result.ownBytes().get(files.getFirst().entry().path()));
        assertTrue(result.issues().isEmpty());
    }

    private ScanNode file(String name, long bytes) {
        return ReportFixtures.node(temporary.resolve(name), EntryType.FILE, bytes, true);
    }

    private MacAllocatedSpaceReader.CommandResult command(int exitCode, String output) {
        return new MacAllocatedSpaceReader.CommandResult(exitCode, output, false, null);
    }
}
