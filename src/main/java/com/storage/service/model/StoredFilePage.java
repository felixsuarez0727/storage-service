package com.storage.service.model;

import java.util.List;

public record StoredFilePage(List<StoredFile> content, int page, int size, long totalElements, int totalPages) {
}
