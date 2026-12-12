package com.apphub.administration.application.port.in;

import com.apphub.administration.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface AuthUseCase {
    /** Valida credenciales con límite de intentos y bloqueo por cuenta. */
    Actor login(String username, String password, String ip, String requestId);

    /** Carga el usuario de una sesión; falla si está desactivado o no existe. */
    Actor authenticateUser(String userId, String ip, String requestId);

    /** Autentica un token CI bearer por su hash SHA-256. */
    Actor authenticateToken(String secret, String ip, String requestId);

    /** Reautenticación para operaciones sensibles (limitada en intentos). */
    void reauthenticate(Actor actor, String password);

    void logout(Actor actor);

    /** Crea el administrador inicial si no hay usuarios. */
    void bootstrapAdmin(String password);
}