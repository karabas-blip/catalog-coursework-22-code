package ru.coursework.catalog.service;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.coursework.catalog.model.AllocationReport;
import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Измеряет собственные блоки объектов и складывает суммы каталогов снизу вверх.
 * Символические ссылки и специальные объекты не входят в сумму. Размер каталога
 * включает его собственные блоки. Жёсткие ссылки и клоны считаются по каждому
 * имени; результат не является оценкой освобождаемого места.
 */
public final class AllocatedSpaceService {
    private static final Logger LOG = LogManager.getLogger(AllocatedSpaceService.class);
    private final Reader reader;

    /** Создаёт измеритель для текущей операционной системы. */
    public AllocatedSpaceService() {
        this(new MacAllocatedSpaceReader());
    }

    /**
     * Подключает источник собственных блоков отдельно от алгоритма суммирования.
     *
     * @param reader источник измерений файлов и каталогов
     */
    public AllocatedSpaceService(Reader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    /**
     * Измеряет только пути уже полученного логического снимка.
     * Неизвестная часть суммы остаётся неизвестной, а подтверждённая часть
     * каталога сохраняется как нижний предел. Отмена возвращает частичный отчёт.
     *
     * @param logical логический снимок каталога
     * @param cancelled сигнал остановки
     * @param progress получатель коротких сообщений о ходе работы
     * @return независимый отчёт о выделенных блоках
     */
    public AllocationReport measure(ScanResult logical, BooleanSupplier cancelled,
                                    Consumer<String> progress) {
        Objects.requireNonNull(logical, "logical");
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(progress, "progress");
        long started = System.nanoTime();
        LOG.info("Начато измерение занятого места: корень={}, объектов={}",
                logical.root(), logical.nodes().size());
        List<ScanNode> measurable = logical.nodes().values().stream()
                .filter(node -> node.entry().type() == EntryType.FILE
                        || node.entry().type() == EntryType.DIRECTORY)
                .toList();
        ReadResult read = reader.read(measurable, cancelled, progress);
        boolean stopped = logical.cancelled() || read.cancelled() || stopRequested(cancelled);
        if (!read.supported()) {
            return logResult(logical.root(), new AllocationReport(false, stopped, Map.of(), read.issues(),
                    elapsed(started), read.note()));
        }

        List<ScanIssue> issues = new ArrayList<>(read.issues());
        Map<Path, AllocationValue> calculated = new LinkedHashMap<>();
        // Дочерний путь всегда глубже родительского; рекурсия не нужна даже
        // для очень глубокой иерархии. Порядок исходной Map несущественен.
        List<ScanNode> bottomUp = new ArrayList<>(logical.nodes().values());
        bottomUp.sort(Comparator.comparingInt((ScanNode node) ->
                node.entry().path().getNameCount()).reversed());
        for (ScanNode node : bottomUp) {
            Path path = node.entry().path();
            EntryType type = node.entry().type();
            if (type != EntryType.FILE && type != EntryType.DIRECTORY) continue;
            Long own = read.ownBytes().get(path);
            if (type != EntryType.DIRECTORY) {
                calculated.put(path, new AllocationValue(own,
                        own != null && node.complete() && type == EntryType.FILE));
                continue;
            }

            Long sum = own;
            boolean complete = own != null && node.complete();
            boolean overflow = false;
            for (Path childPath : node.children()) {
                ScanNode child = logical.nodes().get(childPath);
                if (child != null && (child.entry().type() == EntryType.SYMBOLIC_LINK
                        || child.entry().type() == EntryType.OTHER)) continue;
                AllocationValue value = calculated.get(childPath);
                if (value == null || !value.complete()) complete = false;
                if (value == null || value.bytes() == null) continue;
                if (sum == null) sum = value.bytes();
                else if (Long.MAX_VALUE - sum < value.bytes()) {
                    sum = Long.MAX_VALUE;
                    overflow = true;
                    complete = false;
                } else sum += value.bytes();
            }
            if (overflow) {
                issues.add(new ScanIssue(path,
                        "Сумма занятого места превышает диапазон long; сохранён нижний предел."));
            }
            calculated.put(path, new AllocationValue(sum, complete));
        }
        Map<Path, AllocationValue> ordered = new LinkedHashMap<>();
        logical.nodes().keySet().forEach(path -> {
            if (calculated.containsKey(path)) ordered.put(path, calculated.get(path));
        });
        // Отмена могла поступить во время свёртки. Известные размеры уже
        // сохранены; меняем только общий признак остановки, не теряя их.
        stopped = stopped || stopRequested(cancelled);
        return logResult(logical.root(),
                new AllocationReport(true, stopped, ordered, issues, elapsed(started), read.note()));
    }

    /**
     * Записывает итог измерения и отдельное предупреждение при наличии проблем.
     * @param root проанализированный корень
     * @param report итог измерения блоков
     * @return исходный отчёт
     */
    private static AllocationReport logResult(Path root, AllocationReport report) {
        if (!report.issues().isEmpty()) {
            LOG.warn("Измерение занятого места содержит проблемы: корень={}, проблем={}",
                    root, report.issues().size());
        }
        LOG.info("Измерение занятого места: корень={}, поддерживается={}, остановлено={}, "
                        + "объектов={}, проблем={}, длительностьМс={}",
                root, report.supported(), report.cancelled(), report.nodes().size(),
                report.issues().size(), report.elapsedMillis());
        return report;
    }

    /**
     * Переводит интервал монотонного таймера в неотрицательные миллисекунды.
     * @param started отметка начала в наносекундах
     * @return прошедшее время в миллисекундах
     */
    private static long elapsed(long started) {
        return Math.max(0, (System.nanoTime() - started) / 1_000_000);
    }

    /**
     * Проверяет прерывание потока и сигнал кооперативной остановки.
     * @param cancelled источник запроса остановки
     * @return поступил ли запрос
     */
    static boolean stopRequested(BooleanSupplier cancelled) {
        return Thread.currentThread().isInterrupted() || cancelled.getAsBoolean();
    }

    /** Источник собственных блоков без суммирования дочерних объектов. */
    @FunctionalInterface
    public interface Reader {
        /**
         * Читает собственные размеры обычных файлов и каталогов.
         *
         * @param nodes только файлы и каталоги логического снимка
         * @param cancelled сигнал отмены
         * @param progress получатель сообщений
         * @return собственные измеренные байты; отсутствующий ключ неизвестен
         */
        ReadResult read(List<ScanNode> nodes, BooleanSupplier cancelled, Consumer<String> progress);
    }

    /**
     * Результат источника до суммирования каталогов.
     *
     * @param supported доступность источника
     * @param cancelled признак остановки
     * @param ownBytes собственные выделенные байты каждого измеренного объекта
     * @param issues ошибки чтения
     * @param note пояснение способа измерения
     */
    public record ReadResult(boolean supported, boolean cancelled, Map<Path, Long> ownBytes,
                             List<ScanIssue> issues, String note) {
        /**
         * Копирует и проверяет собственные размеры.
         *
         * @param supported доступность источника
         * @param cancelled признак остановки
         * @param ownBytes собственные байты
         * @param issues ошибки
         * @param note пояснение
         */
        public ReadResult {
            Map<Path, Long> copy = new LinkedHashMap<>();
            Objects.requireNonNull(ownBytes, "ownBytes").forEach((path, bytes) -> {
                if (bytes == null || bytes < 0) {
                    throw new IllegalArgumentException("Измеренные байты должны быть неотрицательными");
                }
                copy.put(Objects.requireNonNull(path, "path").toAbsolutePath().normalize(), bytes);
            });
            ownBytes = Collections.unmodifiableMap(copy);
            issues = List.copyOf(issues);
            note = Objects.requireNonNull(note, "note");
        }
    }
}
