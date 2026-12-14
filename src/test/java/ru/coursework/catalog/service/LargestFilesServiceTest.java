package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LargestFilesServiceTest {
    @TempDir
    Path temporary;
    private final LargestFilesService service = new LargestFilesService();

    @Test
    void boundsTheResultAndOrdersLargeLongSizesWithDeterministicTies() {
        List<ScanNode> nodes = new ArrayList<>();
        for (int index = 20; index >= 0; index--) {
            nodes.add(ReportFixtures.node(temporary.resolve("f-" + index), EntryType.FILE,
                    3_221_225_472L + index, true));
        }
        nodes.add(ReportFixtures.node(temporary.resolve("z-tie"), EntryType.FILE, Long.MAX_VALUE, true));
        nodes.add(ReportFixtures.node(temporary.resolve("a-tie"), EntryType.FILE, Long.MAX_VALUE, true));
        ScanResult result = ReportFixtures.result(temporary, nodes, true, false, List.of());

        List<ScanNode> largest = service.find(result, 10);

        assertEquals(10, largest.size());
        assertEquals(List.of("a-tie", "z-tie", "f-20", "f-19", "f-18", "f-17", "f-16", "f-15", "f-14", "f-13"),
                largest.stream().map(node -> node.entry().name()).toList());
        assertEquals(Long.MAX_VALUE, largest.getFirst().sizeBytes());
        assertThrows(UnsupportedOperationException.class, largest::clear);
    }

    @Test
    void excludesDirectoriesLinksUnknownSizesAndUnavailableObjects() {
        ScanNode file = ReportFixtures.node(temporary.resolve("file"), EntryType.FILE, 0L, true);
        ScanResult result = ReportFixtures.result(temporary, List.of(
                ReportFixtures.node(temporary.resolve("folder"), EntryType.DIRECTORY, 99999L, true),
                ReportFixtures.node(temporary.resolve("link"), EntryType.SYMBOLIC_LINK, null, true),
                ReportFixtures.node(temporary.resolve("unknown"), EntryType.FILE, null, false),
                ReportFixtures.node(temporary.resolve("failed"), EntryType.UNAVAILABLE, null, false), file),
                false, false, List.of());

        assertEquals(List.of(file), service.find(result, 10));
        assertTrue(service.find(result, 0).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.find(result, -1));
    }

    @Test
    void usesOnlyTheFoundPartOfACancelledSnapshotWithoutReadingSourcePaths() {
        Path absentRoot = temporary.resolve("source-does-not-exist");
        ScanNode file = ReportFixtures.node(absentRoot.resolve("found.bin"), EntryType.FILE, 17L, true);
        ScanResult result = ReportFixtures.result(absentRoot, List.of(file), false, true, List.of());

        assertEquals(List.of(file), service.find(result, 10));
        assertTrue(result.cancelled());
        assertFalse(result.rootNode().complete());
    }
}
