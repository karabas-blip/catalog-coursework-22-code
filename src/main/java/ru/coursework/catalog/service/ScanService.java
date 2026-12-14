package ru.coursework.catalog.service;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.FileEntry;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanProgress;
import ru.coursework.catalog.model.ScanResult;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Полностью обходит выбранный каталог и суммирует логические размеры файлов.
 * Символические ссылки не раскрываются. Жёсткие ссылки считаются по каждому
 * имени: результат не обещает уникальный или освобождаемый объём APFS.
 * Экземпляр не хранит состояние между вызовами и не зависит от JavaFX.
 */
public final class ScanService {
    private static final Logger LOG = LogManager.getLogger(ScanService.class);
    private static final long PROGRESS_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private static final long PROGRESS_ENTRY_INTERVAL = 128;

    /** Создаёт сервис рекурсивного анализа стандартной файловой системы. */
    public ScanService() {
    }

    /**
     * Анализирует каталог и возвращает снимок, включая доступную часть при отмене.
     * Вложенные ошибки сохраняются в результате. Ошибка самого корня передаётся
     * вызывающему коду, чтобы не выдавать недоступную папку за пустую.
     *
     * @param path выбранный каталог
     * @param cancelled запрос кооперативной отмены
     * @param progress получатель редких уведомлений о ходе обхода
     * @return полный либо частичный неизменяемый снимок
     * @throws IOException если выбранный корень нельзя прочитать
     */
    public ScanResult scan(Path path, BooleanSupplier cancelled,
                           Consumer<ScanProgress> progress) throws IOException {
        Path root = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(progress, "progress");
        long started = System.nanoTime();
        LOG.info("Начат анализ каталога: {}", root);
        try {
            BasicFileAttributes rootAttributes = validateRoot(root);
            ScanContext context = new ScanContext(root, cancelled, progress);
            context.add(root, rootAttributes);
            context.publish(root, true);
            if (!context.shouldStop()) {
                try {
                    Files.walkFileTree(root, context);
                } catch (SecurityException error) {
                    throw accessDenied(root, error);
                }
            }
            Map<Path, ScanNode> result = context.finishNodes();
            context.publish(context.current, true);
            long elapsed = Math.max(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            ScanResult scan = new ScanResult(root, result, context.issues, context.stopped, elapsed);
            LOG.info("Анализ {}: корень={}, байт={}, файлов={}, папок={}, полный={}, проблем={}, длительностьМс={}",
                    scan.cancelled() ? "остановлен" : "завершён", root, scan.rootNode().sizeBytes(),
                    scan.rootNode().fileCount(), scan.rootNode().directoryCount(),
                    scan.rootNode().complete(), scan.issues().size(), elapsed);
            return scan;
        } catch (IOException | RuntimeException error) {
            LOG.error("Анализ каталога " + root + " завершился ошибкой", error);
            throw error;
        }
    }

    /**
     * Проверяет тип корня и возможность открыть его содержимое до начала обхода.
     * @param root абсолютный путь корня
     * @return атрибуты самого каталога
     * @throws IOException если корень недоступен либо имеет другой тип
     */
    private static BasicFileAttributes validateRoot(Path root) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                    root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory()) throw new NotDirectoryException(root.toString());
            try (DirectoryStream<Path> ignored = Files.newDirectoryStream(root)) {
                return attributes;
            }
        } catch (SecurityException error) {
            throw accessDenied(root, error);
        }
    }

    /**
     * Представляет отказ проверки прав как ошибку доступа к указанному пути.
     * @param path объект файловой системы
     * @param cause исключение проверки прав
     * @return ошибка доступа с исходной причиной
     */
    private static AccessDeniedException accessDenied(Path path, SecurityException cause) {
        AccessDeniedException error = new AccessDeniedException(path.toString());
        error.initCause(cause);
        return error;
    }

    /**
     * Классифицирует объект по атрибутам, прочитанным без перехода по ссылке.
     * @param attributes атрибуты объекта
     * @return тип узла снимка
     */
    private static EntryType typeOf(BasicFileAttributes attributes) {
        if (attributes.isSymbolicLink()) return EntryType.SYMBOLIC_LINK;
        if (attributes.isDirectory()) return EntryType.DIRECTORY;
        if (attributes.isRegularFile()) return EntryType.FILE;
        return EntryType.OTHER;
    }

    /**
     * Готовит краткую причину пропуска объекта при обходе.
     * @param error ошибка чтения
     * @return пояснение для списка проблем
     */
    private static String failureMessage(Exception error) {
        if (error instanceof AccessDeniedException || error instanceof SecurityException) return "Нет доступа";
        if (error instanceof NoSuchFileException) return "Объект больше не существует";
        return "Не удалось прочитать объект";
    }

    /** Состояние узла во время обхода и перед свёрткой дочерних размеров. */
    private static final class MutableNode {
        private final FileEntry entry;
        private final List<Path> children = new ArrayList<>();
        private boolean directoryFinished;
        private boolean failed;
        private boolean overflow;

        /**
         * Регистрирует свойства объекта. Для каталога признак окончания чтения устанавливается после обхода детей.
         * @param entry свойства найденного объекта
         */
        private MutableNode(FileEntry entry) {
            this.entry = entry;
            directoryFinished = !entry.isDirectory();
        }
    }

    /**
     * Посетитель дерева, который хранит порядок обхода, прогресс и причины пропусков до построения снимка.
     */
    private static final class ScanContext extends SimpleFileVisitor<Path> {
        private final Path root;
        private final BooleanSupplier cancellation;
        private final Consumer<ScanProgress> progress;
        private final Map<Path, MutableNode> nodes = new LinkedHashMap<>();
        private final List<ScanIssue> issues = new ArrayList<>();
        private Path current;
        private long files;
        private long directories;
        private long bytes;
        private long visited;
        private long lastPublishedEntries;
        private long lastPublishedNanos;
        private boolean stopped;

        /**
         * Начинает обход с пустыми счётчиками и корневым путём.
         * @param root выбранный каталог
         * @param cancellation источник сигнала остановки
         * @param progress получатель сведений о ходе обхода
         */
        private ScanContext(Path root, BooleanSupplier cancellation, Consumer<ScanProgress> progress) {
            this.root = root;
            this.current = root;
            this.cancellation = cancellation;
            this.progress = progress;
        }

        /**
         * Регистрирует папку до её потомков и проверяет запрос остановки.
         * @param directory посещаемая папка
         * @param attributes уже прочитанные атрибуты
         * @return решение о продолжении обхода
         * @throws IOException если папку нельзя привязать к дереву
         */
        @Override
        public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
            if (shouldStop()) return FileVisitResult.TERMINATE;
            add(directory, attributes);
            publish(directory, false);
            return shouldStop() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
        }

        /**
         * Добавляет файл, ссылку или специальный объект и обновляет счётчики.
         * @param file посещаемый объект
         * @param attributes атрибуты самого объекта
         * @return решение о продолжении обхода
         * @throws IOException если изменился тип корня или нарушена структура путей
         */
        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
            if (file.equals(root)) throw new NotDirectoryException(root.toString());
            if (shouldStop()) return FileVisitResult.TERMINATE;
            add(file, attributes);
            publish(file, false);
            return shouldStop() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
        }

        /**
         * Отмечает недоступного потомка. Ошибку корневой папки передаёт вызывающему коду.
         * @param file объект, который не удалось прочитать
         * @param error причина отказа файловой системы
         * @return решение о продолжении обхода
         * @throws IOException если недоступен корень или нарушена структура путей
         */
        @Override
        public FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
            if (file.equals(root)) throw error;
            if (shouldStop()) return FileVisitResult.TERMINATE;
            MutableNode node = nodes.get(file);
            if (node == null) node = addFailed(file);
            node.failed = true;
            addIssue(file, failureMessage(error));
            publish(file, false);
            return shouldStop() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
        }

        /**
         * Фиксирует, удалось ли прочитать все записи папки, и сохраняет ошибку перечисления.
         * @param directory обработанная папка
         * @param error ошибка чтения либо {@code null}
         * @return решение о продолжении обхода
         */
        @Override
        public FileVisitResult postVisitDirectory(Path directory, IOException error) {
            MutableNode node = nodes.get(directory);
            if (node != null) {
                node.directoryFinished = error == null;
                if (error != null) {
                    node.failed = true;
                    addIssue(directory, failureMessage(error));
                }
            }
            publish(directory, false);
            if (directory.equals(root)) return FileVisitResult.CONTINUE;
            return shouldStop() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
        }

        /**
         * Запоминает запрос кооперативной остановки или прерывание потока.
         * @return следует ли завершить обход
         */
        private boolean shouldStop() {
            if (stopped || cancellation.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                stopped = true;
                return true;
            }
            return false;
        }

        /**
         * Добавляет новый объект со свойствами и обновляет счётчики, сохраняя отдельно сбои чтения владельца.
         * @param path посещаемый объект
         * @param attributes его основные атрибуты
         * @return зарегистрированный узел
         * @throws IOException если путь вне корня или отсутствует его родитель
         */
        private MutableNode add(Path path, BasicFileAttributes attributes) throws IOException {
            Path normalized = scoped(path);
            MutableNode existing = nodes.get(normalized);
            if (existing != null) return existing;
            EntryType type = typeOf(attributes);
            String owner = null;
            String message = null;
            try {
                owner = Files.getOwner(normalized, LinkOption.NOFOLLOW_LINKS).getName();
            } catch (UnsupportedOperationException error) {
                message = "Файловая система не предоставляет сведения о владельце";
            } catch (IOException | SecurityException error) {
                message = "Владелец недоступен: " + failureMessage(error);
            }
            if (message != null) addIssue(normalized, message);
            Long size = type == EntryType.FILE ? attributes.size() : null;
            FileEntry entry = new FileEntry(normalized, type, size, attributes.creationTime(), owner, message);
            MutableNode node = register(entry);
            if (type == EntryType.FILE) {
                files++;
                bytes = cappedAdd(bytes, size);
            } else if (type == EntryType.DIRECTORY && !normalized.equals(root)) {
                directories++;
            }
            return node;
        }

        /**
         * Пытается прочитать атрибуты недоступного объекта. При неудаче регистрирует узел с неизвестным типом.
         * @param path путь пропущенного объекта
         * @return узел с доступными сведениями
         * @throws IOException если узел нельзя привязать к дереву
         */
        private MutableNode addFailed(Path path) throws IOException {
            try {
                return add(path, Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
            } catch (IOException | SecurityException error) {
                return register(new FileEntry(scoped(path), EntryType.UNAVAILABLE,
                        null, null, null, failureMessage(error)));
            }
        }

        /**
         * Сохраняет узел по пути и связывает его с ранее зарегистрированным родителем.
         * @param entry свойства объекта
         * @return новый изменяемый узел
         * @throws IOException если родитель вне зарегистрированного дерева
         */
        private MutableNode register(FileEntry entry) throws IOException {
            MutableNode node = new MutableNode(entry);
            nodes.put(entry.path(), node);
            if (!entry.path().equals(root)) {
                MutableNode parent = nodes.get(entry.path().getParent());
                if (parent == null) throw new IOException("Не найден родитель внутри выбранного корня");
                parent.children.add(entry.path());
            }
            visited++;
            return node;
        }

        /**
         * Нормализует путь и проверяет его принадлежность корню.
         * @param path путь из обхода
         * @return абсолютный путь внутри выбранной папки
         * @throws IOException если путь выходит за пределы корня
         */
        private Path scoped(Path path) throws IOException {
            Path normalized = path.toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) throw new IOException("Объект вне выбранного корня");
            return normalized;
        }

        /**
         * Сохраняет причину неполноты или отсутствия свойства и отправляет её в журнал.
         * @param path путь объекта
         * @param message описание проблемы
         */
        private void addIssue(Path path, String message) {
            issues.add(new ScanIssue(path, message));
            LOG.warn("Проблема чтения: путь={}, причина={}", path, message);
        }

        /**
         * Запоминает текущий путь и ограничивает частоту сообщений для интерфейса.
         * @param path текущий объект
         * @param force отправить ли сообщение без проверки интервалов
         */
        private void publish(Path path, boolean force) {
            current = path;
            long now = System.nanoTime();
            if (!force && visited - lastPublishedEntries < PROGRESS_ENTRY_INTERVAL
                    && now - lastPublishedNanos < PROGRESS_INTERVAL_NANOS) return;
            progress.accept(new ScanProgress(path, files, directories, bytes, issues.size()));
            lastPublishedNanos = now;
            lastPublishedEntries = visited;
        }

        /**
         * Считает итоги от детей к родителям, затем возвращает узлы в порядке первоначального обхода.
         * @return узлы готового снимка по путям
         */
        private Map<Path, ScanNode> finishNodes() {
            List<Path> reverseOrder = new ArrayList<>(nodes.keySet());
            Collections.reverse(reverseOrder);
            Map<Path, ScanNode> finished = new LinkedHashMap<>();
            for (Path path : reverseOrder) {
                MutableNode node = nodes.get(path);
                finished.put(path, finishNode(node, finished));
            }
            Map<Path, ScanNode> ordered = new LinkedHashMap<>();
            nodes.keySet().forEach(path -> ordered.put(path, finished.get(path)));
            return ordered;
        }

        /**
         * Сводит размеры и счётчики потомков и переносит неполноту на родительский узел.
         * @param node узел для свёртки
         * @param finished уже рассчитанные дочерние узлы
         * @return неизменяемый узел снимка
         */
        private ScanNode finishNode(MutableNode node, Map<Path, ScanNode> finished) {
            FileEntry entry = node.entry;
            Long total = entry.sizeBytes();
            if (entry.isDirectory()) total = 0L;
            long fileCount = entry.type() == EntryType.FILE ? 1 : 0;
            long directoryCount = 0;
            boolean complete = node.directoryFinished && !node.failed && entry.type() != EntryType.UNAVAILABLE;
            for (Path path : node.children) {
                ScanNode child = finished.get(path);
                if (child.sizeBytes() != null) total = sum(total, child.sizeBytes(), node);
                fileCount += child.fileCount();
                directoryCount += child.directoryCount() + (child.entry().isDirectory() ? 1 : 0);
                complete &= child.complete();
            }
            List<Path> children = node.children.stream().sorted(childOrder()).toList();
            return new ScanNode(entry, total, fileCount, directoryCount,
                    complete && !node.overflow, children);
        }

        /**
         * Задаёт порядок отображения непосредственных потомков.
         * @return сравнение с папками перед остальными объектами и сортировкой по имени
         */
        private Comparator<Path> childOrder() {
            return Comparator.comparing((Path path) -> !nodes.get(path).entry.isDirectory())
                    .thenComparing(path -> nodes.get(path).entry.name(), String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(path -> nodes.get(path).entry.name());
        }

        /**
         * Складывает размеры, ограничивая сумму диапазоном long и отмечая переполнение.
         * @param left текущий итог
         * @param right размер дочернего узла
         * @param node изменяемое состояние родительского узла
         * @return сумма или максимальное значение long
         */
        private long sum(long left, long right, MutableNode node) {
            if (left > Long.MAX_VALUE - right) {
                if (!node.overflow) {
                    addIssue(node.entry.path(), "Суммарный размер превышает диапазон long");
                }
                node.overflow = true;
                return Long.MAX_VALUE;
            }
            return left + right;
        }

        /**
         * Ограничивает счётчик прочитанных байтов диапазоном long для индикатора хода обхода.
         * @param left уже учтённые байты
         * @param right прочитанный размер
         * @return неотрицательная сумма с ограничением сверху
         */
        private long cappedAdd(long left, long right) {
            return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
        }
    }
}
