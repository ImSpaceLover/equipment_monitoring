package ru.electroshop.monitoring.auth.dto;

import org.springframework.data.domain.Page;

import java.util.List;

/** Stable JSON shape for paged answers. */
public record PageDto<T>(List<T> content, int page, int size, long totalElements, int totalPages) {
    public static <T> PageDto<T> of(Page<T> p) {
        return new PageDto<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }
}
