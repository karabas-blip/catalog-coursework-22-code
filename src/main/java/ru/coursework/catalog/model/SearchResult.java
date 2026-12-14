package ru.coursework.catalog.model;

import java.util.List;

/**
 * Результат поиска внутри уже имеющегося снимка без перечитывания файлов.
 * При остановке число совпадений — подтверждённый нижний предел.
 *
 * @param rows первые совпадения по относительному пути, не больше лимита
 * @param totalMatches число найденных совпадений, включая не вошедшие в rows
 * @param limit заданный предел числа строк
 * @param truncated превышает ли число уже найденных совпадений число строк
 * @param cancelled остановлен ли поиск до просмотра всего снимка
 */
public record SearchResult(List<ScanNode> rows, long totalMatches, int limit,
                           boolean truncated, boolean cancelled) {
    /**
     * Копирует список, сохраняя сами неизменяемые узлы исходного снимка.
     *
     * @param rows найденные узлы
     * @param totalMatches подтверждённое число совпадений
     * @param limit положительный предел строк
     * @param truncated признак превышения лимита среди найденного
     * @param cancelled признак остановки
     */
    public SearchResult {
        rows = List.copyOf(rows);
        if (limit <= 0 || rows.size() > limit || totalMatches < rows.size()) {
            throw new IllegalArgumentException("Некорректный лимит или число совпадений поиска");
        }
        if (truncated != (totalMatches > rows.size())) {
            throw new IllegalArgumentException("Признак ограничения не соответствует числу совпадений");
        }
    }

    /**
     * Проверяет завершение просмотра снимка. Исходный снимок при этом может
     * содержать только доступную часть файловой системы после пропусков/отмены.
     *
     * @return просмотрен ли весь предоставленный снимок
     */
    public boolean complete() {
        return !cancelled;
    }
}
