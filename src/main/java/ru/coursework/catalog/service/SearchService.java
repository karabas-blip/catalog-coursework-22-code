package ru.coursework.catalog.service;

import ru.coursework.catalog.model.EntryType;
import ru.coursework.catalog.model.ScanNode;
import ru.coursework.catalog.model.ScanResult;
import ru.coursework.catalog.model.SearchQuery;
import ru.coursework.catalog.model.SearchResult;
import ru.coursework.catalog.model.SearchType;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.function.BooleanSupplier;

/** Поиск буквальной подстроки в именах объектов готового снимка. */
public final class SearchService {
    /** Создаёт сервис, который не обращается к файловой системе. */
    public SearchService() {
    }

    /**
     * Ищет содержимое выбранного корня, исключая сам корень. Регистр сравнивается
     * через {@link Locale#ROOT}; специальные символы имеют буквальный смысл.
     * Пустой после strip текст возвращает пустой список, а не все объекты.
     *
     * <p>Хранятся только первые limit совпадений по относительному пути.
     * Ограниченная очередь позволяет посчитать все совпадения без хранения
     * полного списка: O(n log limit) времени и O(limit) дополнительной памяти.
     * При остановке возвращаются уже найденные данные с cancelled=true;
     * totalMatches в таком результате может быть меньше фактического числа.</p>
     *
     * @param snapshot полный либо частичный снимок анализа
     * @param query подстрока и фильтр типа
     * @param limit положительное максимальное число возвращаемых строк
     * @param cancelled сигнал кооперативной остановки фоновой задачи
     * @return неизменяемый результат; узлы взяты из исходного снимка
     */
    public SearchResult find(ScanResult snapshot, SearchQuery query, int limit,
                             BooleanSupplier cancelled) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(cancelled, "cancelled");
        if (limit <= 0) throw new IllegalArgumentException("Лимит поиска должен быть положительным");

        String needle = query.text().toLowerCase(Locale.ROOT);
        Comparator<Match> order = Comparator.comparing(Match::relativePath);
        PriorityQueue<Match> selected = new PriorityQueue<>(Math.min(limit, 64), order.reversed());
        long totalMatches = 0;
        boolean stopped = stopRequested(cancelled);
        if (!stopped && !needle.isEmpty()) {
            for (ScanNode node : snapshot.nodes().values()) {
                if (stopRequested(cancelled)) {
                    stopped = true;
                    break;
                }
                if (node.entry().path().equals(snapshot.root()) || !accepts(query.type(), node)) continue;
                if (!node.entry().name().toLowerCase(Locale.ROOT).contains(needle)) continue;
                totalMatches++;
                Match match = new Match(snapshot.root().relativize(node.entry().path()).toString(), node);
                if (selected.size() < limit) selected.add(match);
                else if (order.compare(match, selected.peek()) < 0) {
                    selected.remove();
                    selected.add(match);
                }
            }
        }
        List<ScanNode> rows = selected.stream().sorted(order).map(Match::node).toList();
        stopped = stopped || stopRequested(cancelled);
        return new SearchResult(rows, totalMatches, limit, totalMatches > rows.size(), stopped);
    }

    /**
     * Применяет фильтр к типу самого объекта, не переходя по ссылкам.
     *
     * @param type выбранный фильтр
     * @param node узел снимка
     * @return соответствует ли тип объекта фильтру
     */
    private boolean accepts(SearchType type, ScanNode node) {
        return switch (type) {
            case ALL -> true;
            case FILES -> node.entry().type() == EntryType.FILE;
            case DIRECTORIES -> node.entry().type() == EntryType.DIRECTORY;
        };
    }

    /**
     * Проверяет оба способа остановки, сохраняя interrupt-флаг потока.
     *
     * @param cancelled сигнал вызывающей фоновой задачи
     * @return поступил ли запрос остановки
     */
    private boolean stopRequested(BooleanSupplier cancelled) {
        return Thread.currentThread().isInterrupted() || cancelled.getAsBoolean();
    }

    /**
     * Строка поисковой выдачи с ключом сортировки.
     * @param relativePath путь относительно корня снимка
     * @param node совпавший узел
     */
    private record Match(String relativePath, ScanNode node) { }
}
