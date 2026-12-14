package ru.coursework.catalog.service;

import ru.coursework.catalog.model.DirectoryListing;
import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.FileEntry;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Читает один уровень файловой системы. Экземпляр не хранит изменяемое состояние
 * и может использоваться фоновыми задачами интерфейса.
 */
public final class DirectoryService {
    private static final Comparator<FileEntry> ENTRY_ORDER = Comparator
            .comparing((FileEntry entry) -> !entry.isDirectory())
            .thenComparing(FileEntry::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(FileEntry::name);

    /** Создаёт сервис чтения стандартных атрибутов файловой системы. */
    public DirectoryService() {
    }

    /**
     * Читает атрибуты самого объекта. Символические ссылки не раскрываются;
     * размер цели ссылки и суммарные размеры каталогов не рассчитываются.
     * Недоступность владельца сохраняется как пояснение, а не скрывает объект.
     *
     * @param path путь к объекту
     * @return доступные свойства объекта
     * @throws IOException если основные атрибуты прочитать не удалось
     */
    public FileEntry readEntry(Path path) throws IOException {
        checkInterrupted();
        Path normalized = normalize(path);
        BasicFileAttributes attributes = Files.readAttributes(
                normalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        EntryType type = typeOf(attributes);
        Long size = type == EntryType.FILE ? attributes.size() : null;
        String owner = null;
        String message = null;
        try {
            owner = Files.getOwner(normalized, LinkOption.NOFOLLOW_LINKS).getName();
        } catch (UnsupportedOperationException error) {
            message = "Файловая система не предоставляет сведения о владельце";
        } catch (IOException | SecurityException error) {
            message = "Владелец недоступен: " + failureMessage(error);
        }
        checkInterrupted();
        return new FileEntry(normalized, type, size, attributes.creationTime(), owner, message);
    }

    /**
     * Читает непосредственных детей выбранного каталога. Сначала возвращает
     * каталоги, затем остальные объекты; имена сортируются без учёта регистра.
     * Ошибка свойств отдельного ребёнка создаёт строку UNAVAILABLE. Если нельзя
     * прочитать сам список каталога, ошибка передаётся вызывающей задаче.
     *
     * @param path каталог для раскрытия
     * @return свойства каталога и отсортированные дочерние объекты
     * @throws IOException если путь отсутствует, не является каталогом,
     *                     недоступен или чтение было прервано
     */
    public DirectoryListing list(Path path) throws IOException {
        checkInterrupted();
        Path normalized = normalize(path);
        FileEntry directory = readEntry(normalized);
        if (!directory.isDirectory()) {
            throw new NotDirectoryException(normalized.toString());
        }
        List<FileEntry> entries = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(normalized)) {
            for (Path child : children) {
                checkInterrupted();
                try {
                    entries.add(readEntry(child));
                } catch (InterruptedIOException error) {
                    throw error;
                } catch (IOException | SecurityException error) {
                    entries.add(new FileEntry(child, EntryType.UNAVAILABLE, null,
                            null, null, failureMessage(error)));
                }
            }
        } catch (DirectoryIteratorException error) {
            throw error.getCause();
        }
        checkInterrupted();
        entries.sort(ENTRY_ORDER);
        return new DirectoryListing(directory, entries);
    }

    /**
     * Приводит путь к абсолютной форме без обращения к цели ссылки.
     * @param path исходный путь
     * @return нормализованный путь
     */
    private static Path normalize(Path path) {
        return Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
    }

    /**
     * Определяет тип по уже прочитанным атрибутам объекта.
     * @param attributes атрибуты самого объекта
     * @return тип записи дерева
     */
    private static EntryType typeOf(BasicFileAttributes attributes) {
        if (attributes.isSymbolicLink()) return EntryType.SYMBOLIC_LINK;
        if (attributes.isDirectory()) return EntryType.DIRECTORY;
        if (attributes.isRegularFile()) return EntryType.FILE;
        return EntryType.OTHER;
    }

    /**
     * Позволяет остановить чтение каталога по прерыванию потока.
     * @throws InterruptedIOException если поток прерван
     */
    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Чтение каталога отменено");
        }
    }

    /**
     * Поясняет ошибку чтения свойств файловой системы.
     * @param error причина сбоя
     * @return краткое сообщение для строки дерева
     */
    private static String failureMessage(Exception error) {
        if (error instanceof AccessDeniedException || error instanceof SecurityException) {
            return "Нет доступа";
        }
        if (error instanceof NoSuchFileException) {
            return "Объект больше не существует";
        }
        return "Не удалось прочитать свойства";
    }
}
