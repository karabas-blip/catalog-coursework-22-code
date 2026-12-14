package ru.coursework.catalog.service;

import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Адаптер BSD stat: lstat по умолчанию, st_blocks в единицах 512 байт.
 * См. локальные man stat(1), stat(2), а также Apple stat(2):
 * https://developer.apple.com/library/archive/documentation/System/Conceptual/ManPages_iPhoneOS/man2/stat.2.html
 * Измерение относится к метаданным в момент вызова, а не к атомарному снимку ФС.
 */
final class MacAllocatedSpaceReader implements AllocatedSpaceService.Reader {
    private static final Path STAT = Path.of("/usr/bin/stat");
    private static final int BATCH_SIZE = 64;
    private static final int MAX_OUTPUT_BYTES = 8_192;
    private static final long TIMEOUT_MILLIS = 4_000;
    private static final String FORMAT = "%p %z %b";
    private static final String NOTE = "Блоки macOS: st_blocks × 512 байт, включая собственные "
            + "блоки каталогов. Жёсткие ссылки и клоны APFS учитываются по каждому имени; "
            + "это не уникальный объём носителя и не объём, который освободится при удалении.";

    private final boolean supported;
    private final CommandRunner runner;

    /** Проверяет доступность системного stat для реального чтения блоков на macOS. */
    MacAllocatedSpaceReader() {
        this(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac")
                && Files.isExecutable(STAT), MacAllocatedSpaceReader::runStat);
    }

