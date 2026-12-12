package com.apphub.administration.adapters.in.web;

import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Models;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);
    private static final MediaType PROBLEM = MediaType.parseMediaType("application/problem+json");

    @ExceptionHandler(AdministrationException.class)
    ResponseEntity<Models.Problem> business(AdministrationException error) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(error.reason().status()).contentType(PROBLEM);
        if (error.reason() == AdministrationException.Reason.TOO_MANY_REQUESTS) builder.header("Retry-After", "60");
        return builder.body(body(error.reason().status(), error.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class, ServletRequestBindingException.class,
        MethodArgumentTypeMismatchException.class})
    ResponseEntity<Models.Problem> invalid(Exception error) { return problem(400, "Cuerpo, parámetros o cabeceras inválidos."); }

    @ExceptionHandler(HttpMediaTypeException.class)
    ResponseEntity<Models.Problem> mediaType(Exception error) { return problem(400, "Tipo de contenido no admitido."); }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<Models.Problem> missing(Exception error) { return problem(404, "Recurso inexistente."); }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<Models.Problem> method(Exception error) { return problem(405, "Método no permitido."); }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Models.Problem> unexpected(Exception error) {
        log.error("Petición fallida ({})", error.getClass().getSimpleName(), error);
        return problem(503, "No se pudo atender la petición. Comprueba los registros del servicio.");
    }

    private ResponseEntity<Models.Problem> problem(int status, String detail) {
        return ResponseEntity.status(status).contentType(PROBLEM).body(body(status, detail));
    }

    private static Models.Problem body(int status, String detail) {
        String title = HttpStatus.valueOf(status).getReasonPhrase();
        return new Models.Problem("about:blank", title, status, detail);
    }
}
