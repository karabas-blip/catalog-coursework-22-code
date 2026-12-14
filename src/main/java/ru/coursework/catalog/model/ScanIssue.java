package ru.coursework.catalog.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Ошибка чтения объекта, сохранённая вместе с результатом анализа.
 *
 * @param path объект, к которому относится сообщение
 * @param message понятное описание ошибки
 */
public record ScanIssue(Path path, String message) {
    /**
     * Нормализует путь и сохраняет обязательное описание ошибки.
     *
     * @param path путь объекта
     * @param message описание ошибки
     */
    public ScanIssue {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        message = Objects.requireNonNull(message, "message");
    }
}
