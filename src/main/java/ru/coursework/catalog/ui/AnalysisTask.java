package ru.coursework.catalog.ui;

import javafx.concurrent.Task;
import ru.coursework.catalog.model.AllocationReport;
import ru.coursework.catalog.model.ScanResult;
import ru.coursework.catalog.service.AllocatedSpaceService;
import ru.coursework.catalog.service.ScanService;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Фоновый анализ с мягкой остановкой, сохраняющей найденную часть результата. */
public final class AnalysisTask extends Task<ScanResult> {
    private final Path root;
    private final AtomicBoolean stopRequested = new AtomicBoolean();

    /**
     * Запоминает корень для отдельного фонового обхода.
     * @param root выбранная папка
     */
    public AnalysisTask(Path root) {
        this.root = root;
    }

    /** Запрашивает остановку без потери частичного значения Task. */
    public void requestStop() {
        stopRequested.set(true);
    }

    /**
     * Позволяет отключить повторное нажатие кнопки остановки.
     * @return поступил ли запрос остановки
     */
    public boolean isStopRequested() {
        return stopRequested.get();
    }

    /**
     * Выполняет логический обход, затем измеряет блоки, если первая фаза не остановлена.
     * @return снимок с доступными результатами обеих фаз
     * @throws Exception если анализ не удалось выполнить
     */
    @Override
    protected ScanResult call() throws Exception {
        ScanResult logical = new ScanService().scan(root, stopRequested::get, progress -> updateMessage(
                "Файлов: " + progress.fileCount() + " · папок: " + progress.directoryCount()
                        + " · найдено: " + FilePresentation.size(progress.knownBytes())
                        + " · проблем: " + progress.issueCount()));
        if (logical.cancelled() || stopRequested.get()) {
            return logical.withAllocation(new AllocationReport(false, true, Map.of(), List.of(), 0,
                    "Измерение блоков ОС не начато: анализ остановлен"));
        }
        updateMessage("Измерение выделенных блоков ОС…");
        return logical.withAllocation(new AllocatedSpaceService().measure(
                logical, stopRequested::get, this::updateMessage));
    }
}
