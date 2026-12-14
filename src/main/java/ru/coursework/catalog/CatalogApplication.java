package ru.coursework.catalog;

import javafx.application.Application;
import javafx.collections.FXCollections;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextField;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeTableCell;
import javafx.scene.control.TreeTableColumn;
import javafx.scene.control.TreeTableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.coursework.catalog.model.DirectoryListing;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.FileEntry;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;
import ru.coursework.catalog.service.DirectoryService;
import ru.coursework.catalog.service.CsvExportService;
import ru.coursework.catalog.service.LargestFilesService;
import ru.coursework.catalog.ui.DirectoryTreeItem;
import ru.coursework.catalog.ui.FilePresentation;
import ru.coursework.catalog.ui.AnalysisTask;
import ru.coursework.catalog.ui.ScanPresentation;
import ru.coursework.catalog.ui.ReportDialogs;
import ru.coursework.catalog.ui.SnapshotSearchDialog;

import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** Просмотр файловой системы и фоновый анализ полного дерева выбранной папки. */
public final class CatalogApplication extends Application {
    private static final Logger LOG = LogManager.getLogger(CatalogApplication.class);
    private final DirectoryService directories = new DirectoryService();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "catalog-directory-reader");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<Task<?>> activeTasks = new HashSet<>();
    private final ExecutorService exportExecutor = Executors.newSingleThreadExecutor(runnable ->
            new Thread(runnable, "catalog-csv-export"));
    private final TreeTableView<FileEntry> tree = new TreeTableView<>();
    private final TextField pathField = new TextField();
    private final Label location = new Label("Папка пока не выбрана");
    private final Label summary = new Label("Выберите папку, чтобы увидеть её содержимое");
    private final Label detailPath = new Label("Ничего не выбрано");
    private final Label detailInfo = new Label("Раскройте папку стрелкой слева от её имени");
    private final Label status = new Label("Готов к работе");
    private final ProgressIndicator progress = new ProgressIndicator();
    private final Button cancel = new Button("Отменить загрузку");
    private final Button refresh = new Button("Обновить");
    private final Button scan = new Button("Анализировать");
    private final Button issues = new Button("Проблемы");
    private final Label scanSummary = new Label();
    private final Button largest = new Button("Крупные файлы");
    private final Button search = new Button("Поиск…");
    private final Button export = new Button("Экспорт CSV…");
    private final Label exportStatus = new Label();
    private Stage stage;
    private long generation;
    private AnalysisTask analysisTask;
    private ScanResult analysisResult;
    private Task<List<ScanNode>> largestTask;
    private Task<Path> exportTask;
    private boolean closing;

    /** Создаёт окно с собственным сервисом и фоновым исполнителем. */
    public CatalogApplication() {
    }

    /**
     * Создаёт окно и при наличии аргумента открывает указанную папку.
     *
     * @param stage главное окно JavaFX
     */
    @Override
    public void start(Stage stage) {
        this.stage = stage;
        BorderPane content = new BorderPane();
        content.getStyleClass().add("application");
        content.setTop(createHeader());
        content.setCenter(createTreeArea());
        content.setBottom(createFooter());
        Scene scene = new Scene(content, 1200, 790);
        scene.getStylesheets().add(getClass().getResource("/catalog.css").toExternalForm());
        stage.setTitle("Каталог — анализ файловой системы");
        stage.setMinWidth(1000);
        stage.setMinHeight(580);
        stage.setScene(scene);
        stage.show();
        LOG.info("Открыто окно Каталога");
        if (getParameters() != null && !getParameters().getRaw().isEmpty()) {
            pathField.setText(getParameters().getRaw().getFirst());
            openTypedPath();
        }
    }

    /**
     * Собирает заголовок и панель открытия папки.
     * @return верхняя панель окна
     */
    private VBox createHeader() {
        Label title = new Label("Каталог");
        title.getStyleClass().add("app-title");
        Label subtitle = new Label("Файлы и папки в одном дереве");
        subtitle.getStyleClass().add("subtitle");
        VBox heading = new VBox(4, title, subtitle);
        Button choose = new Button("Выбрать папку…");
        choose.setId("choose-button");
        choose.getStyleClass().add("primary-button");
        choose.setOnAction(event -> chooseDirectory());
        Button open = new Button("Открыть");
        open.setId("open-button");
        open.setOnAction(event -> openTypedPath());
        pathField.setId("path-field");
        pathField.setPromptText("Полный путь к папке");
        pathField.setOnAction(event -> openTypedPath());
        HBox.setHgrow(pathField, Priority.ALWAYS);
        HBox toolbar = new HBox(10, choose, pathField, open);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        VBox header = new VBox(22, heading, toolbar);
        header.setPadding(new Insets(24, 26, 20, 26));
        return header;
    }

    /**
     * Настраивает дерево, сводку и действия над снимком анализа.
     * @return область просмотра каталога
     */
    private VBox createTreeArea() {
        configureTree();
        location.getStyleClass().add("location-label");
        location.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(location, Priority.ALWAYS);
        refresh.setId("refresh-button");
        refresh.setDisable(true);
        refresh.setOnAction(event -> refreshSelection());
        scan.setId("scan-button");
        scan.getStyleClass().add("primary-button");
        scan.setTooltip(new Tooltip("Посчитать размеры всех вложенных файлов и папок открытого корня"));
        scan.setDisable(true);
        scan.setOnAction(event -> startAnalysis());
        HBox heading = new HBox(12, location, refresh, scan);
        heading.setAlignment(Pos.CENTER_LEFT);
        summary.getStyleClass().add("subtitle");
        summary.setId("summary-label");
        scanSummary.setId("scan-summary");
        scanSummary.setWrapText(true);
        scanSummary.setMinWidth(0);
        scanSummary.getStyleClass().add("scan-summary");
        HBox.setHgrow(scanSummary, Priority.ALWAYS);
        issues.setId("issues-button");
        issues.setOnAction(event -> showIssues());
        issues.setVisible(false);
        issues.setManaged(false);
        largest.setId("largest-button");
        largest.setDisable(true);
        largest.setOnAction(event -> showLargest());
        search.setId("search-button");
        search.setDisable(true);
        search.setTooltip(new Tooltip("Найти файл или папку по имени в текущем снимке анализа"));
        search.setOnAction(event -> showSearch());
        export.setId("export-button");
        export.setDisable(true);
        export.setOnAction(event -> chooseExport());
        HBox analysisBar = new HBox(12, scanSummary, issues, search, largest, export);
        analysisBar.setAlignment(Pos.CENTER_LEFT);
        analysisBar.managedProperty().bind(scanSummary.visibleProperty());
        analysisBar.visibleProperty().bind(scanSummary.visibleProperty());
        scanSummary.setVisible(false);
        VBox area = new VBox(10, heading, summary, analysisBar, tree);
        area.setPadding(new Insets(0, 26, 0, 26));
        VBox.setVgrow(tree, Priority.ALWAYS);
        return area;
    }

    /** Подключает колонки дерева и обновление сведений при смене корня или выделения. */
    private void configureTree() {
        tree.setId("file-tree");
        tree.setShowRoot(true);
        tree.setPlaceholder(new Label("Выберите папку или введите путь выше"));
        tree.setColumnResizePolicy(TreeTableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        tree.getColumns().add(createNameColumn());
        tree.getColumns().add(createSizeColumn());
        tree.getColumns().add(createAllocatedColumn());
        tree.getColumns().add(createDateColumn());
        tree.getColumns().add(textColumn("Владелец", 130, entry -> entry.owner() == null ? "—" : entry.owner()));
        TreeTableColumn<FileEntry, String> state = new TreeTableColumn<>("Состояние");
        state.setPrefWidth(185);
        state.setCellValueFactory(data -> data.getValue() instanceof DirectoryTreeItem item
                ? item.statusProperty() : new ReadOnlyStringWrapper(""));
        state.setCellFactory(column -> tooltipCell());
        tree.getColumns().add(state);
        tree.getColumns().get(3).setGraphic(dateHint());
        tree.getSelectionModel().selectedItemProperty().addListener((value, old, selected) -> showDetails(selected));
        tree.rootProperty().addListener((value, old, current) -> updateBusyState());
    }

    /**
     * Сортирует папки перед другими объектами, внутри группы — по имени.
     * @return колонка имени с обозначением типа и подсказкой пути
     */
    private TreeTableColumn<FileEntry, FileEntry> createNameColumn() {
        TreeTableColumn<FileEntry, FileEntry> column = new TreeTableColumn<>("Имя");
        column.setPrefWidth(290);
        column.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(data.getValue().getValue()));
        column.setComparator(Comparator.nullsLast(Comparator.comparing((FileEntry entry) -> !entry.isDirectory())
                .thenComparing(FileEntry::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(FileEntry::name)));
        column.setCellFactory(ignored -> new TreeTableCell<>() {
            /**
             * Показывает имя и значок либо подсказку для ещё не раскрытой папки.
             * @param entry объект строки
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(FileEntry entry, boolean empty) {
                super.updateItem(entry, empty);
                setGraphic(null);
                setTooltip(null);
                if (empty) {
                    setText(null);
                } else if (entry == null) {
                    setText("Раскройте папку или нажмите «Обновить»");
                } else {
                    setText(entry.name());
                    setGraphic(FilePresentation.icon(entry.type()));
                    setTooltip(new Tooltip(entry.path().toString()));
                }
            }
        });
        return column;
    }

    /**
     * Хранит логический размер числом для сортировки, отображает его с признаком полноты.
     * @return колонка логического размера
     */
    private TreeTableColumn<FileEntry, Long> createSizeColumn() {
        TreeTableColumn<FileEntry, Long> column = new TreeTableColumn<>("Логический");
        column.setPrefWidth(125);
        column.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(sizeOf(data.getValue())));
        column.setCellFactory(ignored -> new TreeTableCell<>() {
            {
                indexProperty().addListener((property, before, current) -> renderSize());
            }

            /**
             * Обновляет текст и подсказку при смене значения или освобождении ячейки.
             * @param bytes логический размер в байтах
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(Long bytes, boolean empty) {
                super.updateItem(bytes, empty);
                renderSize();
            }

            /** Берёт признак полноты из узла текущей строки, в том числе после сортировки. */
            private void renderSize() {
                Long bytes = getItem();
                boolean empty = isEmpty();
                TreeItem<FileEntry> item = empty || getIndex() < 0 ? null : tree.getTreeItem(getIndex());
                ScanNode calculated = item instanceof DirectoryTreeItem directory ? directory.scanNode() : null;
                setText(empty ? null : calculated == null ? FilePresentation.size(bytes) : ScanPresentation.size(calculated));
                String description = calculated != null && !calculated.complete()
                        ? "Подтверждено не менее " + bytes + " байт; часть данных не прочитана"
                        : "Логический размер: " + bytes + " байт";
                setTooltip(empty || bytes == null ? null : new Tooltip(description));
            }
        });
        return column;
    }

    /**
     * Создаёт числовую колонку выделенного объёма с пояснениями о полноте измерения.
     * @return колонка блоков ОС
     */
    private TreeTableColumn<FileEntry, Long> createAllocatedColumn() {
        TreeTableColumn<FileEntry, Long> column = new TreeTableColumn<>("На диске");
        column.setPrefWidth(125);
        column.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(allocatedBytes(data.getValue())));
        column.setCellFactory(ignored -> new TreeTableCell<>() {
            {
                indexProperty().addListener((property, before, current) -> renderAllocation());
            }

            /**
             * Перерисовывает выделенный объём при переиспользовании ячейки дерева.
             * @param bytes выделенный объём в байтах
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(Long bytes, boolean empty) {
                super.updateItem(bytes, empty);
                renderAllocation();
            }

            /** Обновляет подпись и подсказку по пути узла в текущей строке дерева. */
            private void renderAllocation() {
                TreeItem<FileEntry> item = isEmpty() || getIndex() < 0 ? null : tree.getTreeItem(getIndex());
                if (item == null || item.getValue() == null) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                Path path = item.getValue().path();
                setText(analysisResult == null ? "—" : ScanPresentation.allocatedSize(analysisResult, path));
                String explanation = analysisResult == null ? "Доступно после полного анализа папки"
                        : ScanPresentation.allocationDetails(analysisResult, path);
                Long bytes = allocatedBytes(item);
                Tooltip tooltip = new Tooltip((bytes == null ? "" : bytes + " байт\n") + explanation);
                tooltip.setWrapText(true);
                tooltip.setMaxWidth(460);
                setTooltip(tooltip);
            }
        });
        return column;
    }

    /**
     * Сортирует по исходному времени создания, форматируя его только для отображения.
     * @return колонка времени создания
     */
    private TreeTableColumn<FileEntry, FileTime> createDateColumn() {
        TreeTableColumn<FileEntry, FileTime> column = new TreeTableColumn<>("Создан");
        column.setPrefWidth(165);
        column.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(
                data.getValue().getValue() == null ? null : data.getValue().getValue().creationTime()));
        column.setCellFactory(ignored -> new TreeTableCell<>() {
            /**
             * Показывает отформатированную дату и очищает пустую ячейку.
             * @param time время создания
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(FileTime time, boolean empty) {
                super.updateItem(time, empty);
                setText(empty ? null : FilePresentation.date(time));
                setTooltip(null);
            }
        });
        return column;
    }

    /**
     * Создаёт колонку с текстовым свойством записи и подсказкой с полным значением.
     * @param title заголовок
     * @param width предпочтительная ширина
     * @param value функция извлечения свойства
     * @return текстовая колонка дерева
     */
    private TreeTableColumn<FileEntry, String> textColumn(String title, double width,
                                                         Function<FileEntry, String> value) {
        TreeTableColumn<FileEntry, String> column = new TreeTableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(data -> new ReadOnlyStringWrapper(
                data.getValue().getValue() == null ? "" : value.apply(data.getValue().getValue())));
        column.setCellFactory(ignored -> tooltipCell());
        return column;
    }

    /**
     * Создаёт ячейку с подсказкой для непустого значения.
     * @return ячейка текстовой колонки
     */
    private TreeTableCell<FileEntry, String> tooltipCell() {
        return new TreeTableCell<>() {
            /**
             * Удаляет старую подсказку при очистке ячейки и показывает новый текст целиком.
             * @param text значение колонки
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(String text, boolean empty) {
                super.updateItem(text, empty);
                setText(empty ? null : text);
                setTooltip(empty || text == null || text.isBlank() ? null : new Tooltip(text));
            }
        };
    }

    /**
     * Поясняет, как файловая система может заменять недоступное время создания.
     * @return значок с подсказкой для колонки
     */
    private Label dateHint() {
        Label hint = new Label("ⓘ");
        hint.getStyleClass().add("column-hint");
        hint.setTooltip(new Tooltip("Дата создания по данным файловой системы. На некоторых носителях она может быть заменена другим временем."));
        return hint;
    }

    /**
     * Собирает сведения о выделенной строке, состояние экспорта и управление фоновой работой.
     * @return нижняя область окна
     */
    private VBox createFooter() {
        detailPath.setId("detail-path");
        detailPath.getStyleClass().add("detail-path");
        detailPath.setMaxWidth(Double.MAX_VALUE);
        detailInfo.setId("detail-info");
        detailInfo.getStyleClass().add("subtitle");
        detailInfo.setWrapText(true);
        VBox details = new VBox(5, detailPath, detailInfo);
        details.getStyleClass().add("details");
        progress.setPrefSize(16, 16);
        progress.setMaxSize(16, 16);
        progress.setId("loading-indicator");
        status.setId("status-label");
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, Priority.ALWAYS);
        cancel.setId("cancel-button");
        cancel.setOnAction(event -> cancelCurrentWork());
        HBox statusBar = new HBox(10, progress, status, cancel);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.setMinHeight(36);
        exportStatus.setId("export-status");
        exportStatus.setWrapText(true);
        exportStatus.getStyleClass().add("export-status");
        exportStatus.setVisible(false);
        exportStatus.managedProperty().bind(exportStatus.visibleProperty());
        VBox footer = new VBox(14, details, exportStatus, statusBar);
        footer.setPadding(new Insets(16, 26, 18, 26));
        updateBusyState();
        return footer;
    }

    /** Открывает системный выбор каталога и передаёт выбранный путь на загрузку. */
    private void chooseDirectory() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Выберите папку для просмотра");
        File chosen = chooser.showDialog(stage);
        if (chosen != null) openDirectory(chosen.toPath());
    }

    /** Проверяет введённый путь и сообщает о пустом вводе или синтаксической ошибке. */
    private void openTypedPath() {
        String value = pathField.getText().strip();
        if (value.isEmpty()) {
            notifyUser("Введите путь или выберите папку", true);
            return;
        }
        try {
            openDirectory(Path.of(value));
        } catch (InvalidPathException error) {
            notifyUser("Путь содержит недопустимые символы", true);
        }
    }

    /**
     * Загружает один уровень нового корня. Обработчики обновляют окно только для текущего запроса.
     * @param path путь к открываемой папке
     */
    private void openDirectory(Path path) {
        long request = ++generation;
        clearAnalysis();
        cancelTasks();
        Path normalized = path.toAbsolutePath().normalize();
        LOG.info("Открытие папки: {}", normalized);
        pathField.setText(normalized.toString());
        location.setText(normalized.toString());
        location.setTooltip(new Tooltip(normalized.toString()));
        summary.setText("Чтение содержимого выбранной папки…");
        tree.setRoot(null);
        tree.setPlaceholder(new Label("Загрузка папки…"));
        refresh.setDisable(true);
        showDetails(null);
        notifyUser("Открываю папку…", false);
        Task<DirectoryListing> task = listingTask(normalized);
        task.setOnSucceeded(event -> {
            finish(task);
            if (request != generation) return;
            DirectoryListing listing = task.getValue();
            DirectoryTreeItem root = createItem(listing.directory(), request);
            fill(root, listing);
            tree.setRoot(root);
            root.setExpanded(true);
            tree.getSelectionModel().select(root);
            refresh.setDisable(false);
            summary.setText(rootSummary(listing));
            notifyUser("Папка открыта. Раскрывайте вложенные каталоги стрелками", false);
        });
        task.setOnFailed(event -> {
            finish(task);
            if (request != generation) return;
            LOG.warn("Не удалось открыть папку {}", normalized, task.getException());
            tree.setPlaceholder(new Label("Не удалось открыть папку"));
            summary.setText("Проверьте путь и права доступа");
            notifyUser(readableError(task.getException()), true);
        });
        task.setOnCancelled(event -> {
            finish(task);
            if (request != generation) return;
            tree.setPlaceholder(new Label("Загрузка отменена"));
            summary.setText("Можно открыть эту папку ещё раз или выбрать другую");
            notifyUser("Загрузка отменена", false);
        });
        submit(task);
    }

    /**
     * Создаёт строку, которая при раскрытии берёт потомков из снимка или загружает их в фоне.
     * @param entry сведения об объекте
     * @param request номер запроса открытия корня
     * @return строка дерева
     */
    private DirectoryTreeItem createItem(FileEntry entry, long request) {
        DirectoryTreeItem item = new DirectoryTreeItem(entry, request);
        if (analysisResult != null) item.setScanNode(analysisResult.nodes().get(entry.path()));
        item.expandedProperty().addListener((property, before, expanded) -> {
            if (expanded && !item.isLoaded() && item.task() == null) {
                if (item.scanNode() != null) fillFromAnalysis(item);
                else loadChildren(item);
            }
        });
        return item;
    }

    /**
     * Загружает один уровень папки. При получении ответа проверяет, что строка и её задача ещё актуальны.
     * @param item раскрываемая строка
     */
    private void loadChildren(DirectoryTreeItem item) {
        if (!isCurrent(item) || !item.getValue().isDirectory()) return;
        Task<DirectoryListing> task = listingTask(item.getValue().path());
        item.setTask(task);
        item.statusProperty().set("Загрузка…");
        item.getChildren().setAll(java.util.List.of(new TreeItem<>()));
        notifyUser("Открываю «" + item.getValue().name() + "»…", false);
        task.setOnSucceeded(event -> {
            finish(task);
            if (!isCurrent(item) || item.task() != task) return;
            item.setTask(null);
            fill(item, task.getValue());
            if (item == tree.getRoot()) summary.setText(rootSummary(task.getValue()));
            showDetails(tree.getSelectionModel().getSelectedItem());
            notifyUser("Папка «" + item.getValue().name() + "» загружена", false);
        });
        task.setOnFailed(event -> completeChildError(item, task, readableError(task.getException()), true));
        task.setOnCancelled(event -> completeChildError(item, task, "Загрузка отменена", false));
        submit(task);
    }

    /**
     * Завершает неудавшуюся или отменённую загрузку и оставляет папку доступной для повторного чтения.
     * @param item строка папки
     * @param task завершившаяся загрузка
     * @param message причина остановки
     * @param error выделять ли сообщение как ошибку
     */
    private void completeChildError(DirectoryTreeItem item, Task<DirectoryListing> task,
                                    String message, boolean error) {
        finish(task);
        if (!isCurrent(item) || item.task() != task) return;
        item.setTask(null);
        item.setLoaded(false);
        item.statusProperty().set(message);
        if (error) LOG.warn("Не удалось загрузить папку {}: {}", item.getValue().path(), message, task.getException());
        showDetails(tree.getSelectionModel().getSelectedItem());
        notifyUser(message + ". Для повторной попытки нажмите «Обновить»", error);
    }

    /**
     * Заменяет дочерние строки данными чтения одного уровня и отмечает папку загруженной.
     * @param item обновляемая строка
     * @param listing свойства каталога и список его прямых потомков
     */
    private void fill(DirectoryTreeItem item, DirectoryListing listing) {
        item.setValue(listing.directory());
        item.getChildren().setAll(listing.entries().stream()
                .map(entry -> createItem(entry, item.generation())).toList());
        item.setLoaded(true);
        item.statusProperty().set(listing.directory().hasIssue() ? listing.directory().message()
                : "Объектов: " + listing.entries().size());
    }

    /**
     * Обновляет папку текущего выделения. При наличии снимка или активного анализа заново открывает корень.
     */
    private void refreshSelection() {
        if ((analysisResult != null || analysisTask != null) && tree.getRoot() != null) {
            openDirectory(tree.getRoot().getValue().path());
            return;
        }
        TreeItem<FileEntry> selected = tree.getSelectionModel().getSelectedItem();
        if (selected == null || selected.getValue() == null) selected = tree.getRoot();
        if (selected != null && !selected.getValue().isDirectory()) selected = selected.getParent();
        if (!(selected instanceof DirectoryTreeItem item)) return;
        Task<DirectoryListing> previous = item.task();
        item.setTask(null);
        if (previous != null) previous.cancel(true);
        item.setLoaded(false);
        item.setExpanded(true);
        if (item.task() == null) loadChildren(item);
    }

    /**
     * Проверяет номер запроса и принадлежность строки текущему дереву.
     * @param item строка, которую собирается изменить фоновая задача
     * @return можно ли обновить строку
     */
    private boolean isCurrent(DirectoryTreeItem item) {
        if (item.generation() != generation) return false;
        TreeItem<FileEntry> ancestor = item;
        while (ancestor.getParent() != null) ancestor = ancestor.getParent();
        return ancestor == tree.getRoot();
    }

    /**
     * Создаёт задачу чтения одного уровня для фонового исполнителя.
     * @param path каталог для чтения
     * @return ещё не запущенная задача
     */
    private Task<DirectoryListing> listingTask(Path path) {
        return new Task<>() {
            /**
             * Читает атрибуты каталога и его прямых потомков.
             * @return сведения об одном уровне
             * @throws Exception если каталог нельзя прочитать
             */
            @Override
            protected DirectoryListing call() throws Exception {
                return directories.list(path);
            }
        };
    }

    /**
     * Регистрирует загрузку или расчёт, обновляет индикатор и передаёт задачу исполнителю.
     * @param task задача фоновой обработки
     */
    private void submit(Task<?> task) {
        activeTasks.add(task);
        updateBusyState();
        executor.submit(task);
    }

    /**
     * Снимает завершившуюся задачу с учёта и обновляет доступность действий.
     * @param task обработанная задача
     */
    private void finish(Task<?> task) {
        activeTasks.remove(task);
        updateBusyState();
    }

    /** Запрашивает прерывание всех зарегистрированных фоновых задач окна. */
    private void cancelTasks() {
        new ArrayList<>(activeTasks).forEach(task -> task.cancel(true));
    }

    /** Настраивает индикатор, действие кнопки отмены и доступность операций со снимком. */
    private void updateBusyState() {
        boolean busy = !activeTasks.isEmpty();
        progress.setVisible(busy);
        progress.setManaged(busy);
        cancel.setVisible(busy);
        cancel.setManaged(busy);
        cancel.setText(analysisTask != null ? "Остановить анализ"
                : largestTask != null ? "Отменить подготовку" : "Отменить загрузку");
        cancel.setDisable(analysisTask != null && analysisTask.isStopRequested());
        scan.setDisable(tree.getRoot() == null || analysisTask != null);
        largest.setDisable(analysisResult == null || analysisTask != null || largestTask != null);
        search.setDisable(analysisResult == null || analysisTask != null);
        export.setDisable(analysisResult == null || analysisTask != null || exportTask != null);
    }

    /**
     * Показывает свойства выбранного объекта, результаты его анализа или причину ошибки чтения.
     * @param selected выделенная строка либо {@code null}
     */
    private void showDetails(TreeItem<FileEntry> selected) {
        if (selected == null || selected.getValue() == null) {
            detailPath.setText("Ничего не выбрано");
            detailPath.setTooltip(null);
            detailInfo.setText("Раскройте папку стрелкой слева от её имени");
            return;
        }
        FileEntry entry = selected.getValue();
        detailPath.setText(entry.path().toString());
        detailPath.setTooltip(new Tooltip(entry.path().toString()));
        String explanation = switch (entry.type()) {
            case DIRECTORY -> "Для подсчёта размера содержимого нажмите «Анализировать»";
            case SYMBOLIC_LINK -> "Цель ссылки не раскрывается и её размер не прибавляется";
            case FILE -> "Логический размер: " + entry.sizeBytes() + " байт";
            default -> "";
        };
        if (entry.hasIssue()) explanation = entry.message();
        if (analysisResult != null && selected instanceof DirectoryTreeItem item && item.scanNode() != null) {
            explanation = entry.isDirectory() ? ScanPresentation.details(analysisResult, item.scanNode())
                    : explanation + "\n" + ScanPresentation.allocationDetails(analysisResult, entry.path());
        }
        if (selected instanceof DirectoryTreeItem item && entry.isDirectory()
                && item.scanNode() == null && !item.isLoaded() && !item.statusProperty().get().isBlank()) {
            explanation = item.statusProperty().get();
        }
        detailInfo.setText(FilePresentation.type(entry.type()) + (explanation.isBlank() ? "" : " · " + explanation));
    }

    /**
     * Берёт размер из анализа, если для строки он уже рассчитан, иначе из атрибутов объекта.
     * @param item строка дерева
     * @return логические байты или {@code null}, если размер неизвестен
     */
    private Long sizeOf(TreeItem<FileEntry> item) {
        if (item == null || item.getValue() == null) return null;
        if (item instanceof DirectoryTreeItem directory && directory.scanNode() != null) {
            return directory.scanNode().sizeBytes();
        }
        return item.getValue().sizeBytes();
    }

    /**
     * Получает числовое значение выделенного объёма из текущего снимка.
     * @param item строка дерева
     * @return выделенные байты или {@code null}, если объём неизвестен
     */
    private Long allocatedBytes(TreeItem<FileEntry> item) {
        if (analysisResult == null || !analysisResult.allocation().supported()
                || item == null || item.getValue() == null) return null;
        AllocationValue value = analysisResult.allocation().nodes().get(item.getValue().path());
        return value == null ? null : value.bytes();
    }

    /**
     * Запускает фоновый анализ открытого корня. При ошибке повторного анализа оставляет предыдущий снимок.
     */
    private void startAnalysis() {
        if (tree.getRoot() == null || analysisTask != null) return;
        Path root = tree.getRoot().getValue().path();
        cancelTasks();
        AnalysisTask task = new AnalysisTask(root);
        analysisTask = task;
        long request = generation;
        boolean replacing = analysisResult != null;
        scanSummary.setVisible(true);
        scanSummary.setText("Анализирую вложенные файлы и папки…");
        setIssuesVisible(false);
        notifyUser("Выполняется полный анализ выбранной папки", false);
        task.messageProperty().addListener((property, before, message) -> {
            if (isCurrentAnalysis(task, request)) {
                scanSummary.setText((replacing ? "В дереве — предыдущий результат. Новый анализ: " : "Анализ: ") + message);
            }
        });
        task.setOnSucceeded(event -> {
            if (!isCurrentAnalysis(task, request)) {
                finish(task);
                return;
            }
            analysisTask = null;
            finish(task);
            applyAnalysis(task.getValue());
        });
        task.setOnFailed(event -> {
            if (!isCurrentAnalysis(task, request)) {
                finish(task);
                return;
            }
            analysisTask = null;
            finish(task);
            LOG.error("Ошибка полного анализа {}", root, task.getException());
            scanSummary.setText(analysisResult == null ? "Анализ не выполнен"
                    : "Новый анализ не выполнен. Показан предыдущий снимок: " + ScanPresentation.summary(analysisResult));
            setIssuesVisible(analysisResult != null && !analysisResult.allIssues().isEmpty());
            notifyUser(readableError(task.getException()), true);
        });
        task.setOnCancelled(event -> {
            if (isCurrentAnalysis(task, request)) analysisTask = null;
            finish(task);
        });
        submit(task);
    }

    /**
     * Проверяет, что обработчик принадлежит активной задаче и текущему корню.
     * @param task задача анализа
     * @param request номер запроса открытия корня
     * @return можно ли использовать её ответ
     */
    private boolean isCurrentAnalysis(AnalysisTask task, long request) {
        return generation == request && analysisTask == task;
    }

    /**
     * Заменяет дерево актуальным снимком и показывает полноту логического и выделенного объёмов.
     * @param result снимок двухфазного анализа
     */
    private void applyAnalysis(ScanResult result) {
        analysisResult = result;
        DirectoryTreeItem root = createItem(result.rootNode().entry(), generation);
        fillFromAnalysis(root);
        tree.setRoot(root);
        root.setExpanded(true);
        tree.getSelectionModel().select(root);
        tree.sort();
        tree.refresh();
        summary.setText("В корне снимка: " + root.getChildren().size()
                + " объектов · для повторного чтения нажмите «Обновить»");
        scanSummary.setText(ScanPresentation.summary(result));
        scanSummary.setVisible(true);
        issues.setText("Проблемы (" + result.allIssues().size() + ")");
        setIssuesVisible(!result.allIssues().isEmpty());
        AllocationValue allocated = result.allocation().nodes().get(result.root());
        boolean blocksComplete = allocated != null && allocated.complete();
        String completion;
        if (result.cancelled()) {
            completion = result.rootNode().complete()
                    ? "Измерение блоков остановлено. Логический размер подсчитан полностью"
                    : "Анализ остановлен. Сохранена найденная часть дерева";
        } else if (!result.rootNode().complete()) {
            completion = "Анализ завершён с пропусками. Знак ≥ обозначает неполную сумму";
        } else if (!result.allocation().supported()) {
            completion = "Логический размер рассчитан. Измерение блоков ОС недоступно";
        } else {
            completion = blocksComplete ? "Анализ завершён. Логический и выделенный объёмы рассчитаны"
                    : "Логический размер рассчитан. Выделенный объём известен частично";
        }
        notifyUser(completion, !result.cancelled() && (!result.rootNode().complete()
                || result.allocation().supported() && !blocksComplete));
    }

    /**
     * Берёт прямых потомков строки из сохранённого снимка без чтения файловой системы.
     * @param item строка с рассчитанным узлом
     */
    private void fillFromAnalysis(DirectoryTreeItem item) {
        if (analysisResult == null || item.scanNode() == null) return;
        ScanNode node = item.scanNode();
        item.getChildren().setAll(node.children().stream()
                .map(path -> createItem(analysisResult.nodes().get(path).entry(), item.generation())).toList());
        item.setLoaded(true);
        item.statusProperty().set(ScanPresentation.status(node));
        tree.sort();
    }

    /**
     * Просит анализ вернуть собранный результат. Для остальных задач загрузки и расчёта запрашивает отмену.
     */
    private void cancelCurrentWork() {
        if (analysisTask == null) {
            cancelTasks();
            return;
        }
        analysisTask.requestStop();
        LOG.info("Пользователь запросил остановку анализа: {}", tree.getRoot().getValue().path());
        updateBusyState();
        notifyUser("Останавливаю анализ. Уже найденные данные будут сохранены", false);
    }

    /** Сбрасывает состояние анализа и отменяет расчёты, результат которых окно больше не ждёт. */
    private void clearAnalysis() {
        Task<List<ScanNode>> previousLargest = largestTask;
        largestTask = null;
        if (previousLargest != null) previousLargest.cancel(true);
        AnalysisTask previous = analysisTask;
        analysisTask = null;
        analysisResult = null;
        scanSummary.setVisible(false);
        setIssuesVisible(false);
        if (previous != null) {
            previous.requestStop();
            previous.cancel(true);
        }
        updateBusyState();
    }

    /**
     * Меняет видимость кнопки и её участие в компоновке панели.
     * @param visible надо ли показывать кнопку проблем
     */
    private void setIssuesVisible(boolean visible) {
        issues.setVisible(visible);
        issues.setManaged(visible);
    }

    /** Готовит в фоне список крупнейших файлов. Открывает его, пока исходный снимок остаётся текущим. */
    private void showLargest() {
        if (analysisResult == null || analysisTask != null || largestTask != null) return;
        ScanResult snapshot = analysisResult;
        long request = generation;
        Task<List<ScanNode>> task = new Task<>() {
            /**
             * Выбирает из снимка до десяти обычных файлов наибольшего логического размера.
             * @return готовые строки отчёта
             */
            @Override
            protected List<ScanNode> call() {
                return new LargestFilesService().find(snapshot, 10);
            }
        };
        largestTask = task;
        notifyUser("Готовлю список крупнейших файлов…", false);
        task.setOnSucceeded(event -> {
            boolean current = largestTask == task && generation == request && analysisResult == snapshot;
            if (largestTask == task) largestTask = null;
            finish(task);
            if (!current) return;
            LOG.info("Подготовлен список крупнейших файлов: корень={}, строк={}", snapshot.root(), task.getValue().size());
            notifyUser("Список крупнейших файлов готов", false);
            ReportDialogs.showLargest(stage, snapshot, task.getValue());
        });
        task.setOnFailed(event -> {
            boolean current = largestTask == task && generation == request && analysisResult == snapshot;
            if (largestTask == task) largestTask = null;
            finish(task);
            LOG.error("Не удалось подготовить крупнейшие файлы для {}", snapshot.root(), task.getException());
            if (current) notifyUser("Не удалось подготовить список. Подробности в журнале", true);
        });
        task.setOnCancelled(event -> {
            boolean current = largestTask == task && generation == request && analysisResult == snapshot;
            if (largestTask == task) largestTask = null;
            finish(task);
            if (current && analysisTask == null) notifyUser("Подготовка списка отменена", false);
        });
        submit(task);
    }

    /** Предлагает пользователю назначение CSV и запускает фоновое сохранение выбранного снимка. */
    private void chooseExport() {
        if (analysisResult == null || analysisTask != null || exportTask != null) return;
        Path selected = ReportDialogs.chooseCsv(stage, analysisResult);
        if (selected != null) exportSnapshot(selected);
    }

    /** Открывает поиск по захваченному снимку без повторного обхода папки. */
    private void showSearch() {
        if (analysisResult == null || analysisTask != null) return;
        SnapshotSearchDialog.show(stage, analysisResult);
    }

    /**
     * Сохраняет текущий снимок независимо от дальнейшей смены открытой папки.
     * Выбор назначения отделён от фоновой записи.
     * @param destination выбранный пользователем файл CSV
     */
    void exportSnapshot(Path destination) {
        if (closing || analysisResult == null || analysisTask != null || exportTask != null) return;
        ScanResult snapshot = analysisResult;
        Path target = destination.toAbsolutePath().normalize();
        Task<Path> task = new Task<>() {
            /**
             * Записывает захваченный снимок и журналирует результат независимо от смены корня.
             * @return путь к сохранённому CSV
             * @throws Exception если запись или перемещение не удались
             */
            @Override
            protected Path call() throws Exception {
                try {
                    new CsvExportService().export(snapshot, target);
                    LOG.info("CSV сохранён: снимок={}, файл={}, строк={}", snapshot.root(), target, snapshot.nodes().size());
                    return target;
                } catch (Exception error) {
                    LOG.error("Ошибка сохранения CSV для {} в {}", snapshot.root(), target, error);
                    throw error;
                }
            }
        };
        exportTask = task;
        setExportStatus("Сохраняю CSV: " + target + " · снимок: " + snapshot.root(), false);
        LOG.info("Запрошен экспорт CSV: снимок={}, файл={}", snapshot.root(), target);
        task.setOnSucceeded(event -> {
            if (exportTask == task) exportTask = null;
            if (closing) return;
            setExportStatus("CSV сохранён: " + task.getValue() + " · снимок: " + snapshot.root(), false);
            updateBusyState();
        });
        task.setOnFailed(event -> {
            if (exportTask == task) exportTask = null;
            if (closing) return;
            setExportStatus("CSV не сохранён: " + exportError(task.getException()) + ". Назначение: " + target, true);
            updateBusyState();
        });
        exportExecutor.submit(task);
        updateBusyState();
    }

    /**
     * Показывает сообщение об экспорте и выделяет ошибки.
     * @param text сообщение для окна
     * @param error является ли сообщение ошибкой
     */
    private void setExportStatus(String text, boolean error) {
        exportStatus.setText(text);
        exportStatus.setTooltip(new Tooltip(text));
        exportStatus.setVisible(true);
        exportStatus.getStyleClass().remove("export-error");
        if (error) exportStatus.getStyleClass().add("export-error");
    }

    /**
     * Преобразует причину сбоя записи в короткое сообщение для окна.
     * @param error ошибка фонового экспорта
     * @return пояснение для пользователя
     */
    private String exportError(Throwable error) {
        if (error instanceof AccessDeniedException || error instanceof SecurityException) return "нет прав на запись";
        if (error instanceof NoSuchFileException) return "папка назначения больше не существует";
        if (error instanceof IOException && error.getMessage() != null) return error.getMessage();
        return "подробности записаны в журнале";
    }

    /** Открывает таблицу с путями и причинами проблем обхода и измерения блоков. */
    private void showIssues() {
        if (analysisResult == null || analysisResult.allIssues().isEmpty()) return;
        List<ScanIssue> messages = analysisResult.allIssues();
        TableView<ScanIssue> table = new TableView<>(FXCollections.observableArrayList(messages));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        TableColumn<ScanIssue, String> path = new TableColumn<>("Объект");
        path.setPrefWidth(470);
        path.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().path().toString()));
        TableColumn<ScanIssue, String> reason = new TableColumn<>("Причина");
        reason.setPrefWidth(270);
        reason.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().message()));
        table.getColumns().add(path);
        table.getColumns().add(reason);
        Label explanation = new Label("Ошибки обхода, свойств и измерения блоков ОС. Полнота каждого размера отмечена отдельно знаком ≥.");
        explanation.setWrapText(true);
        VBox content = new VBox(12, explanation, table);
        content.setPrefSize(760, 400);
        VBox.setVgrow(table, Priority.ALWAYS);
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle("Проблемы при анализе");
        dialog.setHeaderText("Не удалось прочитать часть данных: " + messages.size());
        dialog.setResizable(true);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.showAndWait();
    }

    /**
     * Подсчитывает объекты, обычные файлы и папки на одном уровне корня.
     * @param listing результат чтения корня
     * @return текст сводки над деревом
     */
    private String rootSummary(DirectoryListing listing) {
        long files = listing.entries().stream().filter(entry -> entry.type() == ru.coursework.catalog.model.EntryType.FILE).count();
        long folders = listing.entries().stream().filter(FileEntry::isDirectory).count();
        return "В открытой папке: " + listing.entries().size() + " объектов · файлов: " + files + " · папок: " + folders;
    }

    /**
     * Обновляет строку состояния и стиль сообщения.
     * @param text сообщение
     * @param error выделять ли сообщение как ошибку
     */
    private void notifyUser(String text, boolean error) {
        status.setText(text);
        status.getStyleClass().remove("error-status");
        if (error) status.getStyleClass().add("error-status");
    }

    /**
     * Объясняет распространённые причины отказа при открытии или чтении каталога.
     * @param error причина отказа
     * @return короткое пояснение для окна
     */
    private String readableError(Throwable error) {
        if (error instanceof AccessDeniedException || error instanceof SecurityException) return "Нет доступа к папке";
        if (error instanceof NoSuchFileException) return "Папка больше не существует или путь указан неверно";
        if (error instanceof NotDirectoryException) return "Этот путь не является папкой или указывает на ссылку";
        return "Не удалось прочитать папку";
    }

    /** Останавливает принадлежащие окну фоновые задачи. */
    @Override
    public void stop() {
        closing = true;
        LOG.info("Закрытие окна Каталога; запрошенное сохранение CSV может завершиться в фоне");
        generation++;
        clearAnalysis();
        cancelTasks();
        executor.shutdownNow();
        exportExecutor.shutdown();
    }
}
