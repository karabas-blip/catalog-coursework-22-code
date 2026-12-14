package ru.coursework.catalog.ui;

import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import ru.coursework.catalog.model.EntryType;

import java.nio.file.attribute.FileTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Форматирование свойств и небольшие векторные значки без внешних изображений. */
public final class FilePresentation {
    private static final String[] UNITS = {"Б", "КиБ", "МиБ", "ГиБ", "ТиБ", "ПиБ", "ЭиБ"};
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    /** Закрывает создание экземпляров класса форматирования свойств. */
    private FilePresentation() {
    }

    /**
     * Представляет логический размер файла в двоичных единицах.
     *
     * @param bytes размер или {@code null}, если он не рассчитывается
     * @return подпись для таблицы
     */
    public static String size(Long bytes) {
        if (bytes == null) return "—";
        if (bytes < 1024) return bytes + " Б";
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < UNITS.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.forLanguageTag("ru"), "%.1f %s", value, UNITS[unit]);
    }

    /**
     * Показывает время в часовом поясе компьютера.
     *
     * @param time время, сообщённое файловой системой
     * @return дата или прочерк
     */
    public static String date(FileTime time) {
        return time == null ? "—" : DATE.format(time.toInstant().atZone(ZoneId.systemDefault()));
    }

    /**
     * Называет тип объекта для панели свойств.
     * @param type тип объекта
     * @return понятное название типа
     */
    public static String type(EntryType type) {
        return switch (type) {
            case DIRECTORY -> "Папка";
            case FILE -> "Файл";
            case SYMBOLIC_LINK -> "Символическая ссылка";
            case OTHER -> "Специальный объект";
            case UNAVAILABLE -> "Свойства недоступны";
        };
    }

    /**
     * Рисует собственный небольшой значок средствами JavaFX.
     * @param type тип объекта
     * @return отдельный значок для одной ячейки
     */
    public static Node icon(EntryType type) {
        Color line = Color.web(type == EntryType.DIRECTORY ? "#4673bb" : "#8793a5");
        Rectangle shape = new Rectangle(15, type == EntryType.DIRECTORY ? 11 : 16);
        shape.setArcWidth(3);
        shape.setArcHeight(3);
        shape.setStroke(line);
        shape.setFill(Color.web(type == EntryType.DIRECTORY ? "#edf3fe" : "#f7f9fc"));
        Group icon = new Group(shape);
        if (type == EntryType.DIRECTORY) {
            Rectangle tab = new Rectangle(2, -3, 7, 3);
            tab.setFill(line);
            icon.getChildren().add(tab);
        } else if (type == EntryType.SYMBOLIC_LINK) {
            Line arrow = new Line(4, 12, 11, 5);
            Line head = new Line(7, 5, 11, 5);
            arrow.setStroke(line);
            head.setStroke(line);
            icon.getChildren().addAll(arrow, head);
        }
        return icon;
    }
}
