package ru.coursework.catalog.service;

import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.FileEntry;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ReportFixtures {
    private ReportFixtures() {
    }

    static ScanNode node(Path path, EntryType type, Long bytes, boolean complete) {
        FileEntry entry = new FileEntry(path, type, type == EntryType.FILE ? bytes : null,
                FileTime.from(Instant.parse("2026-11-16T10:15:30Z")), "student", null);
        return new ScanNode(entry, bytes, type == EntryType.FILE ? 1 : 0, 0, complete, List.of());
    }

    static ScanResult result(Path path, List<ScanNode> children, boolean complete,
                             boolean cancelled, List<ScanIssue> issues) {
        Path root = path.toAbsolutePath().normalize();
        Map<Path, ScanNode> nodes = new LinkedHashMap<>();
        long total = 0;
        boolean overflow = false;
        for (ScanNode child : children) {
            if (child.sizeBytes() == null) continue;
            if (total > Long.MAX_VALUE - child.sizeBytes()) {
                total = Long.MAX_VALUE;
                overflow = true;
            } else total += child.sizeBytes();
        }
        long files = children.stream().mapToLong(ScanNode::fileCount).sum();
        long directories = children.stream().filter(node -> node.entry().isDirectory()).count();
        FileEntry entry = new FileEntry(root, EntryType.DIRECTORY, null, null, "student", null);
        ScanNode rootNode = new ScanNode(entry, total, files, directories, complete && !overflow,
                children.stream().map(node -> node.entry().path()).toList());
        nodes.put(root, rootNode);
        children.forEach(node -> nodes.put(node.entry().path(), node));
        return new ScanResult(root, nodes, issues, cancelled, 1234);
    }
}
