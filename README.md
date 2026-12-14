# Каталог

Приложение на JavaFX для анализа файловой системы, вариант 22. Оно показывает файлы и папки в раскрываемом дереве, читает их свойства и рассчитывает логический размер. На macOS программа дополнительно показывает объём выделенных блоков. Результаты анализа можно искать по имени и сохранять в CSV.

## Сборка и запуск

Для сборки нужен JDK 25. При первом запуске Gradle загружает зависимости.

```sh
./gradlew build installDist javadoc
./build/install/catalog/bin/catalog
```

Команда `build` запускает тесты JUnit. HTML-отчёт тестов открывается из `build/reports/tests/test/index.html`, а JavaDoc — из `build/docs/javadoc/index.html`. Задача `packageMacApp` собирает автономное приложение для macOS на Apple Silicon.
