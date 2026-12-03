package com.restaurantos.modules.auth.dto;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
public record LoginRequest(
        @NotBlank @Email @Size(max=255) String email,
        @NotBlank @Size(max=100) String password,
        @Pattern(regexp="[0-9]{6}") String authenticatorCode) {}
