package com.releaseguard.core.common;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

public final class Paging {

    public record Result<T>(List<T> items, int page, int size, long totalItems, int totalPages) {
        public static <E, T> Result<T> of(Page<E> page, Function<E, T> view) {
            return new Result<>(page.getContent().stream().map(view).toList(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }
    }

    public record Window(int page, int size) {
        public static Window of(Checks checks, Integer page, Integer size) {
            return new Window(checks.number("page", page == null ? 0 : page, 0, 1_000_000), checks.number("size", size == null ? 20 : size, 1, 100));
        }

        public long offset() {
            return (long) page * size;
        }

        public int pages(long total) {
            return (int) ((total + size - 1) / size);
        }
    }

    private Paging() {
    }

    public static PageRequest request(Integer page, Integer size, String sort, Map<String, String> fields,
                                      String fallback) {
        Checks checks = new Checks();
        int p = checks.number("page", page == null ? 0 : page, 0, 1_000_000);
        int s = checks.number("size", size == null ? 20 : size, 1, 100);
        String[] parts = (sort == null || sort.isBlank() ? fallback : sort).split(",", 2);
        String property = fields.get(parts[0]);
        boolean descending = parts.length == 2 && parts[1].equalsIgnoreCase("desc");
        if (property == null || parts.length == 2 && !descending && !parts[1].equalsIgnoreCase("asc")) {
            checks.reject("sort", "INVALID_VALUE", "Sort by one of: " + String.join(", ", fields.keySet().stream().sorted().toList()) + ".");
        }
        checks.done();
        Sort order = Sort.by(descending ? Sort.Direction.DESC : Sort.Direction.ASC, property);
        return PageRequest.of(p, s, order.and(Sort.by("id")));
    }

    public static String contains(String query) {
        return "%" + query.strip().toLowerCase(java.util.Locale.ROOT).replaceAll("([\\\\%_])", "\\\\$1") + "%";
    }
}
