package com.restaurantos.modules.auth.service;
import com.restaurantos.modules.auth.dto.LoginRequest;
import com.restaurantos.modules.auth.dto.LoginResponse;
import com.restaurantos.modules.auth.JwtService;
public interface AuthService {
 LoginResponse login(LoginRequest request);
 LoginResponse loginIdentity(LoginRequest request);
 void logout(JwtService.Session session);
}
