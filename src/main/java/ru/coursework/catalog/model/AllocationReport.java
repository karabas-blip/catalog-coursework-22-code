package ru.coursework.catalog.model;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Отдельное от логического размера измерение выделенных файловой системой блоков.
 * Жёсткие ссылки и клоны APFS учитываются по каждому имени: сумма не означает
 * уникальный объём носителя и не обещает столько же свободного места при удалении.
 *
 * @param supported доступен ли способ измерения на этой системе
 * @param cancelled остановлено ли измерение пользователем
 * @param nodes известные суммы файлов и поддеревьев каталогов
 * @param issues ошибки именно измерения занятого места
 * @param elapsedMillis длительность измерения
 * @param note описание метрики или причины её недоступности
 */
public record AllocationReport(boolean supported, boolean cancelled,
                               Map<Path, AllocationValue> nodes, List<ScanIssue> issues,
                               long elapsedMillis, String note) {
    /**
     * Сохраняет независимый неизменяемый результат.
     *
     * @param supported доступность измерения
     * @param cancelled признак остановки
     * @param nodes суммы по абсолютным путям
     * @param issues ошибки измерения
     * @param elapsedMillis длительность
     * @param note пояснение
     */
    public AllocationReport {
        Map<Path, AllocationValue> copy = new LinkedHashMap<>();
        Objects.requireNonNull(nodes, "nodes").forEach((path, value) -> copy.put(
                Objects.requireNonNull(path, "path").toAbsolutePath().normalize(),
                Objects.requireNonNull(value, "value")));
        nodes = Collections.unmodifiableMap(copy);
        issues = List.copyOf(issues);
        note = Objects.requireNonNull(note, "note");
        if (elapsedMillis < 0) {
            throw new IllegalArgumentException("Длительность не может быть отрицательной");
        }
    }

    /**
     * Возвращает состояние до начала измерения.
     *
     * @return отчёт без числовых значений
     */
    public static AllocationReport notMeasured() {
        return new AllocationReport(false, false, Map.of(), List.of(), 0,
                "Занятое место ещё не измерялось.");
    }
}
