package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.coursework.catalog.model.AllocationReport;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.FileEntry;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CsvExportServiceTest {
    @TempDir
    Path temporary;
    private final CsvExportService service = new CsvExportService();

    @Test
    void writesUtf8BomAndRoundTripsQuotedUnicodeCommaAndMultilineValues() throws IOException {
        Path root = temporary.resolve("source-never-created");
        String name = "Отчёт, \"черновик\"\r\nстрока.txt";
        FileEntry entry = new FileEntry(root.resolve(name), EntryType.FILE, 17L,
                java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-11-16T10:15:30Z")),
                "пользователь, \"один\"", "Свойство\r\nнеполное");
        ScanNode file = new ScanNode(entry, 17L, 1, 0, true, List.of());
        ScanResult result = ReportFixtures.result(root, List.of(file), true, false,
                List.of(new ScanIssue(entry.path(), "Ошибка, с \"кавычками\"\r\nи переносом")));
        Path target = temporary.resolve("result.csv");

        service.export(result, target);

        byte[] bytes = Files.readAllBytes(target);
        assertArrayEquals(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, java.util.Arrays.copyOf(bytes, 3));
        List<List<String>> rows = csv(target);
        assertEquals(3, rows.size());
        assertTrue(rows.stream().allMatch(row -> row.size() == 22));
        assertEquals("Логический размер, байт", rows.getFirst().get(4));
        assertEquals(List.of("Выделено по блокам ОС, байт", "Выделенный объём подсчитан полностью",
                "Измерение блоков поддерживается", "Измерение блоков остановлено",
                "Пояснение выделенного объёма"), rows.getFirst().subList(17, 22));
        assertEquals(".", rows.get(1).get(1));
        List<String> values = rows.get(2);
        assertEquals(name, values.get(1));
        assertEquals(name, values.get(2));
        assertEquals("17", values.get(4));
        assertEquals("2026-11-16T10:15:30Z", values.get(12));
        assertEquals("пользователь, \"один\"", values.get(13));
        assertEquals("Свойство\r\nнеполное", values.get(14));
        assertEquals("Ошибка, с \"кавычками\"\r\nи переносом", values.get(15));
        assertEquals(List.of("", "Нет", "Нет", "Нет"), values.subList(17, 21));
        assertTrue(values.get(21).contains("включая блоки папок"));
        assertFalse(Files.exists(root), "Export must not scan or create the source paths");
    }

    @Test
    void exportsAllocationWithoutChangingLogicalCompletenessAndMergesBothPhaseIssues() throws IOException {
        Path root = temporary.resolve("source");
        ScanNode allocatedZero = ReportFixtures.node(root.resolve("zero"), EntryType.FILE, 17L, true);
        ScanNode unknown = ReportFixtures.node(root.resolve("unknown"), EntryType.FILE, 9L, true);
        ScanIssue logicalIssue = new ScanIssue(unknown.entry().path(), "Неизвестный владелец");
        ScanIssue blockIssue = new ScanIssue(unknown.entry().path(), "Блоки не прочитаны");
        ScanResult result = ReportFixtures.result(root, List.of(allocatedZero, unknown), true, false,
                List.of(logicalIssue)).withAllocation(new AllocationReport(true, true,
                Map.of(root, new AllocationValue(4096L, false),
                        allocatedZero.entry().path(), new AllocationValue(0L, true),
                        unknown.entry().path(), new AllocationValue(null, false)),
                List.of(blockIssue), 55, "Измерение остановлено"));
        Path target = temporary.resolve("allocated.csv");

        service.export(result, target);

        List<List<String>> rows = csv(target);
        for (List<String> row : rows.subList(1, rows.size())) {
            assertEquals("Да", row.get(8), "Overall cancellation includes the block phase");
            assertEquals("Да", row.get(9), "Block cancellation does not change logical root completeness");
            assertEquals("2", row.get(10));
            assertEquals("1289", row.get(11));
            assertEquals("Да", row.get(19));
            assertEquals("Да", row.get(20));
            assertTrue(row.get(21).contains("Измерение остановлено"));
            assertTrue(row.get(21).contains("не прогноз освобождаемого места"));
        }
        assertEquals("4096", rows.get(1).get(17));
        assertEquals("Нет", rows.get(1).get(18));
        List<String> unknownRow = rows.get(2);
        assertEquals("9", unknownRow.get(4));
        assertEquals("Да", unknownRow.get(7));
        assertEquals("Неизвестный владелец | Блоки не прочитаны", unknownRow.get(15));
        assertEquals("", unknownRow.get(17));
        assertEquals("Нет", unknownRow.get(18));
        List<String> zeroRow = rows.get(3);
        assertEquals("17", zeroRow.get(4));
        assertEquals("0", zeroRow.get(17));
        assertEquals("Да", zeroRow.get(18), "A finished node remains complete after cancellation elsewhere");
        assertEquals(List.of(logicalIssue), result.issues(), "The original logical issues stay separate");
    }

    @Test
    void exportsUnsupportedBlockMeasurementAsUnknownWithItsExplanation() throws IOException {
        Path root = temporary.resolve("source");
        ScanResult result = ReportFixtures.result(root, List.of(), true, false, List.of())
                .withAllocation(new AllocationReport(false, false, Map.of(), List.of(), 0,
                        "Эта ОС не поддерживается"));
        Path target = temporary.resolve("unsupported.csv");

        service.export(result, target);

        List<String> row = csv(target).get(1);
        assertEquals("0", row.get(4));
        assertEquals(List.of("", "Нет", "Нет", "Нет"), row.subList(17, 21));
        assertTrue(row.get(21).contains("Эта ОС не поддерживается"));
    }

    @Test
    void preservesUnknownVersusZeroAndRepeatsPartialSnapshotFlagsInEveryRow() throws IOException {
        Path root = temporary.resolve("source");
        ScanNode unknown = ReportFixtures.node(root.resolve("unknown"), EntryType.UNAVAILABLE, null, false);
        ScanNode zero = ReportFixtures.node(root.resolve("zero"), EntryType.FILE, 0L, true);
        ScanResult result = ReportFixtures.result(root, List.of(zero, unknown), false, true,
                List.of(new ScanIssue(unknown.entry().path(), "Нет доступа")));
        Path target = temporary.resolve("partial.csv");

        service.export(result, target);

        List<List<String>> rows = csv(target);
        assertEquals(List.of(".", "unknown", "zero"), rows.subList(1, rows.size()).stream().map(row -> row.get(1)).toList());
        for (List<String> row : rows.subList(1, rows.size())) {
            assertEquals("Да", row.get(8));
            assertEquals("Нет", row.get(9));
            assertEquals("1", row.get(10));
            assertEquals("1234", row.get(11));
        }
        assertEquals("", rows.get(2).get(4));
        assertEquals("Нет", rows.get(2).get(7));
        assertEquals("0", rows.get(3).get(4));
        assertEquals("Да", rows.get(3).get(7));
    }

    @ParameterizedTest
    @ValueSource(strings = {"=1+2", "+SUM(A1)", "-2", "@cmd", "\tname", "\rname", "\nname", "  =1", "  @cmd", "＝1+2", " \tname"})
    void prefixesPotentialFormulaStringsAsText(String name) throws IOException {
        Path root = temporary.resolve("source");
        ScanNode file = ReportFixtures.node(root.resolve(name), EntryType.FILE, 17L, true);
        Path target = temporary.resolve("formula.csv");

        service.export(ReportFixtures.result(root, List.of(file), true, false, List.of()), target);

        List<String> row = csv(target).get(2);
        assertEquals("'" + name, row.get(1));
        assertEquals("'" + name, row.get(2));
        assertEquals("17", row.get(4), "The known numeric size is not changed to a text-prefixed value");
    }

    @Test
    void replacesAnExistingReportOnlyWithTheCompleteNewCsvAndRemovesTemporaryFiles() throws IOException {
        Path root = temporary.resolve("source");
        ScanResult result = ReportFixtures.result(root,
                List.of(ReportFixtures.node(root.resolve("f.bin"), EntryType.FILE, 7L, true)), true, false, List.of());
        Path target = Files.writeString(temporary.resolve("report.csv"), "old report");

        service.export(result, target);

        assertEquals(3, csv(target).size());
        try (var paths = Files.list(temporary)) {
            assertEquals(List.of(target), paths.toList());
        }
    }

    @Test
    void rejectsInvalidAndSymbolicDestinationsWithoutChangingTheLinkedFile() throws IOException {
        ScanResult result = ReportFixtures.result(temporary.resolve("source"), List.of(), true, false, List.of());
        assertThrows(IOException.class, () -> service.export(result, temporary.resolve("missing/report.csv")));
        assertThrows(IOException.class, () -> service.export(result, temporary));
        Path original = Files.writeString(temporary.resolve("original.csv"), "unchanged");
        Path link = temporary.resolve("link.csv");
        try {
            Files.createSymbolicLink(link, original);
        } catch (UnsupportedOperationException | IOException error) {
            assumeTrue(false, "Symbolic links unavailable: " + error);
        }

        assertThrows(IOException.class, () -> service.export(result, link));
        assertEquals("unchanged", Files.readString(original));
        assertTrue(Files.isSymbolicLink(link));
    }

    @Test
    void interruptedExportPreservesTheExistingFileAndTheInterruptFlag() throws IOException {
        ScanResult result = ReportFixtures.result(temporary.resolve("source"), List.of(), true, false, List.of());
        Path target = Files.writeString(temporary.resolve("report.csv"), "unchanged");
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> service.export(result, target));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals("unchanged", Files.readString(target));
        try (var paths = Files.list(temporary)) {
            assertEquals(List.of(target), paths.toList());
        }
    }

    @Test
    void failedWriteInAnUnreadableDestinationPreservesTheExistingReport() throws IOException {
        assumeTrue(Files.getFileStore(temporary).supportsFileAttributeView("posix"));
        Path directory = Files.createDirectory(temporary.resolve("destination"));
        Path target = Files.writeString(directory.resolve("report.csv"), "unchanged");
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory);
        ScanResult result = ReportFixtures.result(temporary.resolve("source"), List.of(), true, false, List.of());
        try {
            Files.setPosixFilePermissions(directory, Set.of());
            assumeTrue(denied(directory), "Process can read directory despite its permissions");
            assertThrows(IOException.class, () -> service.export(result, target));
        } finally {
            Files.setPosixFilePermissions(directory, permissions);
        }
        assertEquals("unchanged", Files.readString(target));
        try (var paths = Files.list(directory)) {
            assertEquals(List.of(target), paths.toList());
        }
    }

    private boolean denied(Path directory) throws IOException {
        try (DirectoryStream<Path> ignored = Files.newDirectoryStream(directory)) {
            return false;
        } catch (AccessDeniedException expected) {
            return true;
        }
    }

    /** Independent RFC-style parser validates record boundaries as well as cell values. */
    private List<List<String>> csv(Path path) throws IOException {
        String input = Files.readString(path, StandardCharsets.UTF_8);
        assertTrue(input.startsWith("\uFEFF"));
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean quoted = false;
        for (int index = 1; index < input.length(); index++) {
            char current = input.charAt(index);
            if (current == '"') {
                if (quoted && index + 1 < input.length() && input.charAt(index + 1) == '"') {
                    value.append('"');
                    index++;
                } else quoted = !quoted;
            } else if (!quoted && current == ',') {
                row.add(value.toString());
                value.setLength(0);
            } else if (!quoted && current == '\r') {
                assertEquals('\n', input.charAt(++index), "Record must end with CRLF");
                row.add(value.toString());
                rows.add(List.copyOf(row));
                row.clear();
                value.setLength(0);
            } else {
                assertTrue(quoted || current != '\n', "Bare LF outside quoted data");
                value.append(current);
            }
        }
        assertFalse(quoted, "All quoted values close");
        assertTrue(row.isEmpty() && value.isEmpty(), "Final record ends with CRLF");
        return rows;
    }
}
