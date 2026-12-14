package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.coursework.catalog.model.AllocationReport;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.FileEntry;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AllocatedSpaceServiceTest {
    @TempDir
    Path temporary;

    @Test
    void sumsDirectoryOwnBlocksAndNestedChildrenWithoutCountingLinksOrSpecialObjects() {
        ScanResult logical = fixture(true);
        Path nested = temporary.resolve("nested");
        Path file = temporary.resolve("ordinary.bin");
        Path zero = nested.resolve("zero.bin");
        AllocationReport report = measure(logical, Map.of(temporary, 512L, nested, 1024L,
                file, 4096L, zero, 0L), false, List.of());

        assertTrue(report.supported());
        assertFalse(report.cancelled());
        assertValue(report, temporary, 5632L, true);
        assertValue(report, nested, 1024L, true);
        assertValue(report, file, 4096L, true);
        assertValue(report, zero, 0L, true);
        assertFalse(report.nodes().containsKey(temporary.resolve("link")));
        assertFalse(report.nodes().containsKey(temporary.resolve("special")));
        assertEquals(17L, logical.rootNode().sizeBytes(), "Allocation must not replace logical length");
        assertTrue(logical.rootNode().complete());
    }

    @Test
    void keepsKnownLowerBoundsAndDistinguishesZeroFromUnknownAfterReadFailures() {
        ScanResult logical = fixture(true);
        Path file = temporary.resolve("ordinary.bin");
        Path nested = temporary.resolve("nested");
        Path zero = nested.resolve("zero.bin");
        ScanIssue issue = new ScanIssue(nested, "stat: read failed");
        AllocationReport report = measure(logical, Map.of(temporary, 512L, file, 4096L,
                zero, 0L), false, List.of(issue));

        assertValue(report, temporary, 4608L, false);
        assertValue(report, file, 4096L, true);
        assertValue(report, zero, 0L, true);
        assertFalse(report.nodes().get(nested).complete());
        assertEquals(List.of(issue), report.issues());
        assertTrue(logical.rootNode().complete(), "A physical read error leaves the logical snapshot complete");
        assertTrue(logical.issues().isEmpty());

        AllocationReport noValues = measure(logical, Map.of(), false, List.of(issue));
        assertValue(noValues, file, null, false);
        assertValue(noValues, zero, null, false);
        assertValue(noValues, temporary, null, false);
    }

    @Test
    void cancelledReadRetainsMeasuredFilesAndMarksUnmeasuredAncestorsPartial() {
        ScanResult logical = fixture(true);
        Path file = temporary.resolve("ordinary.bin");
        AllocationReport report = measure(logical, Map.of(temporary, 512L, file, 4096L),
                true, List.of());

        assertTrue(report.cancelled());
        assertValue(report, file, 4096L, true);
        assertValue(report, temporary, 4608L, false);
        assertValue(report, temporary.resolve("nested/zero.bin"), null, false);
        assertFalse(logical.cancelled());
    }

    @Test
    void cancellationAtFinalPollRetainsAllKnownValuesAndPerNodeCompleteness() {
        ScanResult logical = fixture(true);
        Path nested = temporary.resolve("nested");
        Path file = temporary.resolve("ordinary.bin");
        Path zero = nested.resolve("zero.bin");
        AtomicInteger polls = new AtomicInteger();
        AllocatedSpaceService service = new AllocatedSpaceService((nodes, token, progress) ->
                new AllocatedSpaceService.ReadResult(true, false,
                        Map.of(temporary, 512L, nested, 1024L, file, 4096L, zero, 0L),
                        List.of(), "fixture"));

        AllocationReport report = service.measure(logical,
                () -> polls.incrementAndGet() == 2, progress -> { });

        assertTrue(report.cancelled(), "Cancellation arriving during aggregation must be recorded");
        assertEquals(2, polls.get(), "The token is checked before and after aggregation");
        assertValue(report, temporary, 5632L, true);
        assertValue(report, nested, 1024L, true);
        assertValue(report, file, 4096L, true);
        assertValue(report, zero, 0L, true);
        assertFalse(logical.cancelled());
    }

    @Test
    void marksAnUnreadLogicalSubtreeIncompleteEvenWhenEveryVisibleObjectWasMeasured() {
        ScanResult logical = fixture(false);
        Path nested = temporary.resolve("nested");
        AllocationReport report = measure(logical, Map.of(temporary, 512L, nested, 1024L,
                temporary.resolve("ordinary.bin"), 4096L, nested.resolve("zero.bin"), 0L),
                false, List.of());

        assertValue(report, temporary, 5632L, false);
        assertValue(report, nested, 1024L, false);
        assertValue(report, nested.resolve("zero.bin"), 0L, true);
    }

    @Test
    void unsupportedProviderReturnsNoInventedAllocationValues() {
        ScanResult logical = fixture(true);
        AllocatedSpaceService service = new AllocatedSpaceService((nodes, cancelled, progress) ->
                new AllocatedSpaceService.ReadResult(false, false, Map.of(), List.of(), "Unavailable"));

        AllocationReport report = service.measure(logical, () -> false, progress -> { });

        assertFalse(report.supported());
        assertTrue(report.nodes().isEmpty());
        assertFalse(report.cancelled());
        assertEquals("Unavailable", report.note());
    }

    @Test
    void overflowingDirectorySumIsSaturatedAndExplicitlyIncomplete() {
        ScanResult logical = fixture(true);
        Path nested = temporary.resolve("nested");
        AllocationReport report = measure(logical, Map.of(temporary, 512L, nested, 0L,
                temporary.resolve("ordinary.bin"), Long.MAX_VALUE, nested.resolve("zero.bin"), 0L),
                false, List.of());

        assertValue(report, temporary, Long.MAX_VALUE, false);
        assertValue(report, temporary.resolve("ordinary.bin"), Long.MAX_VALUE, true);
        assertFalse(report.issues().isEmpty(), "An overflow needs an explanation in the result");
    }

    private AllocationReport measure(ScanResult logical, Map<Path, Long> own,
                                     boolean cancelled, List<ScanIssue> issues) {
        AllocatedSpaceService service = new AllocatedSpaceService((nodes, token, progress) -> {
            assertTrue(nodes.stream().allMatch(node -> node.entry().type() == EntryType.FILE
                    || node.entry().type() == EntryType.DIRECTORY));
            return new AllocatedSpaceService.ReadResult(true, cancelled, own, issues, "fixture");
        });
        return service.measure(logical, () -> false, progress -> { });
    }

    private ScanResult fixture(boolean complete) {
        temporary = temporary.toAbsolutePath().normalize();
        Path nested = temporary.resolve("nested");
        Path file = temporary.resolve("ordinary.bin");
        Path zero = nested.resolve("zero.bin");
        Path link = temporary.resolve("link");
        Path special = temporary.resolve("special");
        Map<Path, ScanNode> nodes = new LinkedHashMap<>();
        nodes.put(temporary, node(temporary, EntryType.DIRECTORY, 17L, complete,
                List.of(file, nested, link, special)));
        nodes.put(nested, node(nested, EntryType.DIRECTORY, 0L, complete, List.of(zero)));
        nodes.put(file, node(file, EntryType.FILE, 17L, true, List.of()));
        nodes.put(zero, node(zero, EntryType.FILE, 0L, true, List.of()));
        nodes.put(link, node(link, EntryType.SYMBOLIC_LINK, null, true, List.of()));
        nodes.put(special, node(special, EntryType.OTHER, null, true, List.of()));
        return new ScanResult(temporary, nodes, List.of(), false, 1);
    }

    private ScanNode node(Path path, EntryType type, Long bytes, boolean complete, List<Path> children) {
        FileEntry entry = new FileEntry(path, type, type == EntryType.FILE ? bytes : null,
                null, "test", null);
        return new ScanNode(entry, bytes, type == EntryType.FILE ? 1 : 0,
                type == EntryType.DIRECTORY ? 1 : 0, complete, children);
    }

    private void assertValue(AllocationReport report, Path path, Long bytes, boolean complete) {
        AllocationValue value = report.nodes().get(path);
        assertNotNull(value, "Allocation entry missing for " + path);
        assertEquals(bytes, value.bytes(), "Allocated bytes for " + path);
        assertEquals(complete, value.complete(), "Allocation completeness for " + path);
    }
}
