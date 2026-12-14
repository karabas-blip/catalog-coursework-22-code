package ru.coursework.catalog.service;

import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

/** Выбирает крупнейшие обычные файлы из готового снимка без повторного обхода. */
public final class LargestFilesService {
    /** Создаёт сервис выбора крупнейших найденных файлов. */
    public LargestFilesService() {
    }

    /**
     * Возвращает не более {@code limit} файлов по убыванию известного размера.
     * При равных размерах используется относительный путь. В частичном снимке
     * список относится только к найденной части дерева. Папки, ссылки и объекты
     * с неизвестным размером не включаются.
     *
     * @param result готовый полный либо частичный снимок
     * @param limit максимальное число строк, не меньше нуля
     * @return неизменяемый отсортированный список
     */
    public List<ScanNode> find(ScanResult result, int limit) {
        Objects.requireNonNull(result, "result");
        if (limit < 0) throw new IllegalArgumentException("Лимит не может быть отрицательным");
        if (limit == 0) return List.of();
        Comparator<ScanNode> order = Comparator
                .comparing(ScanNode::sizeBytes, Comparator.reverseOrder())
                .thenComparing(node -> result.root().relativize(node.entry().path()).toString());
        PriorityQueue<ScanNode> selected = new PriorityQueue<>(Math.min(limit, 64), order.reversed());
        for (ScanNode node : result.nodes().values()) {
            if (node.entry().type() != EntryType.FILE || node.sizeBytes() == null) continue;
            if (selected.size() < limit) selected.add(node);
            else if (order.compare(node, selected.peek()) < 0) {
                selected.remove();
                selected.add(node);
            }
        }
        return selected.stream().sorted(order).toList();
    }
}
