package ru.coursework.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import ru.coursework.catalog.model.AllocationReport;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.ScanResult;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.MAC)
class AllocatedSpaceNativeTest {
    @TempDir
    Path temporary;

    @Test
    void measuresRealBlocksForNormalSparseWeirdNamedAndHardLinkedFilesWithoutFollowingSymlinks()
            throws Exception {
        Path root = Files.createDirectory(temporary.resolve("root"));
        byte[] contents = new byte[4096];
        new Random(22).nextBytes(contents);
        Path normal = Files.write(root.resolve("normal.bin"), contents);
        Path alias = Files.createLink(root.resolve("hard-link.bin"), normal);
        Path empty = Files.createFile(root.resolve("empty.bin"));
        Path sparse = root.resolve("sparse-1GiB.bin");
        long sparseLength = 1L << 30;
        try (RandomAccessFile file = new RandomAccessFile(sparse.toFile(), "rw")) {
            file.setLength(sparseLength);
        }
        List<Path> weird = new ArrayList<>();
        for (String name : List.of("Юникод, \"кавычки\".bin", "строка\nперенос.bin", "--help")) {
            weird.add(Files.write(root.resolve(name), contents));
        }
        Path outside = Files.write(temporary.resolve("outside.bin"), contents);
        Path link = Files.createSymbolicLink(root.resolve("link.bin"), outside);
        Path cyclic = Files.createSymbolicLink(root.resolve("cycle"), root);
        ScanResult logical = new ScanService().scan(root, () -> false, progress -> { });

        AllocationReport report = new AllocatedSpaceService().measure(logical, () -> false,
                progress -> { });

        assertTrue(report.supported());
        assertFalse(report.cancelled());
        assertTrue(report.issues().isEmpty(), () -> report.issues().toString());
        assertEquals(sparseLength, logical.nodes().get(sparse).sizeBytes());
        assertEquals(4096L, logical.nodes().get(normal).sizeBytes());
        assertTrue(value(report, normal).bytes() > 0);
        assertEquals(value(report, normal).bytes(), value(report, alias).bytes(),
                "The declared policy measures each hard-linked name, without claiming reclaimable space");
        assertNotNull(value(report, empty).bytes(), "An actual zero-byte allocation is known");
        assertTrue(value(report, sparse).bytes() >= 0 && value(report, sparse).bytes() < 1024 * 1024,
                "Extending a sparse file must not allocate its 1 GiB logical length");
        assertFalse(report.nodes().containsKey(link));
        assertFalse(report.nodes().containsKey(cyclic));
        assertFalse(report.nodes().containsKey(outside));
        List<Path> regular = new ArrayList<>(List.of(normal, alias, empty, sparse));
        regular.addAll(weird);
        long expected = ownBytes(root);
        for (Path path : regular) {
            long actual = ownBytes(path);
            assertEquals(actual, value(report, path).bytes(), "Native stat blocks for " + path);
            expected += actual;
        }
        assertEquals(expected, value(report, root).bytes(), "Root includes its own directory blocks");
        assertTrue(value(report, root).complete());
    }

    private AllocationValue value(AllocationReport report, Path path) {
        AllocationValue value = report.nodes().get(path);
        assertNotNull(value, "No allocation value for " + path);
        assertTrue(value.complete(), "Incomplete allocation for " + path);
        return value;
    }

    private long ownBytes(Path path) throws Exception {
        Process process = new ProcessBuilder("/usr/bin/stat", "-f", "%b", path.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("Independent stat timed out");
        }
        assertEquals(0, process.exitValue());
        return Math.multiplyExact(Long.parseLong(new String(process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8).trim()), 512L);
    }
}
