package ru.coursework.catalog.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AllocationSnapshotTest {
    @TempDir
    Path temporary;

    @Test
    void addingCancelledAllocationPreservesLogicalCompletenessAndMergesIssuesInOrder() {
        ScanIssue logicalIssue = new ScanIssue(temporary, "Owner unavailable");
        ScanIssue physicalIssue = new ScanIssue(temporary, "stat failed");
        ScanResult logical = logical(false, 17, List.of(logicalIssue));
        AllocationReport physical = new AllocationReport(true, true,
                Map.of(temporary, new AllocationValue(512L, false)), List.of(physicalIssue), 23, "blocks");

        ScanResult result = logical.withAllocation(physical);

        assertTrue(result.cancelled());
        assertTrue(result.rootNode().complete());
        assertEquals(17L, result.rootNode().sizeBytes());
        assertEquals(40, result.elapsedMillis());
        assertEquals(List.of(logicalIssue), result.issues());
        assertEquals(List.of(logicalIssue, physicalIssue), result.allIssues());
        assertSame(physical, result.allocation());
        assertFalse(logical.cancelled());
        assertFalse(logical.allocation().supported());
        assertTrue(logical.allocation().nodes().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> result.allIssues().add(logicalIssue));
    }

    @Test
    void joiningDurationSaturatesAndNeverClearsEarlierLogicalCancellation() {
        ScanResult logical = logical(true, Long.MAX_VALUE - 2, List.of());
        AllocationReport physical = new AllocationReport(true, false, Map.of(), List.of(), 10, "blocks");

        ScanResult result = logical.withAllocation(physical);

        assertEquals(Long.MAX_VALUE, result.elapsedMillis());
        assertTrue(result.cancelled());
    }

    @Test
    void allocationSnapshotCopiesInputsAndRejectsImpossibleValues() {
        Map<Path, AllocationValue> values = new LinkedHashMap<>();
        values.put(temporary.resolve("nested/../file"), new AllocationValue(0L, true));
        List<ScanIssue> issues = new ArrayList<>();
        issues.add(new ScanIssue(temporary, "example"));
        AllocationReport report = new AllocationReport(true, false, values, issues, 0, "blocks");
        values.clear();
        issues.clear();

        assertEquals(new AllocationValue(0L, true), report.nodes().get(temporary.resolve("file")));
        assertEquals(1, report.issues().size());
        assertThrows(UnsupportedOperationException.class, () -> report.nodes().clear());
        assertThrows(UnsupportedOperationException.class, () -> report.issues().clear());
        assertThrows(IllegalArgumentException.class, () -> new AllocationValue(-1L, false));
        assertThrows(IllegalArgumentException.class, () -> new AllocationValue(null, true));
        assertThrows(IllegalArgumentException.class,
                () -> new AllocationReport(true, false, Map.of(), List.of(), -1, "blocks"));
    }

    private ScanResult logical(boolean cancelled, long elapsed, List<ScanIssue> issues) {
        FileEntry entry = new FileEntry(temporary, EntryType.DIRECTORY, null, null, "test", null);
        ScanNode root = new ScanNode(entry, 17L, 1, 0, true, List.of());
        return new ScanResult(temporary, Map.of(temporary, root), issues, cancelled, elapsed);
    }
}
