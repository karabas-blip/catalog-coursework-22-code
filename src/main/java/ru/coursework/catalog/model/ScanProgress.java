package ru.coursework.catalog.model;

import java.nio.file.Path;

/**
 * Наблюдаемые показатели незавершённого обхода без вымышленного процента.
 *
 * @param path последний обработанный объект
 * @param fileCount число найденных обычных файлов
 * @param directoryCount число найденных вложенных каталогов без корня
 * @param knownBytes сумма известных логических размеров файлов
 * @param issueCount число сообщений об ошибках
 */
public record ScanProgress(Path path, long fileCount, long directoryCount,
                           long knownBytes, long issueCount) {
}
