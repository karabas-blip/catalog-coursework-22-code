package ru.coursework.catalog.ui;

import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.nio.file.Path;

/** Подписи логического размера и независимого измерения выделенных блоков ОС. */
public final class ScanPresentation {
    /** Закрывает создание экземпляров класса форматирования результатов анализа. */
    private ScanPresentation() {
    }

    /**
     * Добавляет знак нижнего предела к неполному размеру поддерева.
     * @param node рассчитанный объект
     * @return размер для строки дерева
     */
    public static String size(ScanNode node) {
        if (node.sizeBytes() == null) return "—";
        return (node.complete() ? "" : "≥ ") + FilePresentation.size(node.sizeBytes());
    }

    /**
     * Форматирует выделенный объём независимо от полноты логического обхода.
     * Известная неполная сумма обозначается нижним пределом, неизвестная — тире.
     *
     * @param result снимок обеих фаз анализа
     * @param path путь узла снимка
     * @return объём блоков ОС для строки дерева или отчёта
     */
    public static String allocatedSize(ScanResult result, Path path) {
        AllocationValue value = result.allocation().nodes().get(path);
        if (!result.allocation().supported() || value == null || value.bytes() == null) return "—";
        return (value.complete() ? "" : "≥ ") + FilePresentation.size(value.bytes());
    }

    /**
     * Поясняет выделенный объём, его полноту и ограничения способа измерения.
     *
     * @param result снимок обеих фаз анализа
     * @param path путь узла снимка
     * @return текст для панели свойств
     */
    public static String allocationDetails(ScanResult result, Path path) {
        AllocationValue value = result.allocation().nodes().get(path);
        String completeness = !result.allocation().supported() || value == null || value.bytes() == null ? ""
                : value.complete() ? " · подсчитано полностью" : " · подсчитано частично";
        return "Выделено по блокам ОС: " + allocatedSize(result, path) + completeness
                + (result.allocation().note().isBlank() ? "" : " · " + result.allocation().note());
    }

    /**
     * Называет полноту обхода отдельно от ошибок отдельных свойств.
     * @param node рассчитанный объект
     * @return состояние для колонки
     */
    public static String status(ScanNode node) {
        if (!node.complete()) return "Подсчитано частично";
        if (node.entry().hasIssue()) return node.entry().message();
        return switch (node.entry().type()) {
            case DIRECTORY -> "Подсчитано полностью";
            case SYMBOLIC_LINK -> "Цель не учитывается";
            case UNAVAILABLE -> "Свойства недоступны";
            default -> "";
        };
    }

    /**
     * Показывает размеры и счётчики всего выбранного дерева.
     * @param result снимок анализа
     * @return сводка результата
     */
    public static String summary(ScanResult result) {
        ScanNode root = result.rootNode();
        AllocationValue rootAllocation = result.allocation().nodes().get(result.root());
        boolean rootAllocationKnown = result.allocation().supported()
                && rootAllocation != null && rootAllocation.bytes() != null;
        String state = result.cancelled() ? "Анализ остановлен" : root.complete()
                ? "Анализ завершён" : "Результат неполный";
        return state + " · логический объём: " + size(root) + " · файлов: " + root.fileCount()
                + " · папок: " + root.directoryCount() + " · блоки ОС: " + allocatedSize(result, result.root())
                + " · проблем: " + result.allIssues().size()
                + (!rootAllocationKnown && !result.allocation().note().isBlank()
                ? " · " + result.allocation().note() : "");
    }

    /**
     * Поясняет показатели выбранной папки.
     * @param node рассчитанный объект
     * @return подпись панели свойств
     */
    public static String details(ScanNode node) {
        return "Логический размер содержимого: " + size(node)
                + " · файлов: " + node.fileCount() + " · вложенных папок: " + node.directoryCount()
                + (node.complete() ? "" : " · часть данных не прочитана");
    }

    /**
     * Поясняет логический и выделенный объём выбранного узла снимка.
     *
     * @param result снимок обеих фаз анализа
     * @param node рассчитанный объект снимка
     * @return подпись панели свойств с независимыми показателями полноты
     */
    public static String details(ScanResult result, ScanNode node) {
        return details(node) + "\n" + allocationDetails(result, node.entry().path());
    }
}
