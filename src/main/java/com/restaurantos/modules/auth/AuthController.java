package com.restaurantos.modules.auth;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.auth.dto.LoginRequest;
import com.restaurantos.modules.auth.dto.LoginResponse;
import com.restaurantos.modules.auth.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
 private final AuthService service;
 public AuthController(AuthService service){this.service=service;}
 @PostMapping("/login")
 public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request){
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
