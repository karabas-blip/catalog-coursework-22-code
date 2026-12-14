package ru.coursework.catalog.ui;

import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.ScanResult;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

/** Небольшие окна отчётов и выбор файла сохранения. */
public final class ReportDialogs {
    /** Закрывает создание экземпляров класса, который открывает диалоги статическими методами. */
    private ReportDialogs() {
    }

    /**
     * Показывает крупнейшие обычные файлы захваченного снимка.
     * @param owner главное окно
     * @param result полный либо частичный снимок
     * @param files уже рассчитанный список файлов
     */
    public static void showLargest(Stage owner, ScanResult result, List<ScanNode> files) {
        boolean logicalIncomplete = !result.rootNode().complete()
                || result.cancelled() && !result.allocation().cancelled();
        String explanation = logicalIncomplete
                ? "Логический обход неполный. Список составлен только среди найденных файлов."
                : "Обычные файлы с наибольшим логическим размером в выбранном корне.";
        Label note = new Label(explanation + " Выделенные блоки ОС показаны отдельно и не влияют на порядок."
                + (result.allocation().cancelled() ? " Измерение блоков ОС остановлено." : ""));
        note.setId("largest-note");
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        note.setMaxWidth(Double.MAX_VALUE);
        TableView<ScanNode> table = largestTable(result, files);
        VBox content = new VBox(12, note, table);
        content.setPrefSize(800, 420);
        VBox.setVgrow(table, Priority.ALWAYS);
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle("10 крупнейших файлов");
        dialog.setHeaderText(result.root().toString());
        dialog.getDialogPane().setId("largest-dialog");
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.setResizable(true);
        dialog.showAndWait();
    }

    /**
     * Строит таблицу крупнейших файлов и сохраняет размеры числами для сортировки.
     * @param result снимок с данными о блоках
     * @param files отобранные файлы
     * @return таблица отчёта
     */
    private static TableView<ScanNode> largestTable(ScanResult result, List<ScanNode> files) {
        TableView<ScanNode> table = new TableView<>(FXCollections.observableArrayList(files));
        table.setId("largest-table");
        table.setPlaceholder(new Label("В снимке нет обычных файлов с известным размером"));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        TableColumn<ScanNode, String> name = new TableColumn<>("Имя");
        name.setPrefWidth(220);
        name.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().entry().name()));
        name.setCellFactory(ignored -> textCell());
        TableColumn<ScanNode, Long> size = new TableColumn<>("Логический");
        size.setPrefWidth(120);
        size.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(data.getValue().sizeBytes()));
        size.setCellFactory(ignored -> new TableCell<>() {
            /**
             * Показывает логический размер и его значение в байтах во всплывающей подсказке.
             * @param bytes число байтов
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(Long bytes, boolean empty) {
                super.updateItem(bytes, empty);
                setText(empty ? null : FilePresentation.size(bytes));
                setTooltip(empty || bytes == null ? null : new Tooltip(bytes + " байт"));
            }
        });
        TableColumn<ScanNode, String> path = new TableColumn<>("Относительный путь");
        path.setPrefWidth(450);
        path.setCellValueFactory(data -> new ReadOnlyStringWrapper(
                result.root().relativize(data.getValue().entry().path()).toString()));
        path.setCellFactory(ignored -> textCell());
        TableColumn<ScanNode, Long> allocated = new TableColumn<>("На диске");
        allocated.setPrefWidth(140);
        allocated.setCellValueFactory(data -> {
            AllocationValue value = result.allocation().nodes().get(data.getValue().entry().path());
            return new ReadOnlyObjectWrapper<>(result.allocation().supported() && value != null ? value.bytes() : null);
        });
        allocated.setCellFactory(ignored -> new TableCell<>() {
            {
                indexProperty().addListener((property, before, current) -> renderAllocation());
            }

            /**
             * Перерисовывает значение блоков после смены строки таблицы.
             * @param bytes выделенный объём в байтах
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(Long bytes, boolean empty) {
                super.updateItem(bytes, empty);
                renderAllocation();
            }

            /** Показывает измеренный объём и его полноту для файла текущей строки. */
            private void renderAllocation() {
                int index = getIndex();
                if (isEmpty() || index < 0 || index >= table.getItems().size()) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                Path entryPath = table.getItems().get(index).entry().path();
                setText(ScanPresentation.allocatedSize(result, entryPath));
                Tooltip tooltip = new Tooltip(ScanPresentation.allocationDetails(result, entryPath));
                tooltip.setWrapText(true);
                tooltip.setMaxWidth(460);
                setTooltip(tooltip);
            }
        });
        table.getColumns().add(name);
        table.getColumns().add(size);
        table.getColumns().add(path);
        table.getColumns().add(allocated);
        return table;
    }

    /**
     * Создаёт ячейку, которая показывает невидимые переносы строки и полный текст в подсказке.
     * @return ячейка для имени или пути
     */
    private static TableCell<ScanNode, String> textCell() {
        return new TableCell<>() {
            /**
             * Заменяет переносы условными обозначениями, сохраняя исходное значение в подсказке.
             * @param value исходный текст
             * @param empty пуста ли ячейка
             */
            @Override
            protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? null : value.replace("\r", "␍").replace("\n", "↵"));
                setTooltip(empty || value == null ? null : new Tooltip(value));
            }
        };
    }

    /**
     * Открывает системный диалог; отмена не создаёт файл.
     * @param owner главное окно
     * @param result снимок, для которого предлагается имя CSV
     * @return выбранный путь или {@code null} при отмене
     */
    public static Path chooseCsv(Stage owner, ScanResult result) {
        Path name = result.root().getFileName();
        String suffix = name == null ? "корень" : name.toString();
        suffix = suffix.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]", "_");
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Экспорт анализа в CSV");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV (*.csv)", "*.csv"));
        chooser.setInitialFileName("Каталог-" + suffix + ".csv");
        File selected = chooser.showSaveDialog(owner);
        return selected == null ? null : selected.toPath();
    }
}
