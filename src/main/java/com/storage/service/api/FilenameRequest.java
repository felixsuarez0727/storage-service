package com.storage.service.api;

import jakarta.validation.constraints.NotBlank;

public record FilenameRequest(@NotBlank String filename) {
}
