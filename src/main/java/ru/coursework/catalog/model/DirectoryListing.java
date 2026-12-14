package ru.coursework.catalog.model;

import java.util.List;
import java.util.Objects;

/**
 * Результат чтения одного уровня каталога, без рекурсивного обхода.
 *
 * @param directory свойства выбранного каталога
 * @param entries неизменяемый список непосредственных дочерних объектов
 */
public record DirectoryListing(FileEntry directory, List<FileEntry> entries) {

    /**
     * Сохраняет свойства каталога и независимую неизменяемую копию списка.
     *
     * @param directory свойства каталога
     * @param entries непосредственные дочерние объекты
     */
    public DirectoryListing {
        directory = Objects.requireNonNull(directory, "directory");
        entries = List.copyOf(entries);
    }
}
