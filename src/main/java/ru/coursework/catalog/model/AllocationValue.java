package ru.coursework.catalog.model;

/**
 * Известная часть занятого места одного файла либо поддерева каталога.
 *
 * @param bytes число выделенных байтов; {@code null}, если ничего не измерено
 * @param complete получена ли точная сумма для всего узла снимка
 */
public record AllocationValue(Long bytes, boolean complete) {
    /**
     * Проверяет неотрицательную сумму и наличие точного значения.
     *
     * @param bytes известное число байтов либо {@code null}
     * @param complete полнота измерения
     */
    public AllocationValue {
        if (bytes != null && bytes < 0) {
            throw new IllegalArgumentException("Занятое место не может быть отрицательным");
        }
        if (complete && bytes == null) {
            throw new IllegalArgumentException("Полное измерение должно содержать число байтов");
        }
    }
}
