package ru.coursework.catalog.model;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Неизменяемый снимок законченного или отменённого анализа.
 *
 * @param root выбранный корень
 * @param nodes узлы только внутри выбранного корня
 * @param issues сообщения логического обхода о недоступных объектах и свойствах
 * @param cancelled остановлен ли логический обход либо измерение блоков по запросу отмены
 * @param elapsedMillis общая длительность в миллисекундах
 * @param allocation независимый результат измерения выделенных блоков ОС
 */
public record ScanResult(Path root, Map<Path, ScanNode> nodes, List<ScanIssue> issues,
                         boolean cancelled, long elapsedMillis, AllocationReport allocation) {
    /**
     * Делает независимые неизменяемые копии результата и проверяет наличие корня.
     *
     * @param root выбранный корень
     * @param nodes узлы снимка
     * @param issues сообщения об ошибках
     * @param cancelled признак отмены
     * @param elapsedMillis длительность анализа
     * @param allocation результат измерения выделенных блоков ОС
     */
    public ScanResult {
        root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        nodes = Collections.unmodifiableMap(new LinkedHashMap<>(nodes));
        issues = List.copyOf(issues);
        allocation = Objects.requireNonNull(allocation, "allocation");
        if (!nodes.containsKey(root)) {
            throw new IllegalArgumentException("Результат должен содержать выбранный корень");
        }
        if (elapsedMillis < 0) throw new IllegalArgumentException("Длительность не может быть отрицательной");
    }

    /**
     * Создаёт снимок логического обхода до измерения выделенных блоков ОС.
     *
     * @param root выбранный корень
     * @param nodes узлы снимка
     * @param issues сообщения логического обхода
     * @param cancelled признак остановки логического обхода
     * @param elapsedMillis длительность логического обхода
     */
    public ScanResult(Path root, Map<Path, ScanNode> nodes, List<ScanIssue> issues,
                      boolean cancelled, long elapsedMillis) {
        this(root, nodes, issues, cancelled, elapsedMillis, AllocationReport.notMeasured());
    }

    /**
     * Присоединяет к снимку логического обхода отдельное измерение блоков ОС.
     * Сохраняет полноту логических узлов и объединяет только признак остановки.
     * Сумма длительностей ограничивается максимальным значением {@code long}.
     *
     * @param report измерение выделенных блоков
     * @return новый снимок с результатами обеих фаз
     */
    public ScanResult withAllocation(AllocationReport report) {
        Objects.requireNonNull(report, "report");
        long totalMillis = elapsedMillis > Long.MAX_VALUE - report.elapsedMillis()
                ? Long.MAX_VALUE : elapsedMillis + report.elapsedMillis();
        return new ScanResult(root, nodes, issues, cancelled || report.cancelled(), totalMillis, report);
    }

    /**
     * Возвращает сообщения обеих фаз, сохраняя их исходный порядок.
     *
     * @return неизменяемый список проблем логического обхода и измерения блоков
     */
    public List<ScanIssue> allIssues() {
        if (allocation.issues().isEmpty()) return issues;
        if (issues.isEmpty()) return allocation.issues();
        List<ScanIssue> combined = new ArrayList<>(issues.size() + allocation.issues().size());
        combined.addAll(issues);
        combined.addAll(allocation.issues());
        return List.copyOf(combined);
    }

    /**
     * Возвращает итоговые показатели выбранного каталога.
     *
     * @return корневой узел снимка
     */
    public ScanNode rootNode() {
        return nodes.get(root);
    }
}
