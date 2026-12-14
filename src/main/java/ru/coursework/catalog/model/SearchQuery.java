package ru.coursework.catalog.model;

import java.util.Objects;

/**
 * Условия поиска буквальной подстроки в имени объекта.
 *
 * @param text искомая подстрока без пробелов по краям
 * @param type допустимый тип объектов
 */
public record SearchQuery(String text, SearchType type) {
    /**
     * Убирает пробелы по краям и проверяет обязательные параметры.
     *
     * @param text текст, который не интерпретируется как регулярное выражение
     * @param type тип искомых объектов
     */
    public SearchQuery {
        text = Objects.requireNonNull(text, "text").strip();
        type = Objects.requireNonNull(type, "type");
    }
}