    /**
     * Принимает способ запуска команды, чтобы его можно было заменить в модульных проверках.
     * @param supported доступно ли измерение на этой системе
     * @param runner исполнитель запросов к stat
     */
    MacAllocatedSpaceReader(boolean supported, CommandRunner runner) {
        this.supported = supported;
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    /**
     * Читает собственные блоки по группам путей, сохраняя измеренное до сбоя или остановки.
     * @param nodes узлы для измерения
     * @param cancelled источник сигнала остановки
     * @param progress получатель обновлений о текущей группе
     * @return прочитанные значения и проблемы измерения
     */
    @Override
    public AllocatedSpaceService.ReadResult read(List<ScanNode> nodes, BooleanSupplier cancelled,
                                                Consumer<String> progress) {
        Objects.requireNonNull(nodes, "nodes");
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(progress, "progress");
        if (!supported) {
            return new AllocatedSpaceService.ReadResult(false,
                    AllocatedSpaceService.stopRequested(cancelled), Map.of(), List.of(),
                    "Измерение занятого места доступно на macOS с /usr/bin/stat. "
                            + "Логические размеры доступны независимо от этой метрики.");
        }
        State state = new State();
        for (int offset = 0; offset < nodes.size(); offset += BATCH_SIZE) {
            if (state.systemicFailure || checkCancelled(cancelled, state)) break;
            List<ScanNode> batch = nodes.subList(offset, Math.min(nodes.size(), offset + BATCH_SIZE));
            progress.accept("Измеряется занятое место: " + batch.getFirst().entry().path());
            readBatch(batch, cancelled, state);
        }
        return new AllocatedSpaceService.ReadResult(true, state.cancelled, state.ownBytes,
                state.issues, state.failureNote == null ? NOTE : NOTE + " " + state.failureNote);
    }

    /**
     * Изолирует ошибки отдельных путей делением группы и проверяет, совпадают ли тип и размер с результатами
     * обхода.
     * @param nodes непустая группа узлов
     * @param cancelled источник запроса остановки
     * @param state накопленные значения, ошибки и состояние измерения
     */
    private void readBatch(List<ScanNode> nodes, BooleanSupplier cancelled, State state) {
        if (state.systemicFailure || checkCancelled(cancelled, state)) return;
        List<Path> paths = nodes.stream().map(node -> node.entry().path()).toList();
        CommandResult result = runner.run(paths, cancelled);
        if (result.cancelled() || checkCancelled(cancelled, state)) {
            state.cancelled = true;
            return;
        }
        if (result.failure() != null) {
            state.systemicFailure = true;
            state.failureNote = result.failure();
            state.issues.add(new ScanIssue(paths.getFirst(), result.failure()));
            return;
        }
        List<String> lines = result.output().lines().toList();
        if (result.exitCode() != 0 || lines.size() != nodes.size()) {
            // При ошибке stat может пропустить строку. Без имён в выводе нельзя
            // сопоставлять оставшиеся строки путям: изолируем ошибку делением.
            if (nodes.size() == 1) {
                state.issues.add(new ScanIssue(paths.getFirst(),
                        "Не удалось прочитать выделенные блоки объекта через stat."));
            } else {
                int middle = nodes.size() / 2;
                readBatch(nodes.subList(0, middle), cancelled, state);
                readBatch(nodes.subList(middle, nodes.size()), cancelled, state);
            }
            return;
        }
        for (int index = 0; index < nodes.size(); index++) {
            if (checkCancelled(cancelled, state)) return;
            ScanNode node = nodes.get(index);
            Path path = node.entry().path();
            try {
                Metadata metadata = parseLine(lines.get(index));
                int expectedType = node.entry().type() == EntryType.FILE ? 0100000 : 0040000;
                if ((metadata.mode() & 0170000) != expectedType) {
                    state.issues.add(new ScanIssue(path,
                            "Тип объекта изменился после обхода; занятое место неизвестно."));
                } else if (node.entry().type() == EntryType.FILE
                        && !Objects.equals(node.sizeBytes(), metadata.logicalBytes())) {
                    state.issues.add(new ScanIssue(path,
                            "Размер файла изменился после обхода; занятое место неизвестно."));
                } else {
                    state.ownBytes.put(path, metadata.allocatedBytes());
                }
            } catch (IllegalArgumentException ex) {
                state.issues.add(new ScanIssue(path,
                        "Некорректные числовые метаданные stat; занятое место неизвестно."));
            }
        }
    }

    /**
     * Читает тип, длину и количество блоков из короткой числовой строки stat.
     * @param line одна строка вывода команды
     * @return проверенные метаданные с выделенным объёмом в байтах
     * @throws IllegalArgumentException если формат или диапазон значений неверен
     */
    static Metadata parseLine(String line) {
        if (line == null || line.length() > 100) {
            throw new IllegalArgumentException("Некорректная строка stat");
        }
        String[] values = line.trim().split("\\s+");
        if (values.length != 3 || !values[0].matches("[0-7]{1,7}")
                || !values[1].matches("[0-9]{1,19}") || !values[2].matches("[0-9]{1,19}")) {
            throw new IllegalArgumentException("Ожидались mode, size и blocks");
        }
        try {
            int mode = Integer.parseInt(values[0], 8);
            long logicalBytes = Long.parseLong(values[1]);
            long blocks = Long.parseLong(values[2]);
            return new Metadata(mode, logicalBytes, Math.multiplyExact(blocks, 512));
        } catch (NumberFormatException | ArithmeticException ex) {
            throw new IllegalArgumentException("Числовые метаданные stat вне диапазона", ex);
        }
    }

    /**
     * Отмечает остановку измерения и сохраняет её до завершения обработки группы.
     * @param cancelled источник сигнала остановки
     * @param state накопленное состояние измерения
     * @return было ли измерение остановлено
     */
    private static boolean checkCancelled(BooleanSupplier cancelled, State state) {
        if (AllocatedSpaceService.stopRequested(cancelled)) state.cancelled = true;
        return state.cancelled;
    }

    /**
     * Получает числовые метаданные системной командой с ограничением времени и объёма вывода.
     * @param paths пути объектов для одного вызова
     * @param cancelled источник сигнала остановки
     * @return ответ команды, остановка или системный сбой
     */
    private static CommandResult runStat(List<Path> paths, BooleanSupplier cancelled) {
        if (AllocatedSpaceService.stopRequested(cancelled)) {
            return new CommandResult(-1, "", true, null);
        }
        List<String> command = new ArrayList<>(List.of(STAT.toString(), "-f", FORMAT));
        // Каждый путь — отдельный абсолютный аргумент; shell и вывод имён не
        // используются, поэтому пробелы, Unicode и переводы строк безопасны.
        paths.forEach(path -> command.add(path.toAbsolutePath().normalize().toString()));
        Process process;
        try {
            process = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException | SecurityException ex) {
            return new CommandResult(-1, "", false,
                    "Не удалось запустить /usr/bin/stat; дальнейшие вызовы прекращены.");
        }
        long started = System.nanoTime();
        try {
            while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
                if (AllocatedSpaceService.stopRequested(cancelled)) {
                    return new CommandResult(-1, "", true, null);
                }
                if (System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MILLIS)) {
                    return new CommandResult(-1, "", false,
                            "Превышено время ожидания stat; дальнейшие вызовы прекращены.");
                }
            }
            // Максимум 64 короткие строки чисел помещается в pipe. stderr
            // отброшен, поэтому ожидание не зависит от объёма сообщений ошибок.
            byte[] output = process.getInputStream().readNBytes(MAX_OUTPUT_BYTES + 1);
            if (output.length > MAX_OUTPUT_BYTES) {
                return new CommandResult(-1, "", false,
                        "Вывод stat превысил допустимый размер; дальнейшие вызовы прекращены.");
            }
            return new CommandResult(process.exitValue(),
                    new String(output, StandardCharsets.US_ASCII), false, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new CommandResult(-1, "", true, null);
        } catch (IOException ex) {
            return new CommandResult(-1, "", false,
                    "Не удалось прочитать ответ stat; дальнейшие вызовы прекращены.");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            try {
                process.getInputStream().close();
                process.getOutputStream().close();
                process.getErrorStream().close();
            } catch (IOException ignored) {
                // Процесс уже завершён или остановлен; результат сохранён выше.
            }
        }
    }

