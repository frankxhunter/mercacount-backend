package com.mercacount.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class GoogleToken {
    @NotBlank(message = "The token is required")
    @Size(max = 8192)
    private String token;

    @Size(max = 64)
    private String recoveryCode;
}
