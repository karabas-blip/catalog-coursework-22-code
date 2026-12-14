package ru.coursework.catalog.ui;

import javafx.animation.PauseTransition;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import javafx.util.StringConverter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;
import ru.coursework.catalog.model.SearchQuery;
import ru.coursework.catalog.model.SearchResult;
import ru.coursework.catalog.model.SearchType;
import ru.coursework.catalog.service.SearchService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** Поиск по неизменяемому снимку без повторного чтения файловой системы. */
public final class SnapshotSearchDialog {
    private static final Logger LOG = LogManager.getLogger(SnapshotSearchDialog.class);
    private static final int LIMIT = 500;
    private final ScanResult snapshot;
    private final Dialog<Void> dialog = new Dialog<>();
    private final TextField query = new TextField();
    private final ComboBox<SearchType> type = new ComboBox<>();
    private final TableView<ScanNode> table = new TableView<>();
    private final Label status = new Label("Введите часть имени файла или папки");
    private final Label placeholder = new Label("Введите имя для поиска");
    private final ProgressIndicator progress = new ProgressIndicator();
    private final PauseTransition debounce = new PauseTransition(Duration.millis(180));
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "catalog-snapshot-search");
        thread.setDaemon(true);
        return thread;
    });
    private Task<SearchResult> task;
    private long generation;
    private boolean closed;

    /**
     * Создаёт отдельное окно с захваченным результатом анализа.
     * @param owner главное окно
     * @param snapshot неизменяемые данные для всех запросов этого окна
     */
    private SnapshotSearchDialog(Stage owner, ScanResult snapshot) {
        this.snapshot = snapshot;
        dialog.initOwner(owner);
        dialog.setTitle("Поиск по снимку");
        dialog.setHeaderText(snapshot.root().toString());
        dialog.setResizable(true);
        dialog.getDialogPane().setId("search-dialog");
        dialog.getDialogPane().getStylesheets().addAll(owner.getScene().getStylesheets());
        dialog.getDialogPane().setContent(createContent());
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.setOnHidden(event -> close());
        debounce.setOnFinished(event -> startSearch());
        query.textProperty().addListener((property, before, current) -> scheduleSearch());
        type.valueProperty().addListener((property, before, current) -> scheduleSearch());
    }

    /**
     * Показывает поиск; закрытие отменяет принадлежащие окну фоновые задачи.
     * @param owner главное окно
     * @param snapshot снимок, который не меняется при редактировании фильтра
     */
    public static void show(Stage owner, ScanResult snapshot) {
        SnapshotSearchDialog search = new SnapshotSearchDialog(owner, snapshot);
        try {
            search.dialog.showAndWait();
        } finally {
            search.close();
        }
    }

    /**
     * Создаёт строку запроса, пояснение области поиска и таблицу.
     * @return содержимое диалога поиска
     */
    private VBox createContent() {
        query.setId("search-query");
        query.setPromptText("Часть имени, без учёта регистра");
        query.setMinWidth(0);
        HBox.setHgrow(query, Priority.ALWAYS);
        type.setId("search-type");
        type.setItems(FXCollections.observableArrayList(SearchType.values()));
        type.setValue(SearchType.ALL);
        type.setPrefWidth(170);
        type.setConverter(new StringConverter<>() {
            /**
             * Подписывает выбранный фильтр поиска в раскрывающемся списке.
             * @param value фильтр по типу объекта
             * @return русская подпись или пустая строка без выбора
             */
            @Override
            public String toString(SearchType value) {
                return value == null ? "" : switch (value) {
                    case ALL -> "Все типы";
                    case FILES -> "Только файлы";
                    case DIRECTORIES -> "Только папки";
                };
            }

            /**
             * Отклоняет текстовый ввод, поскольку список фильтров не редактируется.
             * @param text текст для преобразования
             * @return значение фильтра
             * @throws UnsupportedOperationException при любом вызове
             */
            @Override
            public SearchType fromString(String text) {
                throw new UnsupportedOperationException("Список типов не редактируется");
            }
        });
        HBox filters = new HBox(10, query, type);
        Label note = new Label(snapshot.rootNode().complete()
                ? "Поиск по именам в снимке анализа. Изменения на диске появятся после обновления и нового анализа."
                : "Поиск среди найденной части дерева. Непрочитанные объекты не учтены; отсутствие совпадений относится только к снимку.");
        note.setId("search-note");
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        note.setMaxWidth(Double.MAX_VALUE);
        configureTable();
        status.setId("search-status");
        status.setWrapText(true);
        status.setMinWidth(0);
        HBox.setHgrow(status, Priority.ALWAYS);
        progress.setId("search-progress");
        progress.setPrefSize(16, 16);
        progress.setMaxSize(16, 16);
        setBusy(false);
        HBox footer = new HBox(10, progress, status);
        footer.setAlignment(Pos.CENTER_LEFT);
        VBox content = new VBox(12, note, filters, table, footer);
        content.setPrefSize(960, 490);
        content.setMinWidth(800);
        VBox.setVgrow(table, Priority.ALWAYS);
        return content;
    }

    /** Настраивает строковые пути и две числовые колонки размеров. */
    private void configureTable() {
        table.setId("search-table");
        table.setPlaceholder(placeholder);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getColumns().add(textColumn("Имя", 240, node -> node.entry().name()));
        table.getColumns().add(textColumn("Относительный путь", 380,
                node -> snapshot.root().relativize(node.entry().path()).toString()));
        table.getColumns().add(sizeColumn("Логический", false));
        table.getColumns().add(sizeColumn("На диске", true));
    }

    /**
     * Создаёт текстовую колонку с безопасным показом переноса строки в имени.
     * @param title заголовок
     * @param width желательная ширина
     * @param value исходный текст из узла
     * @return готовая колонка
     */
    private TableColumn<ScanNode, String> textColumn(String title, double width,
                                                    Function<ScanNode, String> value) {
        TableColumn<ScanNode, String> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(data -> new ReadOnlyStringWrapper(value.apply(data.getValue())));
        column.setCellFactory(ignored -> new TableCell<>() {
            /**
             * Отображает условные знаки вместо переносов и сохраняет полный текст в подсказке.
             * @param text исходный текст ячейки
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(String text, boolean empty) {
                super.updateItem(text, empty);
                setText(empty || text == null ? null : text.replace("\r", "␍").replace("\n", "↵"));
                setTooltip(empty || text == null ? null : new Tooltip(text));
            }
        });
        return column;
    }

    /**
     * Сохраняет числа для сортировки, форматируя полноту по текущей строке.
     * @param title заголовок
     * @param allocated использовать блоки ОС вместо логической длины
     * @return числовая колонка
     */
    private TableColumn<ScanNode, Long> sizeColumn(String title, boolean allocated) {
        TableColumn<ScanNode, Long> column = new TableColumn<>(title);
        column.setPrefWidth(135);
        column.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(allocated
                ? allocatedBytes(data.getValue()) : data.getValue().sizeBytes()));
        column.setCellFactory(ignored -> new TableCell<>() {
            {
                indexProperty().addListener((property, before, current) -> renderSize());
            }

            /**
             * Обновляет числовую ячейку и пояснение для новой строки результата.
             * @param bytes размер в байтах
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(Long bytes, boolean empty) {
                super.updateItem(bytes, empty);
                renderSize();
            }

            /** Форматирует выбранный показатель и его полноту по узлу текущей строки поиска. */
            private void renderSize() {
                int index = getIndex();
                if (isEmpty() || index < 0 || index >= table.getItems().size()) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                ScanNode node = table.getItems().get(index);
                setText(allocated ? ScanPresentation.allocatedSize(snapshot, node.entry().path())
                        : ScanPresentation.size(node));
                String explanation = allocated ? ScanPresentation.allocationDetails(snapshot, node.entry().path())
                        : node.sizeBytes() == null ? "Размер неизвестен или не учитывается"
                        : node.sizeBytes() + " байт" + (node.complete() ? "" : " · подтверждённый нижний предел");
                Tooltip tooltip = new Tooltip(explanation);
                tooltip.setWrapText(true);
                tooltip.setMaxWidth(460);
                setTooltip(tooltip);
            }
        });
        return column;
    }

    /**
     * Возвращает известные блоки без подмены неизвестного значения нулём.
     * @param node строка снимка
     * @return выделенные байты либо {@code null}
     */
    private Long allocatedBytes(ScanNode node) {
        AllocationValue value = snapshot.allocation().nodes().get(node.entry().path());
        return snapshot.allocation().supported() && value != null ? value.bytes() : null;
    }

    /** Отменяет старый запрос и откладывает новый до короткой паузы ввода. */
    private void scheduleSearch() {
        generation++;
        debounce.stop();
        cancelTask();
        table.getItems().clear();
        setBusy(false);
        if (query.getText().strip().isEmpty()) {
            status.setText("Введите часть имени файла или папки");
            placeholder.setText("Введите имя для поиска");
            return;
        }
        status.setText("Готовлю поиск…");
        placeholder.setText("Поиск по снимку…");
        debounce.playFromStart();
    }

    /** Выполняет перебор снимка в фоне; устаревший запрос не обновляет окно. */
    private void startSearch() {
        if (closed) return;
        long request = generation;
        SearchQuery filter = new SearchQuery(query.getText(), type.getValue());
        Task<SearchResult> next = new Task<>() {
            /**
             * Выполняет поиск по захваченному снимку с ограничением выдачи.
             * @return результат поиска для текущего запроса
             */
            @Override
            protected SearchResult call() {
                return new SearchService().find(snapshot, filter, LIMIT, this::isCancelled);
            }
        };
        task = next;
        setBusy(true);
        status.setText("Ищу в снимке…");
        next.setOnSucceeded(event -> {
            if (!isCurrent(next, request)) return;
            task = null;
            setBusy(false);
            SearchResult result = next.getValue();
            table.getItems().setAll(result.rows());
            table.sort();
            placeholder.setText(result.cancelled() ? "Поиск остановлен; совпадения пока не найдены"
                    : "В снимке совпадений нет");
            status.setText((result.cancelled() ? "Найдено не менее: " : "Найдено: ")
                    + result.totalMatches() + " · показано: " + result.rows().size()
                    + (result.truncated() ? " · первые " + LIMIT + " по относительному пути; уточните имя" : ""));
        });
        next.setOnFailed(event -> {
            if (!isCurrent(next, request)) return;
            task = null;
            setBusy(false);
            status.setText("Поиск не выполнен. Подробности записаны в журнале");
            placeholder.setText("Ошибка поиска");
            LOG.error("Не удалось выполнить поиск по снимку {}", snapshot.root(), next.getException());
        });
        executor.submit(next);
    }

    /**
     * Проверяет принадлежность результата открытому окну и последнему запросу.
     * @param candidate завершившаяся задача
     * @param request номер запроса
     * @return можно ли применить результат
     */
    private boolean isCurrent(Task<SearchResult> candidate, long request) {
        return !closed && task == candidate && generation == request;
    }

    /** Отменяет задачу без возможности её позднего применения. */
    private void cancelTask() {
        Task<SearchResult> previous = task;
        task = null;
        if (previous != null) previous.cancel(true);
    }

    /**
     * Показывает индикатор только на время фонового перебора.
     * @param busy выполняется ли задача
     */
    private void setBusy(boolean busy) {
        progress.setVisible(busy);
        progress.setManaged(busy);
    }

    /** Идемпотентно освобождает исполнителя и отложенный запрос окна. */
    private void close() {
        if (closed) return;
        closed = true;
        generation++;
        debounce.stop();
        cancelTask();
        executor.shutdownNow();
    }
}
