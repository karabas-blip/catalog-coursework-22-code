package ru.coursework.catalog.service;

import ru.coursework.catalog.model.AllocationValue;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanIssue;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** Сохраняет готовый снимок в CSV для просмотра в табличном редакторе. */
public final class CsvExportService {
    private static final List<String> HEADERS = List.of(
            "Корень анализа", "Относительный путь", "Имя", "Тип",
            "Логический размер, байт", "Файлов в поддереве", "Папок в поддереве",
            "Размер подсчитан полностью", "Анализ остановлен", "Размер корня подсчитан полностью",
            "Всего проблем", "Длительность анализа, мс", "Создан по данным ОС", "Владелец",
            "Сообщение свойств", "Проблемы чтения", "Вид размера",
            "Выделено по блокам ОС, байт", "Выделенный объём подсчитан полностью",
            "Измерение блоков поддерживается", "Измерение блоков остановлено",
            "Пояснение выделенного объёма");
    private static final String ALLOCATION_DEFINITION = "Блоки ОС по именам, включая блоки папок; "
            + "жёсткие ссылки и общие блоки могут учитываться повторно; не прогноз освобождаемого места";

    /** Создаёт сервис CSV без дополнительных библиотек формата. */
    public CsvExportService() {
    }

    /**
     * Записывает все строки снимка, не перечитывая исходные файлы. Формат:
     * UTF-8 с BOM, запятые, двойные кавычки и окончания записей CRLF.
     * Неизвестные размеры остаются пустыми, известный ноль записывается как 0.
     * Признаки полноты и остановки повторяются в каждой строке.
     * Выделенные блоки записываются отдельно от логического размера; полнота
     * этих величин независима. Сумма блоков включает сами папки и учитывает
     * каждый путь, поэтому не определяет место, освобождаемое при удалении.
     *
     * <p>Строковые значения с формульными префиксами получают начальный апостроф.
     * Это режим просмотра в таблицах, а не обещание универсальной защиты во всех
     * редакторах или точного машинного восстановления патологических имён.</p>
     *
     * <p>Сначала полностью формируется временный файл в каталоге назначения,
     * затем он перемещается на выбранный путь. Прерывание до перемещения
     * сохраняет прежний файл. Если атомарная замена не поддерживается,
     * существующий файл не перезаписывается: нужно выбрать новое имя.
     * Путь назначения не должен быть символической ссылкой.</p>
     *
     * @param result полный либо частичный результат анализа
     * @param destination точный выбранный путь CSV
     * @throws IOException если файл нельзя сформировать или сохранить
     */
    public void export(ScanResult result, Path destination) throws IOException {
        Objects.requireNonNull(result, "result");
        Path target = Objects.requireNonNull(destination, "destination").toAbsolutePath().normalize();
        checkInterrupted();
        validateTarget(target);
        Path temporary = Files.createTempFile(target.getParent(), ".catalog-export-", ".tmp");
        try {
            writeSnapshot(result, temporary);
            checkInterrupted();
            validateTarget(target);
            replace(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Проверяет, что путь назначения ведёт в существующий каталог и не занят ссылкой или специальным
     * объектом.
     * @param target абсолютный путь назначения
     * @throws IOException если путь непригоден для записи CSV
     */
    private void validateTarget(Path target) throws IOException {
        if (target.getFileName() == null || target.getParent() == null) {
            throw new IOException("Не указан файл назначения");
        }
        if (!Files.isDirectory(target.getParent())) {
            throw new IOException("Каталог назначения не существует");
        }
        if (Files.isSymbolicLink(target)) {
            throw new IOException("Файл назначения не должен быть символической ссылкой");
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Путь назначения не является обычным файлом");
        }
    }

    /**
     * Пишет заголовок и снимок в UTF-8. Корень идёт первым, остальные строки упорядочены по относительному пути.
     * @param result экспортируемый снимок
     * @param temporary временный файл
     * @throws IOException если запись прервана или недоступна
     */
    private void writeSnapshot(ScanResult result, Path temporary) throws IOException {
        List<ScanIssue> allIssues = result.allIssues();
        Map<Path, String> messages = issueMessages(allIssues);
        List<ScanNode> ordered = result.nodes().values().stream()
                .sorted(Comparator.comparing((ScanNode node) -> !node.entry().path().equals(result.root()))
                        .thenComparing(node -> relativePath(result, node))).toList();
        try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
            writer.write('\uFEFF');
            writeRow(writer, HEADERS);
            for (ScanNode node : ordered) {
                checkInterrupted();
                writeRow(writer, fields(result, node, messages.get(node.entry().path()), allIssues.size()));
            }
        }
    }

    /**
     * Группирует причины проблем по пути объекта для экспорта в одной ячейке.
     * @param issues проблемы обеих фаз анализа
     * @return объединённые сообщения по путям
     */
    private Map<Path, String> issueMessages(List<ScanIssue> issues) {
        return issues.stream().collect(Collectors.groupingBy(ScanIssue::path, HashMap::new,
                Collectors.mapping(ScanIssue::message, Collectors.joining(" | "))));
    }

    /**
     * Преобразует узел и общие признаки снимка в значения столбцов CSV.
     * @param result экспортируемый снимок
     * @param node экспортируемый узел
     * @param issues объединённые сообщения для узла
     * @param issueCount общее число проблем снимка
     * @return значения в порядке заголовков
     */
    private List<String> fields(ScanResult result, ScanNode node, String issues, int issueCount) {
        AllocationValue allocated = result.allocation().nodes().get(node.entry().path());
        Long allocatedBytes = result.allocation().supported() && allocated != null ? allocated.bytes() : null;
        boolean allocatedComplete = allocatedBytes != null && allocated.complete();
        String allocationNote = result.allocation().note().isBlank() ? ALLOCATION_DEFINITION
                : ALLOCATION_DEFINITION + ". " + result.allocation().note();
        return List.of(
                text(result.root().toString()), text(relativePath(result, node)), text(node.entry().name()),
                text(typeName(node.entry().type())), number(node.sizeBytes()),
                Long.toString(node.fileCount()), Long.toString(node.directoryCount()), yesNo(node.complete()),
                yesNo(result.cancelled()), yesNo(result.rootNode().complete()),
                Integer.toString(issueCount), Long.toString(result.elapsedMillis()),
                node.entry().creationTime() == null ? "" : node.entry().creationTime().toInstant().toString(),
                text(node.entry().owner()), text(node.entry().message()), text(issues),
                "Логический размер обычных файлов; жёсткие ссылки по именам",
                number(allocatedBytes), yesNo(allocatedComplete), yesNo(result.allocation().supported()),
                yesNo(result.allocation().cancelled()), text(allocationNote));
    }

    /**
     * Вычисляет путь для CSV относительно выбранной папки.
     * @param result снимок с корневым путём
     * @param node узел для экспорта
     * @return относительный путь или точка для корня
     */
    private String relativePath(ScanResult result, ScanNode node) {
        Path relative = result.root().relativize(node.entry().path());
        return relative.toString().isEmpty() ? "." : relative.toString();
    }

    /**
     * Оставляет неизвестное число пустым, сохраняя известный ноль.
     * @param number число либо {@code null}
     * @return значение числового поля CSV
     */
    private String number(Long number) {
        return number == null ? "" : number.toString();
    }

    /**
     * Преобразует признак в русскую подпись для CSV.
     * @param value значение признака
     * @return «Да» или «Нет»
     */
    private String yesNo(boolean value) {
        return value ? "Да" : "Нет";
    }

    /**
     * Переводит тип записи дерева в подпись для отчёта.
     * @param type тип объекта файловой системы
     * @return название типа на русском языке
     */
    private String typeName(EntryType type) {
        return switch (type) {
            case DIRECTORY -> "Папка";
            case FILE -> "Файл";
            case SYMBOLIC_LINK -> "Символическая ссылка";
            case OTHER -> "Специальный объект";
            case UNAVAILABLE -> "Свойства недоступны";
        };
    }

    /**
     * Экранирует текст, который табличный редактор может принять за формулу или управляющее значение.
     * @param value исходный текст или {@code null}
     * @return текст для записи в CSV
     */
    private String text(String value) {
        if (value == null || value.isEmpty()) return "";
        int index = 0;
        boolean dangerousControl = false;
        while (index < value.length() && (Character.isWhitespace(value.charAt(index))
                || Character.isSpaceChar(value.charAt(index)))) {
            char whitespace = value.charAt(index++);
            dangerousControl |= whitespace == '\t' || whitespace == '\r' || whitespace == '\n';
        }
        boolean formula = index < value.length() && "=+-@＝＋－＠".indexOf(value.charAt(index)) >= 0;
        return dangerousControl || formula ? "'" + value : value;
    }

    /**
     * Записывает строку с кавычками вокруг полей и удвоением внутренних кавычек.
     * @param writer открытый файл CSV
     * @param fields поля в порядке столбцов
     * @throws IOException при сбое записи
     */
    private void writeRow(BufferedWriter writer, List<String> fields) throws IOException {
        for (int index = 0; index < fields.size(); index++) {
            if (index > 0) writer.write(',');
            writer.write('"');
            writer.write(fields.get(index).replace("\"", "\"\""));
            writer.write('"');
        }
        writer.write("\r\n");
    }

    /**
     * Атомарно переносит готовый CSV. При отсутствии атомарного перемещения допускает запись под свободным именем.
     * @param temporary полностью записанный файл
     * @param target конечный путь
     * @throws IOException если перемещение не удалось
     */
    private void replace(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException error) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Атомарная замена недоступна. Выберите новое имя файла", error);
            }
            Files.move(temporary, target);
        }
    }

    /**
     * Проверяет остановку до записи следующей строки.
     * @throws InterruptedIOException если поток прерван
     */
    private void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Экспорт прерван");
    }
}
