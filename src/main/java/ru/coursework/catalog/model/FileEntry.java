package ru.coursework.catalog.model;

import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Objects;

/**
 * Свойства одного объекта. Модель не зависит от графического интерфейса.
 *
 * @param path абсолютный нормализованный путь
 * @param type тип самого объекта, без перехода по ссылке
 * @param sizeBytes логическая длина обычного файла; {@code null} для остальных типов
 * @param creationTime время создания, сообщённое файловой системой; может отсутствовать
 * @param owner текущий владелец по данным ОС; может отсутствовать
 * @param message пояснение о недоступных свойствах; {@code null}, если ошибок нет
 */
public record FileEntry(Path path, EntryType type, Long sizeBytes,
                        FileTime creationTime, String owner, String message) {

    /**
     * Создаёт неизменяемые свойства объекта и нормализует его путь.
     *
     * @param path путь объекта
     * @param type тип объекта
     * @param sizeBytes логическая длина обычного файла или {@code null}
     * @param creationTime время по данным ОС или {@code null}
     * @param owner текущий владелец или {@code null}
     * @param message пояснение об ошибке или {@code null}
     */
    public FileEntry {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        type = Objects.requireNonNull(type, "type");
        if (sizeBytes != null && sizeBytes < 0) {
            throw new IllegalArgumentException("Размер файла не может быть отрицательным");
        }
    }

    /**
     * Возвращает имя для строки дерева; для корня тома используется полный путь.
     *
     * @return имя объекта или обозначение корня
     */
    public String name() {
        Path name = path.getFileName();
        return name == null ? path.toString() : name.toString();
    }

    /**
     * Определяет, можно ли запрашивать дочерние объекты этой записи.
     *
     * @return {@code true} только для каталога, не являющегося ссылкой
     */
    public boolean isDirectory() {
        return type == EntryType.DIRECTORY;
    }

    /**
     * Проверяет, сопровождаются ли свойства пояснением об ошибке чтения.
     *
     * @return {@code true}, если часть свойств недоступна
     */
    public boolean hasIssue() {
        return message != null && !message.isBlank();
    }
}
