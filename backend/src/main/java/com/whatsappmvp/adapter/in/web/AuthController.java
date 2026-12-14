package com.whatsappmvp.adapter.in.web;

import com.whatsappmvp.adapter.dto.request.LoginRequest;
import com.whatsappmvp.adapter.dto.response.ApiResponse;
import com.whatsappmvp.adapter.dto.response.LoginResponse;
import com.whatsappmvp.infrastructure.persistence.jpa.UserJpaRepository;
import com.whatsappmvp.domain.exception.BusinessException;
import com.whatsappmvp.infrastructure.security.JwtTokenProvider;
import com.whatsappmvp.infrastructure.security.LoginAttemptService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final UserDetailsService userDetailsService;
    private final JwtTokenProvider jwtTokenProvider;
    private final UserJpaRepository userRepository;
    private final LoginAttemptService loginAttempts;

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<LoginResponse>> login(@Valid @RequestBody LoginRequest req,
                                                            HttpServletRequest http) {
        String ip = clientIp(http);
        if (loginAttempts.isBlocked(req.getEmail(), ip)) {
            throw new BusinessException("Demasiados intentos. Espera 15 minutos e intenta de nuevo.",
                    HttpStatus.TOO_MANY_REQUESTS);
        }
        try {
            authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(req.getEmail(), req.getPassword())
            );
        } catch (AuthenticationException e) {
            loginAttempts.recordFailure(req.getEmail(), ip);
            throw e;
        }
        loginAttempts.recordSuccess(req.getEmail());
        UserDetails userDetails = userDetailsService.loadUserByUsername(req.getEmail());
        String accessToken  = jwtTokenProvider.generateToken(userDetails);
        String refreshToken = jwtTokenProvider.generateRefreshToken(userDetails);

        var user = userRepository.findByEmail(req.getEmail()).orElseThrow();
        String role = user.getRoles().stream().findFirst().map(r -> r.getName()).orElse("OPERATOR");

        return ResponseEntity.ok(ApiResponse.ok(
            new LoginResponse(accessToken, refreshToken, user.getEmail(), user.getFullName(), role)
        ));
    }

    /** IP real del cliente: nginx la pone en X-Real-IP (el backend solo es alcanzable a través de nginx). */
    private static String clientIp(HttpServletRequest http) {
        String realIp = http.getHeader("X-Real-IP");
        return realIp != null && !realIp.isBlank() ? realIp.trim() : http.getRemoteAddr();
    }
}
