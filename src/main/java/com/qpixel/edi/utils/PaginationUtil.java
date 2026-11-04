package com.qpixel.edi.utils;

import com.qpixel.edi.dto.PageResponse;

import java.util.List;

public final class PaginationUtil {
    private PaginationUtil() {}

    public static <T> PageResponse<T> create(List<T> content, int page, int size, long totalElements) {
        return PageResponse.of(content, page, size, totalElements);
    }

    public static <T> PageResponse<T> fromSpringPage(org.springframework.data.domain.Page<T> page) {
        return PageResponse.fromSpringPage(page);
    }
}
