package ru.coursework.catalog.ui;

import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.concurrent.Task;
import javafx.scene.control.TreeItem;
import ru.coursework.catalog.model.DirectoryListing;
import ru.coursework.catalog.model.FileEntry;
import ru.coursework.catalog.model.ScanNode;

/** Состояние одной строки дерева; файловая модель остаётся независимой от JavaFX. */
public final class DirectoryTreeItem extends TreeItem<FileEntry> {
    private final long generation;
    private final StringProperty status = new SimpleStringProperty("");
    private boolean loaded;
    private Task<DirectoryListing> task;
    private ScanNode scanNode;

    /**
     * Создаёт строку и заглушку для ещё не раскрытой папки.
     *
     * @param entry свойства объекта
     * @param generation номер текущего открытия корня
     */
    public DirectoryTreeItem(FileEntry entry, long generation) {
        super(entry);
        this.generation = generation;
        status.set(entry.hasIssue() ? entry.message() : "");
        if (entry.isDirectory()) getChildren().add(new TreeItem<>());
    }

    /**
     * Позволяет отличить строку от объектов ранее открытой папки.
     * @return номер корня, которому принадлежит строка
     */
    public long generation() {
        return generation;
    }

    /**
     * Предоставляет состояние для привязки колонки интерфейса.
     * @return изменяемая подпись состояния
     */
    public StringProperty statusProperty() {
        return status;
    }

    /**
     * Проверяет наличие результата чтения дочерних объектов.
     * @return загружен ли список
     */
    public boolean isLoaded() {
        return loaded;
    }

    /**
     * Отмечает завершение или необходимость повторного чтения.
     * @param loaded новое состояние загрузки
     */
    public void setLoaded(boolean loaded) {
        this.loaded = loaded;
    }

    /**
     * Возвращает задачу для проверки принадлежности поступившего результата.
     * @return текущая задача или {@code null}
     */
    public Task<DirectoryListing> task() {
        return task;
    }

    /**
     * Связывает строку с новой задачей или освобождает связь после завершения.
     * @param task новая задача или {@code null}
     */
    public void setTask(Task<DirectoryListing> task) {
        this.task = task;
    }

    /**
     * Возвращает расчёт для строки снимка; в обычном просмотре он отсутствует.
     * @return результат подсчёта или {@code null}
     */
    public ScanNode scanNode() {
        return scanNode;
    }

    /**
     * Прикрепляет неизменяемый результат к строке дерева.
     * @param node рассчитанные показатели
     */
    public void setScanNode(ScanNode node) {
        scanNode = node;
        if (node != null) status.set(ScanPresentation.status(node));
    }
}
