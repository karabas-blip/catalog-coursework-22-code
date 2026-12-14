package ru.coursework.catalog;

import javafx.application.Application;

/** Точка входа для запуска из Gradle, скрипта и JAR. */
public final class Launcher {
    /** Закрывает создание экземпляров класса точки входа. */
    private Launcher() {
    }

    /**
     * Открывает приложение; необязательный первый аргумент задаёт начальную папку.
     *
     * @param args путь к папке или пустой массив
     */
    public static void main(String[] args) {
        Application.launch(CatalogApplication.class, args);
    }
}
