package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;
import ru.coursework.catalog.model.SearchQuery;
import ru.coursework.catalog.model.SearchResult;
import ru.coursework.catalog.model.SearchType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SearchServiceTest {
    @TempDir
    Path temporary;
    private final SearchService service = new SearchService();

    @Test
    void matchesRussianUnicodeAndLiteralSymbolsWithoutUsingParentPath() {
        ScanNode russian = node("Архив/КУРСОВАЯ-Версия22.java", EntryType.FILE);
        ScanNode unicode = node("Архив/Überblick-📁.txt", EntryType.FILE);
        ScanNode literal = node("Архив/x[a].*y", EntryType.FILE);
        ScanResult snapshot = snapshot(List.of(russian, unicode, literal));
        SearchQuery query = new SearchQuery(" \u2003кУрСоВаЯ\n", SearchType.ALL);

        assertEquals("кУрСоВаЯ", query.text());
        assertEquals(List.of(russian), find(snapshot, query).rows());
        assertEquals(List.of(unicode), find(snapshot, new SearchQuery("ÜBERBLICK-📁", SearchType.ALL)).rows());
        assertEquals(List.of(literal), find(snapshot, new SearchQuery("[a].*", SearchType.ALL)).rows());
        assertTrue(find(snapshot, new SearchQuery("Архив", SearchType.ALL)).rows().isEmpty(),
                "Only the entry name is searched, not its parent path");
    }

    @Test
    void usesRootLocaleEvenIfTheDefaultLocaleIsTurkish() {
        Locale previous = Locale.getDefault();
        ScanNode file = node("INDEX.java", EntryType.FILE);
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals(List.of(file), find(snapshot(List.of(file)),
                    new SearchQuery("index", SearchType.ALL)).rows());
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void excludesRootAndFiltersRegularFilesAndDirectoriesWithoutTransformingUnknownNodes() {
        Path root = temporary.resolve("match-root");
        ScanNode file = ReportFixtures.node(root.resolve("match-file"), EntryType.FILE, 7L, true);
        ScanNode directory = ReportFixtures.node(root.resolve("match-directory"), EntryType.DIRECTORY, null, true);
        ScanNode link = ReportFixtures.node(root.resolve("match-link"), EntryType.SYMBOLIC_LINK, null, true);
        ScanNode other = ReportFixtures.node(root.resolve("match-other"), EntryType.OTHER, null, true);
        ScanNode unavailable = ReportFixtures.node(root.resolve("match-unavailable"), EntryType.UNAVAILABLE, null, false);
        ScanResult snapshot = ReportFixtures.result(root,
                List.of(file, directory, link, other, unavailable), false, false, List.of());

        SearchResult all = find(snapshot, new SearchQuery("match", SearchType.ALL));

        assertEquals(5L, all.totalMatches());
        assertFalse(all.rows().contains(snapshot.rootNode()));
        assertEquals(List.of(file), find(snapshot, new SearchQuery("match", SearchType.FILES)).rows());
        assertEquals(List.of(directory), find(snapshot, new SearchQuery("match", SearchType.DIRECTORIES)).rows());
        assertTrue(all.rows().containsAll(List.of(file, directory, link, other, unavailable)));
        assertSame(unavailable, all.rows().stream()
                .filter(candidate -> candidate.entry().path().equals(unavailable.entry().path()))
                .findFirst().orElseThrow());
        assertNull(unavailable.sizeBytes());
        assertFalse(unavailable.complete());
    }

    @Test
    void keepsTheSameFirst500RelativePathsRegardlessOfInsertionOrder() {
        List<ScanNode> ascending = new ArrayList<>();
        for (int index = 0; index < 520; index++) {
            ascending.add(node(String.format(Locale.ROOT, "folder-%03d/match.txt", index), EntryType.FILE));
        }
        List<ScanNode> descending = new ArrayList<>(ascending);
        Collections.reverse(descending);
        SearchQuery query = new SearchQuery("match", SearchType.ALL);

        SearchResult forward = find(snapshot(ascending), query);
        SearchResult reverse = find(snapshot(descending), query);

        assertEquals(ascending.subList(0, 500), forward.rows());
        assertEquals(forward.rows(), reverse.rows());
        assertEquals(520L, forward.totalMatches());
        assertEquals(500, forward.limit());
        assertTrue(forward.truncated());
        assertTrue(forward.complete());
        assertThrows(UnsupportedOperationException.class, forward.rows()::clear);
    }

    @Test
    void returnsEmptyForABlankQueryAndRejectsNonpositiveLimits() {
        ScanResult snapshot = snapshot(List.of(node("anything", EntryType.FILE)));
        SearchQuery blank = new SearchQuery(" \t\n\u2003", SearchType.ALL);
        SearchResult result = find(snapshot, blank);

        assertTrue(result.rows().isEmpty());
        assertEquals(0L, result.totalMatches());
        assertFalse(result.truncated());
        assertTrue(result.complete());
        assertThrows(IllegalArgumentException.class, () -> service.find(snapshot, blank, 0, () -> false));
        assertThrows(IllegalArgumentException.class, () -> service.find(snapshot, blank, -1, () -> false));
    }

    @Test
    void searchesOnlySnapshotDataEvenWhenSourcePathsDoNotExist() {
        Path absentRoot = temporary.resolve("source-never-created");
        ScanNode found = ReportFixtures.node(absentRoot.resolve("found.bin"), EntryType.FILE, null, false);
        ScanResult snapshot = ReportFixtures.result(absentRoot, List.of(found), false, true, List.of());

        SearchResult result = find(snapshot, new SearchQuery("found", SearchType.ALL));

        assertFalse(Files.exists(absentRoot));
        assertEquals(List.of(found), result.rows());
        assertSame(found, result.rows().getFirst());
        assertNull(result.rows().getFirst().sizeBytes());
        assertFalse(result.rows().getFirst().complete());
        assertTrue(result.complete(), "The supplied snapshot was searched fully; its FS scan was partial");
        assertTrue(snapshot.cancelled());
    }

    @Test
    void cancellationKeepsKnownMatchesAndMarksTheMatchCountIncomplete() {
        List<ScanNode> nodes = new ArrayList<>();
        for (int index = 0; index < 100; index++) nodes.add(node("match-" + index, EntryType.FILE));
        AtomicInteger polls = new AtomicInteger();
        SearchResult result = service.find(snapshot(nodes), new SearchQuery("match", SearchType.ALL),
                50, () -> polls.incrementAndGet() > 10);

        assertTrue(result.cancelled());
        assertFalse(result.complete());
        assertTrue(result.totalMatches() > 0);
        assertTrue(result.totalMatches() < 100);
        assertEquals(Math.min(50L, result.totalMatches()), result.rows().size());
        assertEquals(result.totalMatches() > result.rows().size(), result.truncated());
    }

    @Test
    void observesPreRequestedCancellationAndPreservesTheInterruptFlag() {
        ScanResult snapshot = snapshot(List.of(node("match", EntryType.FILE)));
        SearchQuery query = new SearchQuery("match", SearchType.ALL);
        SearchResult preCancelled = service.find(snapshot, query, 500, () -> true);

        assertTrue(preCancelled.cancelled());
        assertFalse(preCancelled.complete());
        assertTrue(preCancelled.rows().isEmpty());
        assertEquals(0L, preCancelled.totalMatches());
        try {
            Thread.currentThread().interrupt();
            SearchResult interrupted = service.find(snapshot, query, 500, () -> false);
            assertTrue(interrupted.cancelled());
            assertTrue(interrupted.rows().isEmpty());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private ScanNode node(String relative, EntryType type) {
        return ReportFixtures.node(temporary.resolve(relative), type, type == EntryType.FILE ? 7L : null, true);
    }

    private ScanResult snapshot(List<ScanNode> nodes) {
        return ReportFixtures.result(temporary, nodes, true, false, List.of());
    }

    private SearchResult find(ScanResult snapshot, SearchQuery query) {
        return service.find(snapshot, query, 500, () -> false);
    }
}
