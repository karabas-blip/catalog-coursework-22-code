package ru.coursework.catalog.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.coursework.catalog.model.AllocationReport;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.FileEntry;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AllocationPresentationTest {
    @TempDir
    Path temporary;

    @Test
    void physicalPartialPrefixDoesNotChangeTheCompleteLogicalSize() {
        ScanResult result = logical().withAllocation(new AllocationReport(true, false,
                Map.of(temporary, new AllocationValue(4096L, false)), List.of(), 1, "per-name blocks"));

        assertFalse(ScanPresentation.size(result.rootNode()).contains("≥"));
        assertTrue(ScanPresentation.allocatedSize(result, temporary).startsWith("≥ "));
        String details = ScanPresentation.details(result, result.rootNode());
        assertTrue(details.contains("Логический размер"));
        assertTrue(details.contains("Выделено по блокам ОС"));
        assertTrue(details.contains("подсчитано частично"));
        assertTrue(details.contains("per-name blocks"));
    }

    @Test
    void knownZeroIsRenderedAsANumberWhileUnknownAndUnsupportedAreDashes() {
        ScanResult logical = logical();
        ScanResult zero = logical.withAllocation(new AllocationReport(true, false,
                Map.of(temporary, new AllocationValue(0L, true)), List.of(), 0, "blocks"));
        ScanResult unknown = logical.withAllocation(new AllocationReport(true, false,
                Map.of(temporary, new AllocationValue(null, false)), List.of(), 0, "read failure"));

        assertNotEquals("—", ScanPresentation.allocatedSize(zero, temporary));
        assertTrue(ScanPresentation.allocatedSize(zero, temporary).contains("0"));
        assertFalse(ScanPresentation.allocatedSize(zero, temporary).contains("≥"));
        assertEquals("—", ScanPresentation.allocatedSize(unknown, temporary));
        assertEquals("—", ScanPresentation.allocatedSize(logical, temporary));
    }

    private ScanResult logical() {
        FileEntry entry = new FileEntry(temporary, EntryType.DIRECTORY, null, null, "test", null);
        ScanNode root = new ScanNode(entry, 1L << 30, 1, 0, true, List.of());
        return new ScanResult(temporary, Map.of(temporary, root), List.of(), false, 1);
    }
}
