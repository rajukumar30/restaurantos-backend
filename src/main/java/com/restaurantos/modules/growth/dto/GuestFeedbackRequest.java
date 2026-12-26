package com.restaurantos.modules.growth.dto;
import jakarta.validation.constraints.*;
public record GuestFeedbackRequest(@NotBlank @Pattern(regexp="[a-f0-9]{64}") String token,
 @Min(1) @Max(5) int rating,@Size(max=2000) String comment){}
