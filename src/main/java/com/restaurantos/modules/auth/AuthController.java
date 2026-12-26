package com.restaurantos.modules.auth;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.common.web.ClientAddress;
import com.restaurantos.modules.auth.dto.LoginRequest;
import com.restaurantos.modules.auth.dto.LoginResponse;
import com.restaurantos.modules.auth.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
 private final AuthService service;
 private final LoginAttemptLimiter attempts;
 AuthController(AuthService service, LoginAttemptLimiter attempts) {
  this.service = service;
  this.attempts = attempts;
 }
 @PostMapping("/login")
 public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
  long retryAfter = attempts.retryAfterSeconds(ClientAddress.of(http), request.email());
  if (retryAfter > 0) {
   response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
   throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in attempts. Try again shortly.");
  }
  return ApiResponse.success("Login successful",service.login(request));
 }
 @PostMapping("/logout")
 @ResponseStatus(HttpStatus.NO_CONTENT)
 public void logout(Authentication authentication){
  if(authentication==null||!(authentication.getDetails() instanceof JwtService.Session session))
   throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Workspace session required");
  service.logout(session);
 }
}