    /** Граница между обработкой метаданных и системным запуском stat. */
    @FunctionalInterface
    interface CommandRunner {
        /**
         * Запрашивает метаданные для одной группы путей.
         * @param paths пути в порядке ожидаемых строк
         * @param cancelled источник сигнала остановки
         * @return результат одного вызова
         */
        CommandResult run(List<Path> paths, BooleanSupplier cancelled);
    }

    /**
     * Результат обращения к stat.
     * @param exitCode код выхода или -1 без нормального завершения
     * @param output числовой вывод команды
     * @param cancelled была ли обработка остановлена
     * @param failure описание системного сбоя либо {@code null}
     */
    record CommandResult(int exitCode, String output, boolean cancelled, String failure) {
        /**
         * Проверяет наличие строки вывода, которая может быть пустой.
         * @param exitCode код завершения
         * @param output числовой вывод или пустая строка
         * @param cancelled признак остановки
         * @param failure описание системного сбоя либо {@code null}
         */
        CommandResult {
            output = Objects.requireNonNull(output, "output");
        }
    }

    /**
     * Проверенные метаданные одного объекта.
     * @param mode режим, включая тип объекта
     * @param logicalBytes длина из stat в байтах
     * @param allocatedBytes число блоков, переведённое в байты
     */
    record Metadata(int mode, long logicalBytes, long allocatedBytes) { }

    /** Хранит измеренные значения, проблемы и признаки завершения одного измерения. */
    private static final class State {
        private final Map<Path, Long> ownBytes = new LinkedHashMap<>();
        private final List<ScanIssue> issues = new ArrayList<>();
        private boolean cancelled;
        private boolean systemicFailure;
        private String failureNote;

        /** Начинает новое измерение с пустыми результатами и без признаков остановки. */
        private State() {
        }
    }
}
