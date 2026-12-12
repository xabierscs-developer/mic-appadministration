package com.apphub.administration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Models.Problem> api(ApiException error) {
        return problem(error.status(), error.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<Models.Problem> invalid(Exception error) {
        return problem(400, "Cuerpo JSON o parámetros inválidos.");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<Models.Problem> missing(Exception error) {
        return problem(404, "Recurso inexistente.");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<Models.Problem> method(Exception error) {
        return problem(405, "Método no permitido.");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Models.Problem> unavailable(Exception error) {
        log.error("Administration request failed ({})", error.getClass().getSimpleName());
        return problem(503, "No se pudo acceder al servicio. Comprueba su configuración y sus registros.");
    }

    private ResponseEntity<Models.Problem> problem(int status, String detail) {
        return ResponseEntity.status(status).header("Content-Type", "application/problem+json")
            .body(new Models.Problem("about:blank", "Solicitud rechazada", status, detail));
    }
}
