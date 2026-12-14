package ru.coursework.catalog.model;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Свойства объекта и итог подсчёта его поддерева.
 * Неполная сумма — подтверждённый нижний предел, а не точный размер.
 *
 * @param entry свойства самого объекта
 * @param sizeBytes логический размер файла либо сумма обычных файлов в папке;
 *                  {@code null} для ссылок, специальных и неизвестных объектов
 * @param fileCount число обычных файлов, включая сам объект, если это файл
 * @param directoryCount число вложенных каталогов, не включая сам объект
 * @param complete завершён ли подсчёт размеров и обход этого поддерева
 * @param children непосредственные дочерние пути, отсортированные по имени
 */
public record ScanNode(FileEntry entry, Long sizeBytes, long fileCount,
                       long directoryCount, boolean complete, List<Path> children) {
    /**
     * Сохраняет неизменяемый результат одного объекта.
     *
     * @param entry свойства объекта
     * @param sizeBytes размер либо {@code null}
     * @param fileCount число файлов
     * @param directoryCount число вложенных каталогов
     * @param complete полнота подсчёта
     * @param children непосредственные дочерние пути
     */
    public ScanNode {
        entry = Objects.requireNonNull(entry, "entry");
        if ((sizeBytes != null && sizeBytes < 0) || fileCount < 0 || directoryCount < 0) {
            throw new IllegalArgumentException("Размеры и счётчики не могут быть отрицательными");
        }
        children = List.copyOf(children);
    }
}
